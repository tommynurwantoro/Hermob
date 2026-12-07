package app.hermob.core.protocol

import app.hermob.core.model.HermesFailure
import app.hermob.core.model.RefusalReason
import app.hermob.core.protocol.Fixtures.decodedInbound
import app.hermob.core.protocol.Fixtures.events
import app.hermob.core.protocol.Fixtures.responseTo
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Decodes frames captured from the real Hermes v0.23.4 gateway. No hand-written frames here. */
class RealGatewayFixtureTest {

    @Test
    fun `every inbound frame of every capture decodes`() {
        for (name in Fixtures.all) {
            val frames = Fixtures.load(name).decodedInbound()
            assertTrue(frames.isNotEmpty(), name)
            val bad = frames.filterIsInstance<JsonRpcFrame.Malformed>()
            assertTrue(bad.isEmpty(), "$name: $bad")
        }
    }

    @Test
    fun `socket opens with gateway ready and session authority`() {
        val first = Fixtures.load("v5_default.jsonl").events().first()
        val ready = assertIs<GatewayEvent.GatewayReady>(first.event)
        assertTrue(ready.sessionAuthority)
        assertEquals(null, first.sessionId)
    }

    @Test
    fun `session events carry strictly increasing seq`() {
        for (name in Fixtures.all) {
            val bySocketAndSession = Fixtures.load(name).filter { it.inbound }
                .mapNotNull { c -> (JsonRpc.decode(c.frame) as? JsonRpcFrame.Event)?.envelope?.let { c.conn to it } }
                .filter { it.second.seq != null }
                .groupBy({ it.first to it.second.sessionId }, { it.second.seq!! })
            assertTrue(bySocketAndSession.isNotEmpty(), name)
            for ((key, seqs) in bySocketAndSession) {
                assertEquals(seqs.sorted().distinct(), seqs, "$name $key")
            }
        }
    }

    @Test
    fun `plain turn streams deltas and completes with the submission id`() {
        val capture = Fixtures.load("v5_default.jsonl")
        val submitted = capture.first { !it.inbound && it.method == "prompt.submit" }.params!!
        val events = capture.events().map { it.event }

        val streamed = events.filterIsInstance<GatewayEvent.MessageDelta>().mapNotNull { it.text }.joinToString("")
        val complete = events.filterIsInstance<GatewayEvent.MessageComplete>().single()
        assertEquals("complete", complete.status)
        assertEquals(submitted.string("submission_id"), complete.submissionId)
        assertEquals(2, complete.rowIds.size)
        assertTrue(complete.text.isNotBlank())
        assertEquals(complete.text.trim(), streamed.trim())
    }

    @Test
    fun `resubmitting the same submission id is idempotent and a changed payload is refused`() {
        val capture = Fixtures.load("v5_default.jsonl")
        val first = assertIs<JsonRpcFrame.Response>(capture.responseTo("prompt.submit", nth = 0)).result as JsonObject
        val again = assertIs<JsonRpcFrame.Response>(capture.responseTo("prompt.submit", nth = 1)).result as JsonObject
        assertEquals("queued", first.string("status"))
        assertEquals(first.string("admission_id"), again.string("admission_id"))
        assertEquals("terminal", again.string("status"))

        val conflict = assertIs<JsonRpcFrame.Error>(capture.responseTo("prompt.submit", nth = 2))
        val failure = assertIs<HermesFailure.Refused>(conflict.toFailure())
        assertEquals(RefusalReason.ADMISSION_CONFLICT, failure.reason)
    }

    @Test
    fun `replay after a dropped socket is contiguous and ends with the completed turn`() {
        val capture = Fixtures.load("v6_default.jsonl")
        val lastSeenOnA = capture.filter { it.conn == "a" }.events().mapNotNull { it.seq }.max()
        val result = assertIs<JsonRpcFrame.Response>(capture.responseTo("session.events.since", conn = "b", nth = 0)).result
        val batch = ReplayBatch.fromResult(result as JsonObject)

        assertEquals(false, batch.snapshotRequired)
        assertEquals(lastSeenOnA + 1, batch.events.first().seq)
        assertEquals(batch.latestSeq, batch.events.last().seq)
        assertEquals((lastSeenOnA + 1..batch.latestSeq!!).toList(), batch.events.map { it.seq })
        assertTrue(batch.events.any { it.event is GatewayEvent.MessageComplete })
        // The epoch to replay against is the session's, not the one in gateway.ready.
        val ready = assertIs<GatewayEvent.GatewayReady>(capture.filter { it.conn == "b" }.events().first().event)
        assertTrue(batch.replayEpoch != ready.replayEpoch)
    }

    @Test
    fun `replay with a wrong epoch demands a snapshot`() {
        val capture = Fixtures.load("v6_default.jsonl")
        val result = assertIs<JsonRpcFrame.Response>(capture.responseTo("session.events.since", conn = "b", nth = 1)).result
        val batch = ReplayBatch.fromResult(result as JsonObject)
        assertTrue(batch.snapshotRequired)
        assertTrue(batch.events.isEmpty())
    }

    @Test
    fun `interrupt with an old generation maps to a stale generation refusal`() {
        val capture = Fixtures.load("v6_default.jsonl")
        val stale = assertIs<JsonRpcFrame.Error>(capture.responseTo("session.interrupt", nth = 0))
        assertEquals(RefusalReason.STALE_GENERATION, assertIs<HermesFailure.Refused>(stale.toFailure()).reason)
        assertIs<JsonRpcFrame.Response>(capture.responseTo("session.interrupt", nth = 1))
    }

    @Test
    fun `approval request, settle and late answer`() {
        val capture = Fixtures.load("v7_default.jsonl")
        val onA = capture.filter { it.conn == "a" }.events().map { it.event }
        val requests = onA.filterIsInstance<GatewayEvent.ApprovalRequest>()
        assertEquals(2, requests.size)
        for (request in requests) {
            assertTrue(request.command.startsWith("rm -rf /tmp/hermob-approval-test-"))
            assertTrue(request.choices.containsAll(listOf("once", "deny")))
            assertNotNull(request.executionGeneration)
            assertNotNull(request.timeoutSeconds)
        }
        val settled = onA.filterIsInstance<GatewayEvent.PromptSettled>().map { it.promptId }
        assertEquals(requests.map { it.promptId }, settled)

        // The second request was answered on socket b. Socket a answers late.
        val late = capture.filter { !it.inbound && it.conn == "a" && it.method == "approval.respond" }
        val lateReply = capture.first { it.inbound && it.conn == "a" && it.id == late[1].id && it.method == null }
        val result = assertIs<JsonRpcFrame.Response>(JsonRpc.decode(lateReply.frame)).result as JsonObject
        assertEquals("already_resolved", result.string("status"))
    }

    @Test
    fun `tool events around the approved command`() {
        val events = Fixtures.load("v7_default.jsonl").filter { it.conn == "a" }.events().map { it.event }
        val starts = events.filterIsInstance<GatewayEvent.ToolStart>()
        val completes = events.filterIsInstance<GatewayEvent.ToolComplete>()
        assertTrue(starts.isNotEmpty() && completes.isNotEmpty())
        assertTrue(starts.all { it.name == "terminal" && it.context!!.startsWith("rm -rf") })
        assertEquals(starts.map { it.toolId }.toSet(), completes.map { it.toolId }.toSet())
        assertEquals(false, completes.last().isError)
    }

    @Test
    fun `gui session reply carries a media reference`() {
        val events = Fixtures.load("v8_default.jsonl").events().map { it.event }
        val complete = events.filterIsInstance<GatewayEvent.MessageComplete>().single()
        val parsed = MediaReferenceParser.parse(complete.text)
        assertEquals(listOf("/tmp/hermob-media-test.txt"), parsed.references)
        assertTrue("MEDIA:" !in parsed.text)
    }

    @Test
    fun `unknown and unused event types are ignored, never malformed`() {
        val types = Fixtures.all.flatMap { Fixtures.load(it).events() }
            .filter { it.event is GatewayEvent.Ignored }.map { it.type }.toSet()
        assertTrue("agent.step" in types && "session.usage" in types, types.toString())
    }
}
