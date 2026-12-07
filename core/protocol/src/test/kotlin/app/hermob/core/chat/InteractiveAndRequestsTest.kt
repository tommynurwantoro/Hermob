package app.hermob.core.chat

import app.hermob.core.protocol.CommandResult
import app.hermob.core.protocol.EventEnvelope
import app.hermob.core.protocol.GatewayEvent
import app.hermob.core.protocol.ImageRef
import app.hermob.core.protocol.JsonRpc
import app.hermob.core.protocol.Requests
import app.hermob.core.protocol.SlashCommand
import app.hermob.core.protocol.TranscriptRow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Clarify has no capture file yet. The payload keys used here are the ones in the pinned source
 * (`gateway/session_pending_controls.py:44-52`) and the ones the app received from the real
 * gateway on 2026-11-27 (question "Pick one option...", two choices, answered from the phone).
 */
class InteractiveAndRequestsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun event(type: String, seq: Long, payload: String) = EventEnvelope(type, "s1", seq, "e1", 1, 3, null, json(payload))

    private val clarify = event(
        "clarify.request", 5,
        """{"kind":"clarify","prompt_id":"p1","execution_generation":3,"question":"Pick one","choices":["Alpha","Bravo"],"multi_select":false}""",
    )

    /** Row shape seen from the real gateway on 2026-11-27 (profile with a hidden Bot Chat), ids replaced. */
    @Test
    fun `bot chat is looked up by exact title without scope or picker, and its row is recognised`() {
        val params = Requests.sessionByTitle(app.hermob.core.protocol.SessionRow.BOT_CHAT_TITLE)
        assertEquals(setOf("title", "include_hidden"), params.keys)
        assertEquals("\"Bot Chat\"", params["title"].toString())
        fun lookup(title: String, rootTitle: String?) = app.hermob.core.protocol.SessionRow.botChatFromResult(
            json(
                """{"scope":"stored","sessions":[{"session_id":"local-aa","id":"local-root","resolved_id":"local-aa","title":"$title",""" +
                    (if (rootTitle != null) """"root_title":"$rootTitle",""" else "") +
                    """"source":"local","started_at":1.0,"message_count":222,"running":false}]}""",
            ),
        )
        val plain = lookup("Bot Chat", "Bot Chat")!!
        assertTrue(plain.isBotChat && !plain.isReadOnly)
        // A compressed chat: the newest segment has its own title, the root keeps the identity (seen live).
        val compressed = lookup("Bot Chat #2", "Bot Chat")!!
        assertEquals("local-aa", compressed.sessionId)
        assertTrue(compressed.isBotChat)
        assertEquals(null, lookup("Something else", "Something else"))
        assertEquals(null, lookup("Bot Chat", "Renamed root"))
        assertTrue(lookup("Bot Chat", null)!!.isBotChat)
        assertEquals(null, app.hermob.core.protocol.SessionRow.botChatFromResult(json("""{"sessions":[]}""")))
    }

    @Test
    fun `clarify card appears once, settles when anyone answers, and cannot reopen`() {
        var timeline = ChatTimeline().apply(clarify).apply(clarify)
        val card = assertIs<TimelineItem.Clarify>(timeline.items.single())
        assertEquals(listOf("Alpha", "Bravo"), card.choices)
        assertEquals(3L, card.executionGeneration)
        assertEquals(TimelineItem.ApprovalState.PENDING, card.state)

        timeline = timeline.apply(event("clarify.settled", 6, """{"prompt_id":"p1","execution_generation":3}"""))
        assertEquals(TimelineItem.ApprovalState.SETTLED, (timeline.items.single() as TimelineItem.Clarify).state)
        // A late duplicate of the request is older than what was already applied.
        timeline = timeline.apply(clarify)
        assertEquals(TimelineItem.ApprovalState.SETTLED, (timeline.items.single() as TimelineItem.Clarify).state)
    }

    @Test
    fun `a clarify that is no longer listed after reconnect is closed`() {
        val pending = ChatTimeline().apply(clarify)
        val after = pending.withPendingPrompts(emptyList(), running = false, executionGeneration = 3)
        assertEquals(TimelineItem.ApprovalState.SETTLED, (after.items.single() as TimelineItem.Clarify).state)
        val still = pending.withPendingPrompts(listOf(clarify.event), running = true, executionGeneration = 3)
        assertEquals(TimelineItem.ApprovalState.PENDING, (still.items.single() as TimelineItem.Clarify).state)
        assertIs<GatewayEvent.ClarifyRequest>(clarify.event)
    }

    /** Crash found on 2026-11-27: a long compressed chat had the same tool call id on two history rows. */
    @Test
    fun `history rows that repeat a tool call id or row id still get unique keys`() {
        val page = listOf(
            TranscriptRow("tool", "", null, null, "terminal", "ls", "call-1"),
            TranscriptRow("assistant", "one", 7, null, null, null, null),
            TranscriptRow("tool", "", null, null, "terminal", "ls", "call-1"),
            TranscriptRow("tool", "", null, null, "terminal", "ls", "call-1"),
            TranscriptRow("assistant", "two", 7, null, null, null, null),
        )
        val timeline = ChatTimeline().withTranscript(page, "c1")
        assertEquals(5, timeline.items.size)
        assertEquals(5, timeline.items.map { it.key }.toSet().size)
        // An older page that repeats ids inside itself: nothing clashes with what is already shown.
        val older = timeline.withOlder(
            listOf(
                TranscriptRow("tool", "", null, null, "terminal", "pwd", "call-0"),
                TranscriptRow("tool", "", null, null, "terminal", "pwd", "call-0"),
            ),
            null,
        )
        assertEquals(7, older.items.size)
        assertEquals(7, older.items.map { it.key }.toSet().size)
        // Reloading the same page gives the same keys, so the list does not jump.
        assertEquals(timeline.items.map { it.key }, timeline.withTranscript(page, "c1").items.map { it.key })
    }

    @Test
    fun `tool calls read from history claim no result`() {
        val rows = listOf(TranscriptRow("tool", "", null, null, "terminal", "sleep 20", "call-1"))
        val tool = assertIs<TimelineItem.Tool>(ChatTimeline().withTranscript(rows, null).items.single())
        assertEquals(TimelineItem.ToolState.PAST, tool.state)
    }

    @Test
    fun `local message keeps its attachment names and a note is local only`() {
        val timeline = ChatTimeline().withLocalMessage("see file", "sub-1", listOf("a.pdf")).withNote("output")
        assertEquals(listOf("a.pdf"), (timeline.items[0] as TimelineItem.User).attachments)
        assertIs<TimelineItem.Note>(timeline.items[1])
        // A rebuild from the server drops what the server never had.
        assertTrue(timeline.resetToSnapshot(0, "e").items.none { it is TimelineItem.Note })
    }

    @Test
    fun `request builders send exactly the documented keys`() {
        assertEquals(
            setOf("session_id", "text", "submission_id"),
            Requests.promptSubmit("s", "hi", "sub").keys,
        )
        val withImage = Requests.promptSubmit("s", "hi", "sub", listOf(ImageRef("/cache/x.png", "image/png")))
        assertEquals("""[{"path":"/cache/x.png","mime":"image/png"}]""", withImage.getValue("attachments").toString())

        assertEquals(setOf("session_id", "execution_generation", "prompt_id", "answer"), Requests.clarifyRespond("s", 3, "p", "").keys)
        assertEquals("""["Alpha","B \"q\""]""", Requests.multiSelectAnswer(listOf("Alpha", "B \"q\"")))

        val rename = Requests.rename("s", "r", 7, "New title")
        assertEquals(setOf("session_id", "request_id", "expected_revision", "operation", "payload"), rename.keys)
        assertEquals("""{"title":"New title"}""", rename.getValue("payload").toString())
        assertEquals("""{"archived":true}""", Requests.archive("s", "r", 7, true).getValue("payload").toString())

        assertEquals(setOf("name"), Requests.commandDispatch("help", "", null).keys)
        assertEquals(setOf("name", "arg", "session_id"), Requests.commandDispatch("title", "x", "s").keys)
        assertEquals(setOf("session_id", "content_base64", "filename"), Requests.imageAttachBytes("s", "AAAA", "a.png").keys)
        val staged = json("""{"install_id":"i","path":"/p","profile_home":"/h"}""")
        assertEquals(staged, Requests.fileAttach("s", "a.txt", staged).getValue("staged_upload"))
    }

    @Test
    fun `no builder can name a profile`() {
        val all: List<JsonObject> = listOf(
            Requests.promptSubmit("s", "t", "u"), Requests.clarifyRespond("s", 1, "p", "a"), Requests.rename("s", "r", 1, "t"),
            Requests.archive("s", "r", 1, true), Requests.commandDispatch("help", null, "s"), Requests.imageAttachBytes("s", "A", "f"),
            Requests.fileAttach("s", "n", JsonObject(emptyMap())), Requests.sessionList("live", 10), Requests.sessionResume("s"),
        )
        assertTrue(all.none { "profile" in it.keys })
        assertFailsWith<IllegalArgumentException> { JsonRpc.request("1", "session.list", json("""{"profile":"gamu"}""")) }
    }

    @Test
    fun `catalog pairs and dispatch results decode leniently`() {
        // Shape from tui_gateway/command_discovery.py: pairs is a list of [key, description].
        val catalog = json("""{"pairs":[["/help","Show commands"],["/help","dup"],["bad"],[5,"x"],["/x"]],"skill_count":0}""")
        assertEquals(listOf(SlashCommand("/help", "Show commands"), SlashCommand("/x", "")), SlashCommand.listFromResult(catalog))
        assertEquals(emptyList(), SlashCommand.listFromResult(json("""{"pairs":"nope"}""")))
        val result = CommandResult.fromResult(json("""{"type":"exec","output":"hi","extra":1}"""))
        assertEquals("exec", result.type)
        assertEquals("hi", result.output)
    }
}
