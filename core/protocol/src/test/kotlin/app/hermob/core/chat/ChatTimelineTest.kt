package app.hermob.core.chat

import app.hermob.core.protocol.Fixtures
import app.hermob.core.protocol.Fixtures.events
import app.hermob.core.protocol.Fixtures.responseTo
import app.hermob.core.protocol.JsonRpcFrame
import app.hermob.core.protocol.ReplayBatch
import app.hermob.core.protocol.SessionSnapshot
import app.hermob.core.protocol.TranscriptPage
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The reducer driven by frames captured from the real gateway. */
class ChatTimelineTest {
    private fun sessionEvents(name: String, conn: String = "a") =
        Fixtures.load(name).filter { it.conn == conn }.events().filter { it.sessionId != null }

    private fun submittedText(name: String, nth: Int = 0) =
        Fixtures.load(name).filter { !it.inbound && it.method == "prompt.submit" }[nth].params!!

    @Test
    fun `plain turn ends as one sent user message and one finished reply`() {
        val sent = submittedText("v5_default.jsonl")
        val submission = (sent["submission_id"] as kotlinx.serialization.json.JsonPrimitive).content
        var timeline = ChatTimeline().withLocalMessage("hello", submission)
        assertEquals(TimelineItem.Delivery.SENDING, (timeline.items.single() as TimelineItem.User).delivery)

        sessionEvents("v5_default.jsonl").forEach { timeline = timeline.apply(it) }

        assertEquals(2, timeline.items.size)
        assertEquals(TimelineItem.Delivery.SENT, assertIs<TimelineItem.User>(timeline.items[0]).delivery)
        val reply = assertIs<TimelineItem.Assistant>(timeline.items[1])
        assertTrue(reply.text.isNotBlank() && !reply.streaming && !reply.failed)
        assertTrue(!timeline.running && !timeline.thinking)
        // The capture is the second turn of a reused session, see contract section 15 on titled creates.
        assertEquals(sessionEvents("v5_default.jsonl").mapNotNull { it.executionGeneration }.last(), timeline.executionGeneration)
    }

    @Test
    fun `replaying every frame twice and out of order changes nothing`() {
        val events = sessionEvents("v5_default.jsonl")
        var once = ChatTimeline()
        events.forEach { once = once.apply(it) }
        var twice = ChatTimeline()
        events.forEach { twice = twice.apply(it).apply(it) }
        events.reversed().forEach { twice = twice.apply(it) }
        assertEquals(once, twice)
    }

    @Test
    fun `socket drop then replay gives the same reply as an uninterrupted stream`() {
        val capture = Fixtures.load("v6_default.jsonl")
        var timeline = ChatTimeline()
        sessionEvents("v6_default.jsonl", conn = "a").forEach { timeline = timeline.apply(it) }
        assertTrue(assertIs<TimelineItem.Assistant>(timeline.items.last()).streaming)

        val result = assertIs<JsonRpcFrame.Response>(capture.responseTo("session.events.since", conn = "b")).result as JsonObject
        ReplayBatch.fromResult(result).events.forEach { timeline = timeline.apply(it) }

        val reply = assertIs<TimelineItem.Assistant>(timeline.items.last())
        assertTrue(!reply.streaming && !timeline.running)
        val numbers = reply.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        assertEquals((1..120).map { it.toString() }, numbers)
    }

    @Test
    fun `approval shows pending, then settled, with the tool call between text`() {
        var timeline = ChatTimeline()
        val events = sessionEvents("v7_default.jsonl")
        val firstRequest = events.indexOfFirst { it.type == "approval.request" }
        events.take(firstRequest + 1).forEach { timeline = timeline.apply(it) }

        val pending = assertIs<TimelineItem.Approval>(timeline.items.last())
        assertEquals(TimelineItem.ApprovalState.PENDING, pending.state)
        assertTrue(pending.command.startsWith("rm -rf /tmp/hermob-approval-test-"))
        assertEquals(events[firstRequest].executionGeneration, pending.executionGeneration)

        events.drop(firstRequest + 1).forEach { timeline = timeline.apply(it) }
        val approvals = timeline.items.filterIsInstance<TimelineItem.Approval>()
        assertEquals(2, approvals.size)
        assertTrue(approvals.all { it.state == TimelineItem.ApprovalState.SETTLED })
        val tools = timeline.items.filterIsInstance<TimelineItem.Tool>()
        assertTrue(tools.isNotEmpty() && tools.none { it.state == TimelineItem.ToolState.RUNNING })
        assertEquals(TimelineItem.ToolState.FAILED, tools.first().state) // the denied run
        assertEquals(TimelineItem.ToolState.DONE, tools.last().state)
        assertTrue(!timeline.running)
    }

    @Test
    fun `a client that subscribes while an approval is pending gets the card from the snapshot`() {
        val capture = Fixtures.load("v7_default.jsonl")
        val result = assertIs<JsonRpcFrame.Response>(capture.responseTo("session.resume", conn = "c")).result as JsonObject
        val snapshot = SessionSnapshot.fromResult(result)!!
        assertEquals("default", snapshot.profileName)
        val timeline = ChatTimeline().withPendingPrompts(snapshot.prompts, snapshot.running, snapshot.executionGeneration)
        val card = assertIs<TimelineItem.Approval>(timeline.items.single())
        assertEquals(TimelineItem.ApprovalState.PENDING, card.state)
        assertEquals(snapshot.executionGeneration, card.executionGeneration)
    }

    @Test
    fun `media reference is lifted out of the reply text`() {
        var timeline = ChatTimeline()
        sessionEvents("v8_default.jsonl").forEach { timeline = timeline.apply(it) }
        val reply = assertIs<TimelineItem.Assistant>(timeline.items.last())
        assertEquals(listOf("/tmp/hermob-media-test.txt"), reply.media)
        assertTrue("MEDIA:" !in reply.text)
    }

    @Test
    fun `transcript reload keeps an unsent local message and drops it once the server has it`() {
        val capture = Fixtures.load("v5_default.jsonl")
        val page = TranscriptPage.fromResult(assertIs<JsonRpcFrame.Response>(capture.responseTo("session.transcript")).result as JsonObject)
        assertEquals(listOf("user", "assistant"), page.rows.takeLast(2).map { it.role })
        val serverSubmission = page.rows.last { it.role == "user" }.submissionId!!

        val waiting = ChatTimeline().withLocalMessage("not on the server yet", "local-1")
            .withDelivery("local-1", TimelineItem.Delivery.UNCERTAIN)
            .withTranscript(page.rows, page.nextCursor)
        assertEquals(page.rows.size + 1, waiting.items.size)
        assertEquals(TimelineItem.Delivery.UNCERTAIN, assertIs<TimelineItem.User>(waiting.items.last()).delivery)

        val arrived = ChatTimeline().withLocalMessage("same message", serverSubmission).withTranscript(page.rows, page.nextCursor)
        assertEquals(page.rows.size, arrived.items.size)
        assertTrue(arrived.items.filterIsInstance<TimelineItem.User>().all { it.delivery == TimelineItem.Delivery.SENT })
    }
}
