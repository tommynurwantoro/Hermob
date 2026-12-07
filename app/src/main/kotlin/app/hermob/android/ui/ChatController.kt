package app.hermob.android.ui

import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.hermob.android.R
import app.hermob.android.data.ChatStore
import app.hermob.android.data.GatewayRepository
import app.hermob.android.data.LocalMedia
import app.hermob.android.data.MediaFiles
import app.hermob.android.data.Notifier
import app.hermob.android.data.OutgoingFile
import app.hermob.android.data.OutgoingFiles
import app.hermob.android.data.ProfileLink
import app.hermob.core.chat.ChatTimeline
import app.hermob.core.chat.TimelineItem
import app.hermob.core.media.MediaKind
import app.hermob.core.media.MediaTypes
import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import app.hermob.core.model.RefusalReason
import app.hermob.core.network.ClientInfo
import app.hermob.core.network.HermesHttp
import app.hermob.core.protocol.AdmissionStatus
import app.hermob.core.protocol.CommandResult
import app.hermob.core.protocol.GatewayEvent
import app.hermob.core.protocol.ImageRef
import app.hermob.core.protocol.ReplayBatch
import app.hermob.core.protocol.Requests
import app.hermob.core.protocol.SessionRow
import app.hermob.core.protocol.SessionSnapshot
import app.hermob.core.protocol.SlashCommand
import app.hermob.core.protocol.TranscriptPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.UUID

/** Where a `MEDIA:` file of this chat stands on this phone. */
sealed interface MediaState {
    data class Loading(val received: Long, val total: Long?) : MediaState
    data class Ready(val media: LocalMedia) : MediaState
    data class Failed(val error: UiError) : MediaState
}

/**
 * One open chat. Runs on the main dispatcher, so [timeline] has a single writer.
 * The scope (connection, profile, session) is fixed at construction and never re-read.
 */
class ChatController(
    private val scope: CoroutineScope,
    private val link: ProfileLink,
    private val store: ChatStore,
    private val repository: GatewayRepository,
    private val mediaFiles: MediaFiles,
    private val outgoing: OutgoingFiles,
    private val notifier: Notifier,
    existingSessionId: String?,
    initialTitle: String?,
    val readOnly: Boolean,
    /** The profile's permanent "Bot Chat". It can be continued, never renamed or archived from here. */
    val botChat: Boolean,
    private val client: ClientInfo,
) {
    val profileName: String = link.profile.name
    private val connectionId = link.connectionId

    var sessionId: String? = existingSessionId
        private set
    var title by mutableStateOf(initialTitle)
        private set
    var timeline by mutableStateOf(ChatTimeline())
        private set
    var loading by mutableStateOf(existingSessionId != null)
        private set
    var loadingOlder by mutableStateOf(false)
        private set
    var error by mutableStateOf<UiError?>(null)
        private set
    var linkStatus by mutableStateOf<ProfileLink.Status>(ProfileLink.Status.Connecting)
        private set
    var draft by mutableStateOf("")
        private set

    /** Files waiting in the composer. They leave the phone only when the user taps send. */
    var attachments by mutableStateOf<List<OutgoingFile>>(emptyList())
        private set
    /** True while attachments are being uploaded for a message. */
    var staging by mutableStateOf(false)
        private set
    var transcribing by mutableStateOf(false)
        private set
    var commands by mutableStateOf<List<SlashCommand>>(emptyList())
        private set
    /** Set once the chat was archived from here. The screen then leaves. */
    var archived by mutableStateOf(false)
        private set
    var busyMutating by mutableStateOf(false)
        private set
    val media = mutableStateMapOf<String, MediaState>()

    /** Never for the profile's "Bot Chat": its title is how the gateway and Desktop find it. */
    val canOrganize: Boolean get() = sessionId != null && !readOnly && revision != null && !botChat && title != SessionRow.BOT_CHAT_TITLE

    /** `request_id` for creating this chat on the gateway. Stored with the first message so a retry lands in the same chat. */
    private var createRequestId: String? = null
    private var revision: Long? by mutableStateOf(null)
    /** Exact payloads of messages still owed to the gateway, by submission id. */
    private val owed = HashMap<String, ChatStore.Pending>()
    private val restored = CompletableDeferred<Unit>()
    private val syncLock = Mutex()
    private val jobs = ArrayList<Job>()
    private val mediaJobs = HashMap<String, Job>()
    private var draftJob: Job? = null
    private var stagingJob: Job? = null
    private var transcribeJob: Job? = null

    init {
        link.retain()
        track()
        jobs += scope.launch {
            // What the phone already has: the draft, the last seen page, and messages still owed to the gateway.
            draft = store.draft(sessionId)
            sessionId?.let { id -> store.cachedTranscript(id)?.let { timeline = timeline.withTranscript(it, null) } }
            for (pending in store.pending(sessionId)) {
                createRequestId = createRequestId ?: pending.createRequestId
                owed[pending.submissionId] = pending
                timeline = timeline.withLocalMessage(pending.displayText ?: pending.text, pending.submissionId, pending.attachmentNames)
                    .withDelivery(pending.submissionId, TimelineItem.Delivery.UNCERTAIN).copy(running = false)
            }
            restored.complete(Unit)
        }
        jobs += scope.launch {
            link.events.collect { envelope ->
                val event = envelope.event
                val id = sessionId
                if (event is GatewayEvent.SessionTitle && id != null && (envelope.sessionId ?: event.sessionId) == id) title = event.title
                // The gateway names a new chat a little after its first reply and only announces
                // "some chat changed". Ask for this chat's title then.
                if (event is GatewayEvent.SessionsChanged && id != null && title.isNullOrBlank()) refreshTitle(id)
                if (envelope.sessionId != null && envelope.sessionId == id) {
                    if (event is GatewayEvent.MessageDelta && event.text != null) {
                        // Reply text arrives in many small pieces. Showing each one alone would redraw
                        // and re-read the whole reply every time, so they are shown in small batches.
                        heldDeltas += envelope
                        if (deltaJob?.isActive != true) deltaJob = launch {
                            delay(DELTA_BATCH_MS)
                            showHeldDeltas()
                        }
                        return@collect
                    }
                    // Anything else keeps its place in the order: the held text goes first.
                    showHeldDeltas()
                    if (event is GatewayEvent.SessionInfo) event.revision?.let { revision = it }
                    if (event is GatewayEvent.MessageComplete) event.submissionId?.let { settled(it) }
                    if (event is GatewayEvent.ReplayGap) {
                        // The server says this client missed frames it can no longer replay.
                        timeline = timeline.copy(lastSeq = null)
                        launch { resync() }
                    } else {
                        timeline = timeline.apply(envelope)
                    }
                }
            }
        }
        jobs += scope.launch {
            var seen = 0
            link.generation.collect { generation ->
                if (generation > seen) {
                    seen = generation
                    resync()
                    if (commands.isEmpty()) loadCommands()
                }
            }
        }
        jobs += scope.launch { link.status.collect { linkStatus = it } }
    }

    private val heldDeltas = ArrayList<app.hermob.core.protocol.EventEnvelope>()
    private var deltaJob: Job? = null

    private fun showHeldDeltas() {
        if (heldDeltas.isEmpty()) return
        var next = timeline
        heldDeltas.forEach { next = next.apply(it) }
        heldDeltas.clear()
        timeline = next
    }

    fun dispose() {
        jobs.forEach { it.cancel() }
        titleJob?.cancel()
        mediaJobs.values.forEach { it.cancel() }
        stagingJob?.cancel()
        transcribeJob?.cancel()
        link.release()
    }

    private fun track() {
        val id = sessionId ?: return
        notifier.track(Notifier.Target(connectionId, profileName, id, readOnly))
        notifier.cancel(connectionId, profileName, id)
    }

    fun dismissError() {
        error = null
    }

    fun onDraftChange(text: String) {
        draft = text
        draftJob?.cancel()
        val key = sessionId
        draftJob = scope.launch {
            delay(DRAFT_SAVE_DELAY_MS)
            store.saveDraft(key, text)
        }
    }

    /** After every (re)connect: resubscribe, catch up, and settle messages whose delivery is unknown. */
    private suspend fun resync() = syncLock.withLock {
        restored.await()
        showHeldDeltas()
        val id = sessionId ?: run {
            // A new chat whose first message never got a receipt: finish creating it, same request id.
            if (createRequestId == null) return@withLock
            when (val created = createSession()) {
                is HermesResult.Ok -> created.value
                is HermesResult.Failed -> return@withLock
            }
        }
        val replayed = replayMissed(id)
        val snapshot = when (val r = link.call("session.resume", Requests.sessionResume(id))) {
            is HermesResult.Ok -> (r.value as? JsonObject)?.let(SessionSnapshot::fromResult)
            is HermesResult.Failed -> {
                loading = false
                error = r.failure.toUiError(probing = false)
                return@withLock
            }
        }
        if (snapshot == null || (snapshot.profileName != null && snapshot.profileName != profileName)) {
            loading = false
            error = UiError(R.string.error_protocol)
            return@withLock
        }
        snapshot.title?.takeIf { it.isNotBlank() }?.let { title = it }
        snapshot.revision?.let { revision = it }
        if (!replayed) {
            timeline = timeline.resetToSnapshot(snapshot.lastSequence, snapshot.replayEpoch)
            when (val r = link.call("session.transcript", Requests.transcript(id, PAGE))) {
                is HermesResult.Ok -> (r.value as? JsonObject)?.let(TranscriptPage::fromResult)?.let { page ->
                    timeline = timeline.withTranscript(page.rows, page.nextCursor)
                    store.saveTranscript(id, page.rows, page.nextCursor)
                    // The gateway has these. They are no longer owed.
                    page.rows.mapNotNull { it.submissionId }.forEach { settled(it) }
                }
                is HermesResult.Failed -> error = r.failure.toUiError(probing = false)
            }
        }
        timeline = timeline.withPendingPrompts(snapshot.prompts, snapshot.running, snapshot.executionGeneration)
        loading = false
        reconcileUncertain(id)
    }

    /** True when the replay ring still had everything this client missed. */
    private suspend fun replayMissed(id: String): Boolean {
        val lastSeq = timeline.lastSeq ?: return false
        val epoch = timeline.replayEpoch ?: return false
        val params = buildJsonObject {
            put("session_id", id)
            put("last_sequence", lastSeq)
            put("replay_epoch", epoch)
        }
        val batch = when (val r = link.call("session.events.since", params)) {
            is HermesResult.Ok -> (r.value as? JsonObject)?.let(ReplayBatch::fromResult) ?: return false
            is HermesResult.Failed -> return false
        }
        if (batch.snapshotRequired || batch.truncated) return false
        batch.events.forEach { timeline = timeline.apply(it) }
        return true
    }

    private var titleJob: Job? = null

    private fun refreshTitle(id: String) {
        if (titleJob?.isActive == true) return
        titleJob = scope.launch {
            delay(TITLE_REFRESH_DELAY_MS)
            val r = link.call("session.list", Requests.sessionList("live", 100))
            if (r is HermesResult.Ok) {
                (r.value as? JsonObject)?.let(SessionRow::listFromResult)?.firstOrNull { it.sessionId == id }?.title?.let { if (title.isNullOrBlank()) title = it }
            }
        }
    }

    private suspend fun loadCommands() {
        // The live catalog of this profile. If it cannot be read the picker simply stays hidden.
        val r = link.call("commands.catalog", JsonObject(emptyMap()))
        if (r is HermesResult.Ok) (r.value as? JsonObject)?.let { commands = SlashCommand.listFromResult(it) }
    }

    private suspend fun settled(submissionId: String) {
        owed.remove(submissionId)
        store.removePending(submissionId)
    }

    /**
     * The only automatic resend in the app: the same payload with the same `submission_id`, which
     * the gateway treats as one admission. It cannot start a second turn.
     */
    private suspend fun reconcileUncertain(id: String) {
        val uncertain = timeline.items.filterIsInstance<TimelineItem.User>()
            .filter { it.delivery == TimelineItem.Delivery.UNCERTAIN && it.submissionId != null }
        for (message in uncertain) {
            val payload = owed[message.submissionId] ?: continue
            submit(id, payload)
        }
    }

    // ---- composing ----

    val canSend: Boolean
        get() = !readOnly && !staging && !transcribing &&
            (draft.isNotBlank() || attachments.any { it.imageMime == null })

    /** An image alone has no text to carry it: the gateway's `prompt.submit` needs text. */
    val needsTextForImages: Boolean get() = draft.isBlank() && attachments.isNotEmpty() && attachments.all { it.imageMime != null }

    fun addAttachment(staged: OutgoingFiles.Staged) {
        when (staged) {
            is OutgoingFiles.Staged.Ok ->
                if (attachments.size >= OutgoingFiles.MAX_ATTACHMENTS) {
                    outgoing.discard(staged.file)
                    error = UiError(R.string.error_too_many_attachments)
                } else attachments = attachments + staged.file
            is OutgoingFiles.Staged.TooLarge -> error = UiError(R.string.error_attachment_too_large, arg = (staged.limitBytes shr 20).toString())
            OutgoingFiles.Staged.Unreadable -> error = UiError(R.string.error_attachment_unreadable)
        }
    }

    /** Copies what the user picked into the app's cache. Nothing is uploaded yet. */
    fun attach(uri: Uri) {
        scope.launch { addAttachment(outgoing.stage(uri)) }
    }

    /** An empty file for the camera or the recorder, and the address to hand to the camera app. */
    fun newCapture(extension: String): Pair<File, Uri> = outgoing.newCapture(extension)

    fun attachCaptured(file: File, mime: String?) {
        scope.launch { addAttachment(outgoing.adopt(file, mime)) }
    }

    fun discardCapture(file: File) {
        file.parentFile?.deleteRecursively()
    }

    /** Writes a downloaded file to a place the user picked in the system file dialog. */
    fun saveCopy(local: LocalMedia, write: (File) -> Boolean) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { try { write(local.file) } catch (e: java.io.IOException) { false } }
            if (!ok) error = UiError(R.string.media_save_failed)
        }
    }

    fun removeAttachment(file: OutgoingFile) {
        if (staging) return
        attachments = attachments - file
        outgoing.discard(file)
    }

    fun send() {
        if (!canSend) return
        val text = draft.trim()
        val files = attachments
        if (files.isEmpty() && looksLikeCommand(text)) {
            runCommand(text)
            return
        }
        if (files.isEmpty()) {
            draft = ""
            draftJob?.cancel()
            dispatchMessage(ChatStore.Pending(UUID.randomUUID().toString(), text, null))
            return
        }
        staging = true
        stagingJob = scope.launch {
            try {
                val id = when (val created = createSession()) {
                    is HermesResult.Ok -> created.value
                    is HermesResult.Failed -> {
                        error = created.failure.toUiError(probing = false)
                        return@launch
                    }
                }
                val images = ArrayList<ImageRef>()
                val references = ArrayList<String>()
                for (file in files) {
                    when (val staged = stage(id, file)) {
                        is HermesResult.Ok -> staged.value.fold({ images += it }, { references += it })
                        is HermesResult.Failed -> {
                            // Nothing was sent. The text and the files stay in the composer.
                            error = attachmentError(staged.failure)
                            return@launch
                        }
                    }
                }
                val wire = (listOf(text) + references).filter { it.isNotBlank() }.joinToString("\n")
                attachments = emptyList()
                files.forEach(outgoing::discard)
                draft = ""
                draftJob?.cancel()
                dispatchMessage(
                    ChatStore.Pending(UUID.randomUUID().toString(), wire, null, images, text.takeIf { it != wire }, files.map { it.name })
                )
            } finally {
                staging = false
            }
        }
    }

    /** Stops an upload that is under way. Nothing has been submitted at that point. */
    fun cancelStaging() {
        stagingJob?.cancel()
    }

    private class Either<A, B>(private val a: A?, private val b: B?) {
        fun fold(onA: (A) -> Unit, onB: (B) -> Unit) = if (a != null) onA(a) else onB(b!!)
    }

    /** Puts one file on the gateway: an image reference for the model, or an `@file:` line for the prompt. */
    private suspend fun stage(id: String, file: OutgoingFile): HermesResult<Either<ImageRef, String>> {
        if (file.imageMime != null) {
            // Checked again here: the gateway stores whatever bytes it is given as an image.
            val bytes = withContext(Dispatchers.IO) { file.file.readBytes() }
            if (MediaTypes.sniffImage(bytes.copyOf(minOf(16, bytes.size))) == null || bytes.size > OutgoingFiles.IMAGE_LIMIT) {
                return HermesResult.Failed(HermesFailure.Refused(RefusalReason.INVALID_PARAMS, "not_an_image"))
            }
            val encoded = withContext(Dispatchers.Default) { Base64.encodeToString(bytes, Base64.NO_WRAP) }
            return when (val r = link.call("image.attach_bytes", Requests.imageAttachBytes(id, encoded, file.name), timeoutMs = UPLOAD_TIMEOUT_MS)) {
                is HermesResult.Ok -> (r.value as? JsonObject)?.let(ImageRef::fromResult)?.let { HermesResult.Ok(Either(it, null)) }
                    ?: HermesResult.Failed(HermesFailure.Protocol("image.attach_bytes"))
                is HermesResult.Failed -> r
            }
        }
        val body = file.file.asRequestBody(file.mime.toMediaTypeOrNull())
        val stagedUpload = when (val r = repository.uploadFile(connectionId, profileName, file.name, body)) {
            is HermesResult.Ok -> r.value
            is HermesResult.Failed -> return r
        }
        return when (val r = link.call("file.attach", Requests.fileAttach(id, file.name, stagedUpload))) {
            is HermesResult.Ok -> ((r.value as? JsonObject)?.get("ref_text") as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.let { HermesResult.Ok(Either(null, it)) } ?: HermesResult.Failed(HermesFailure.Protocol("file.attach"))
            is HermesResult.Failed -> r
        }
    }

    private fun attachmentError(failure: HermesFailure): UiError = when {
        failure is HermesFailure.Refused && failure.rawReason == HermesHttp.TOO_LARGE -> UiError(R.string.error_attachment_refused_size)
        failure is HermesFailure.Refused && failure.rawReason == "not_an_image" -> UiError(R.string.error_attachment_unreadable)
        failure == HermesFailure.UnknownOutcome || failure == HermesFailure.Offline -> UiError(R.string.error_attachment_upload)
        else -> failure.toUiError(probing = false)
    }

    /** Shows the bubble, writes the ledger, then talks to the gateway. In that order. */
    private fun dispatchMessage(message: ChatStore.Pending) {
        val existing = sessionId
        val createId = if (existing == null) createRequestId ?: UUID.randomUUID().toString().also { createRequestId = it } else null
        val pending = message.copy(createRequestId = createId)
        owed[pending.submissionId] = pending
        timeline = timeline.withLocalMessage(pending.displayText ?: pending.text, pending.submissionId, pending.attachmentNames)
        scope.launch {
            // On disk before anything goes on the wire.
            store.addPending(pending, existing)
            store.saveDraft(existing, "")
            val id = existing ?: when (val created = createSession()) {
                is HermesResult.Ok -> created.value
                is HermesResult.Failed -> {
                    settle(pending, created.failure)
                    return@launch
                }
            }
            notifier.turnStarted(connectionId, profileName, id)
            submit(id, pending)
        }
    }

    private suspend fun createSession(): HermesResult<String> {
        sessionId?.let { return HermesResult.Ok(it) }
        val requestId = createRequestId ?: UUID.randomUUID().toString().also { createRequestId = it }
        // No title: a titled create would reopen an existing chat with the same title.
        return when (val r = link.call("session.create", Requests.sessionCreate(requestId, client.name, client.version))) {
            is HermesResult.Ok -> {
                val snapshot = (r.value as? JsonObject)?.let(SessionSnapshot::fromResult)
                    ?: return HermesResult.Failed(HermesFailure.Protocol("session.create"))
                sessionId = snapshot.sessionId
                revision = snapshot.revision
                timeline = timeline.copy(lastSeq = snapshot.lastSequence, replayEpoch = snapshot.replayEpoch)
                store.attachPending(requestId, snapshot.sessionId)
                // A draft typed before the chat existed now belongs to it.
                store.saveDraft(null, "")
                track()
                HermesResult.Ok(snapshot.sessionId)
            }
            is HermesResult.Failed -> r
        }
    }

    private suspend fun submit(id: String, pending: ChatStore.Pending) {
        val params = Requests.promptSubmit(id, pending.text, pending.submissionId, pending.images)
        when (val result = link.call("prompt.submit", params)) {
            // A receipt means the gateway stored the prompt durably. The turn may still be queued.
            is HermesResult.Ok ->
                if ((result.value as? JsonObject)?.let(AdmissionStatus::fromResult) != null) {
                    settled(pending.submissionId)
                    timeline = timeline.withDelivery(pending.submissionId, TimelineItem.Delivery.SENT)
                } else {
                    timeline = timeline.withDelivery(pending.submissionId, TimelineItem.Delivery.UNCERTAIN)
                }
            is HermesResult.Failed -> settle(pending, result.failure)
        }
    }

    /** Sorts a failed send into "may have arrived, keep and reconcile" or "definitely not accepted". */
    private suspend fun settle(pending: ChatStore.Pending, failure: HermesFailure) {
        when (failure) {
            HermesFailure.UnknownOutcome, HermesFailure.Offline, is HermesFailure.Tls, is HermesFailure.ServerError ->
                timeline = timeline.withDelivery(pending.submissionId, TimelineItem.Delivery.UNCERTAIN).copy(running = false)
            else -> {
                settled(pending.submissionId)
                error = if ((failure as? HermesFailure.Refused)?.reason == RefusalReason.QUEUE_FULL) UiError(R.string.error_queue_full)
                else failure.toUiError(probing = false)
                timeline = timeline.withDelivery(pending.submissionId, TimelineItem.Delivery.FAILED).copy(running = false)
                // Hand the text back so it is not lost.
                if (draft.isBlank()) onDraftChange(pending.displayText ?: pending.text)
            }
        }
    }

    // ---- slash commands ----

    /** With a catalog: the first word must be in it. Without one: only a bare `/word` counts, so a path is never dispatched. */
    private fun looksLikeCommand(text: String): Boolean {
        if (!text.startsWith("/")) return false
        val name = text.substringBefore(' ').substringBefore('\n').lowercase()
        return if (commands.isNotEmpty()) commands.any { it.name.lowercase() == name } else COMMAND_NAME.matches(text)
    }

    /**
     * Runs what the user typed through `command.dispatch`. The gateway decides: it answers
     * directly, turns the command into a prompt, or refuses. A refusal never becomes a prompt.
     */
    private fun runCommand(text: String) {
        val name = text.substringBefore(' ').substringBefore('\n').drop(1)
        val arg = text.drop(name.length + 1).trim()
        draft = ""
        draftJob?.cancel()
        scope.launch {
            store.saveDraft(sessionId, "")
            when (val r = link.call("command.dispatch", Requests.commandDispatch(name, arg, sessionId))) {
                is HermesResult.Ok -> {
                    val result = (r.value as? JsonObject)?.let(CommandResult::fromResult)
                    val message = result?.message
                    when {
                        result == null -> error = UiError(R.string.error_protocol)
                        (result.type == "send" || result.type == "skill") && !message.isNullOrBlank() -> {
                            result.notice?.takeIf { it.isNotBlank() }?.let { timeline = timeline.withNote(it) }
                            dispatchMessage(ChatStore.Pending(UUID.randomUUID().toString(), message, null, displayText = result.display?.takeIf { it.isNotBlank() } ?: text))
                        }
                        !result.output.isNullOrBlank() -> timeline = timeline.withNote(result.output!!)
                        else -> timeline = timeline.withNote(text)
                    }
                }
                is HermesResult.Failed -> {
                    val refused = r.failure as? HermesFailure.Refused
                    error = if (refused?.rawReason == "unsupported_command") UiError(R.string.error_command_unsupported)
                    else r.failure.toUiError(probing = false)
                    if (draft.isBlank()) onDraftChange(text)
                }
            }
        }
    }

    // ---- voice ----

    /** Sends a recording to the host's speech to text and puts the words into the composer for review. */
    fun transcribe(recording: File, mime: String) {
        if (transcribing) return
        transcribing = true
        transcribeJob = scope.launch {
            try {
                val dataUrl = withContext(Dispatchers.IO) { "data:$mime;base64," + Base64.encodeToString(recording.readBytes(), Base64.NO_WRAP) }
                when (val r = repository.transcribe(connectionId, dataUrl, mime)) {
                    is HermesResult.Ok ->
                        if (r.value.text.isBlank()) error = UiError(R.string.voice_no_speech)
                        else onDraftChange(listOf(draft.trim(), r.value.text.trim()).filter { it.isNotEmpty() }.joinToString(" "))
                    is HermesResult.Failed -> error = when {
                        r.failure is HermesFailure.Refused -> UiError(R.string.voice_unavailable)
                        else -> r.failure.toUiError(probing = false)
                    }
                }
            } finally {
                transcribing = false
                recording.parentFile?.deleteRecursively()
            }
        }
    }

    fun cancelTranscribe() {
        transcribeJob?.cancel()
    }

    // ---- turn control ----

    fun stop() {
        val id = sessionId ?: return
        val generation = timeline.executionGeneration ?: return
        scope.launch {
            val result = link.call("session.interrupt", Requests.interrupt(id, generation))
            // stale_generation means the turn already ended. Nothing to tell the user.
            if (result is HermesResult.Failed && (result.failure as? HermesFailure.Refused)?.rawReason != "stale_generation") {
                error = result.failure.toUiError(probing = false)
            }
        }
    }

    /** Called only from an explicit tap on the card. */
    fun answer(approval: TimelineItem.Approval, choice: String) {
        val id = sessionId ?: return
        val generation = approval.executionGeneration ?: return
        if (approval.state != TimelineItem.ApprovalState.PENDING || choice !in approval.choices) return
        respond(approval.promptId, "approval.respond", Requests.approvalRespond(id, generation, approval.promptId, choice))
    }

    /** Called only from an explicit tap on the card. An empty [answer] skips the question. */
    fun answer(clarify: TimelineItem.Clarify, answer: String) {
        val id = sessionId ?: return
        val generation = clarify.executionGeneration ?: return
        if (clarify.state != TimelineItem.ApprovalState.PENDING) return
        respond(clarify.promptId, "clarify.respond", Requests.clarifyRespond(id, generation, clarify.promptId, answer))
    }

    private fun respond(promptId: String, method: String, params: JsonObject) {
        timeline = timeline.withApprovalState(promptId, TimelineItem.ApprovalState.RESPONDING)
        scope.launch {
            when (val r = link.call(method, params)) {
                // `resolved` and `already_resolved` both mean this card is finished.
                is HermesResult.Ok -> timeline = timeline.withApprovalState(promptId, TimelineItem.ApprovalState.SETTLED)
                is HermesResult.Failed -> {
                    // An old generation means the turn that asked is over: the card can no longer be answered.
                    val gone = (r.failure as? HermesFailure.Refused)?.reason in setOf(RefusalReason.STALE_GENERATION, RefusalReason.NOT_FOUND)
                    timeline = timeline.withApprovalState(promptId, if (gone) TimelineItem.ApprovalState.SETTLED else TimelineItem.ApprovalState.PENDING)
                    error = if (gone) UiError(R.string.approval_expired) else r.failure.toUiError(probing = false)
                }
            }
        }
    }

    fun loadOlder() {
        val id = sessionId ?: return
        val cursor = timeline.olderCursor ?: return
        if (loadingOlder) return
        loadingOlder = true
        scope.launch {
            when (val r = link.call("session.transcript", Requests.transcript(id, PAGE, cursor))) {
                is HermesResult.Ok -> (r.value as? JsonObject)?.let(TranscriptPage::fromResult)?.let {
                    timeline = timeline.withOlder(it.rows, it.nextCursor)
                }
                is HermesResult.Failed -> error = r.failure.toUiError(probing = false)
            }
            loadingOlder = false
        }
    }

    // ---- rename and archive ----

    fun rename(newTitle: String) {
        val wanted = newTitle.trim()
        if (wanted.isEmpty() || wanted == title) return
        mutate({ id, rev -> Requests.rename(id, UUID.randomUUID().toString(), rev, wanted) }) { title = wanted }
    }

    fun archive() = mutate({ id, rev -> Requests.archive(id, UUID.randomUUID().toString(), rev, true) }) { archived = true }

    /**
     * `session.mutate` needs the session's current revision. A stale one is refused with the
     * fresh value, and the change is then tried once more. Never more than once.
     */
    private fun mutate(build: (String, Long) -> JsonObject, onDone: () -> Unit) {
        val id = sessionId ?: return
        var rev = revision ?: return
        if (busyMutating) return
        busyMutating = true
        scope.launch {
            try {
                repeat(2) { attempt ->
                    when (val r = link.call("session.mutate", build(id, rev))) {
                        is HermesResult.Ok -> {
                            ((r.value as? JsonObject)?.get("revision") as? JsonPrimitive)?.content?.toLongOrNull()?.let { revision = it }
                            onDone()
                            return@launch
                        }
                        is HermesResult.Failed -> {
                            val refused = r.failure as? HermesFailure.Refused
                            val fresh = refused?.revision
                            if (attempt == 0 && refused?.reason == RefusalReason.REVISION_CONFLICT && fresh != null) {
                                revision = fresh
                                rev = fresh
                            } else {
                                // -32603 was seen live on this call without any change applied.
                                error = if (r.failure is HermesFailure.ServerError) UiError(R.string.error_change_not_applied)
                                else r.failure.toUiError(probing = false)
                                return@launch
                            }
                        }
                    }
                }
            } finally {
                busyMutating = false
            }
        }
    }

    // ---- files the agent produced ----

    /** True only for a path that a reply in this very chat announced with a `MEDIA:` line. */
    private fun isOwnReference(path: String) = timeline.items.any { it is TimelineItem.Assistant && path in it.media }

    /**
     * Fetches one `MEDIA:` file of this chat. [preview] is the automatic fetch for inline images
     * and has a tighter size limit. Any other path is ignored: the download route would serve it.
     */
    fun loadMedia(path: String, preview: Boolean) {
        val id = sessionId ?: return
        if (!isOwnReference(path)) return
        val current = media[path]
        if (current is MediaState.Ready || current is MediaState.Loading) return
        if (preview && current is MediaState.Failed) return
        media[path] = MediaState.Loading(0, null)
        mediaJobs[path] = scope.launch {
            val limit = if (preview) MediaFiles.MAX_PREVIEW_BYTES else MediaFiles.MAX_FILE_BYTES
            var last = 0L
            val result = mediaFiles.fetch(connectionId, profileName, id, path, limit) { received, total ->
                // Progress arrives on an IO thread. Coarse steps keep the UI calm.
                if (received - last > 256 * 1024) {
                    last = received
                    scope.launch { if (media[path] is MediaState.Loading) media[path] = MediaState.Loading(received, total) }
                }
            }
            media[path] = when (result) {
                is HermesResult.Ok -> MediaState.Ready(result.value)
                is HermesResult.Failed -> MediaState.Failed(
                    when {
                        result.failure is HermesFailure.Refused && (result.failure as HermesFailure.Refused).rawReason == HermesHttp.TOO_LARGE ->
                            UiError(if (preview) R.string.media_too_large_preview else R.string.media_too_large)
                        result.failure is HermesFailure.Refused -> UiError(R.string.media_unavailable)
                        else -> result.failure.toUiError(probing = false)
                    }
                )
            }
        }
    }

    /** Looks only in the phone's cache. Used to show files while offline. */
    fun peekMedia(path: String) {
        val id = sessionId ?: return
        if (!isOwnReference(path) || media[path] != null) return
        scope.launch {
            mediaFiles.cached(connectionId, profileName, id, path)?.let { if (media[path] == null) media[path] = MediaState.Ready(it) }
        }
    }

    fun cancelMedia(path: String) {
        mediaJobs.remove(path)?.cancel()
        media.remove(path)
    }

    fun shareUri(local: LocalMedia) = mediaFiles.shareUri(local)

    fun kindOf(path: String): MediaKind = MediaTypes.kindOf(path)

    private companion object {
        const val PAGE = 100
        const val DRAFT_SAVE_DELAY_MS = 400L
        const val DELTA_BATCH_MS = 100L
        const val UPLOAD_TIMEOUT_MS = 180_000L
        const val TITLE_REFRESH_DELAY_MS = 1_500L
        val COMMAND_NAME = Regex("/[a-zA-Z][a-zA-Z0-9_-]{0,40}")
    }
}
