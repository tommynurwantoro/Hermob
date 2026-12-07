package app.hermob.core.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Shapes are the ones the owner's gateway returned on 2026-11-27 (`tools/phase0/probe_home.py`,
 * `probe_usage.py`, `probe_live_ids.py`), with ids, titles and previews replaced.
 */
class HomeTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun live(vararg statuses: String) = json(
        """{"sessions":[${statuses.mapIndexed { i, s ->
            """{"current":false,"id":"local-$i","last_active":1795189528.5,"message_count":4,"model":"m","preview":"x","session_key":"local-$i","source":"local","started_at":1795179809.0,"status":"$s","title":"T$i"}"""
        }.joinToString(",")}]}"""
    )

    @Test
    fun `live rows are read with their status word, and a row without an id is dropped`() {
        val rows = LiveChat.listFromResult(json("""{"sessions":[
            {"id":"local-a","status":"idle","source":"local","title":"Bot Chat","message_count":414,"last_active":1795189528.8,"started_at":1795179809.0},
            {"status":"working","title":"no id"},
            {"id":"local-b","status":"waiting","source":"telegram","title":" "}
        ]}"""))
        assertEquals(listOf("local-a", "local-b"), rows.map { it.sessionId })
        assertEquals(LiveState.IDLE, rows[0].state)
        assertEquals(414, rows[0].messageCount)
        assertEquals(1795189528.8, rows[0].lastActiveAt)
        assertEquals(LiveState.WAITING, rows[1].state)
        assertNull(rows[1].title)
        assertTrue(rows[1].toSessionRow().isReadOnly)
        assertEquals("local-a", rows[0].toSessionRow().sessionId)
    }

    @Test
    fun `every busy word is working, and an unknown word is never guessed`() {
        val states = LiveChat.listFromResult(live("starting", "working", "streaming", "resuming", "idle", "napping", "")).map { it.state }
        assertEquals(
            listOf(LiveState.WORKING, LiveState.WORKING, LiveState.WORKING, LiveState.WORKING, LiveState.IDLE, LiveState.UNKNOWN, LiveState.UNKNOWN),
            states,
        )
        assertTrue(LiveChat.listFromResult(json("""{"sessions":"nope"}""")).isEmpty())
    }

    @Test
    fun `waiting outranks working, and idle or unknown alone draw no dot`() {
        assertEquals(LiveState.WAITING, HomeRules.dot(listOf(LiveState.WORKING, LiveState.WAITING, LiveState.IDLE)))
        assertEquals(LiveState.WORKING, HomeRules.dot(listOf(LiveState.IDLE, LiveState.WORKING)))
        assertNull(HomeRules.dot(listOf(LiveState.IDLE, LiveState.IDLE)))
        assertNull(HomeRules.dot(listOf(LiveState.UNKNOWN)))
        assertNull(HomeRules.dot(emptyList()))
    }

    @Test
    fun `saved order keeps its place, new agents go last, gone ones are dropped`() {
        assertEquals(listOf("gamu", "animo", "default", "buni"), HomeRules.mergeOrder(listOf("gamu", "old", "animo", "gamu"), listOf("default", "animo", "buni", "gamu")))
        assertEquals(listOf("default", "animo"), HomeRules.mergeOrder(emptyList(), listOf("default", "animo")))
        assertEquals(emptyList(), HomeRules.mergeOrder(listOf("a"), emptyList()))
    }

    @Test
    fun `move reorders inside bounds and ignores anything else`() {
        val order = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), HomeRules.move(order, 0, 2))
        assertEquals(listOf("d", "a", "b", "c"), HomeRules.move(order, 3, 0))
        assertEquals(order, HomeRules.move(order, 1, 1))
        assertEquals(order, HomeRules.move(order, -1, 2))
        assertEquals(order, HomeRules.move(order, 0, 4))
    }

    private val options = """{"model":"claude-opus-5-5","provider":"anthropic","providers":[
        {"slug":"zai","name":"Z.AI","authenticated":true,"usage":{"accounts":[{"id":"fp:x","label":"KEY","windows":[],"state":"unknown","resets_at":null}]}},
        {"slug":"anthropic","name":"Anthropic","is_current":true,"authenticated":true,"usage":{"windows":[
            {"label":"Current session","used_percent":9.0,"resets_at":"2026-11-27T08:20:00.930973+00:00","scope":"account"},
            {"label":"Current week","used_percent":17.0,"resets_at":"2026-12-01T22:00:00.930993+00:00","scope":"account"}]}}
    ]}"""

    @Test
    fun `usage of the current provider is read as the gateway sent it`() {
        val usage = PlanUsage.fromModelOptions(json(options))!!
        assertEquals("anthropic", usage.slug)
        assertEquals("Anthropic", usage.name)
        assertEquals(listOf("Current session", "Current week"), usage.windows.map { it.label })
        assertEquals(9.0, usage.windows[0].usedPercent)
        assertEquals(0.09f, usage.windows[0].fraction)
        assertEquals(1795767600L, usage.windows[0].resetsAtEpochSeconds())
        assertEquals("account", usage.windows[1].scope)
    }

    @Test
    fun `no usage, empty windows or accounts only all mean no plan limit, not a made up bar`() {
        assertTrue(PlanUsage.fromModelOptions(json("""{"providers":[{"slug":"anthropic","name":"Anthropic","is_current":true}]}"""))!!.windows.isEmpty())
        assertTrue(PlanUsage.fromModelOptions(json("""{"providers":[{"slug":"anthropic","is_current":true,"usage":null}]}"""))!!.windows.isEmpty())
        assertTrue(PlanUsage.fromModelOptions(json("""{"providers":[{"slug":"zai","is_current":true,"usage":{"accounts":[{"id":"a","windows":[]}]}}]}"""))!!.windows.isEmpty())
        // A window without a number is dropped, not drawn as zero.
        assertTrue(PlanUsage.fromModelOptions(json("""{"providers":[{"slug":"x","is_current":true,"usage":{"windows":[{"label":"Week"}]}}]}"""))!!.windows.isEmpty())
        assertEquals("x", PlanUsage.fromModelOptions(json("""{"providers":[{"slug":"x","is_current":true}]}"""))!!.name)
    }

    @Test
    fun `current provider falls back to the named one, and none at all is null`() {
        assertEquals("b", PlanUsage.fromModelOptions(json("""{"provider":"b","providers":[{"slug":"a"},{"slug":"b"}]}"""))!!.slug)
        assertNull(PlanUsage.fromModelOptions(json("""{"provider":"","providers":[{"slug":"a"}]}""")))
        assertNull(PlanUsage.fromModelOptions(json("""{"model":"m"}""")))
    }

    @Test
    fun `bar is clamped and a bad or missing reset time is no time`() {
        assertEquals(1f, UsageWindow("w", 140.0, null, null).fraction)
        assertEquals(0f, UsageWindow("w", -3.0, null, null).fraction)
        assertNull(UsageWindow("w", 5.0, "soon", null).resetsAtEpochSeconds())
        assertNull(UsageWindow("w", 5.0, null, null).resetsAtEpochSeconds())
    }

    private fun usage(percent: Double, reset: String?, slug: String = "anthropic") =
        PlanUsage(slug, slug, listOf(UsageWindow("Current session", percent, reset, "account")))

    /** The three reset times are the ones gamu, default and animo returned within a minute on 2026-11-27. */
    @Test
    fun `reads of one login are one group even when the reset time wobbles across a minute`() {
        val reads = listOf(
            usage(18.0, "2026-11-27T08:19:59.724558+00:00"),
            usage(18.0, "2026-11-27T08:19:59.565615+00:00"),
            usage(19.0, "2026-11-27T08:20:00.433467+00:00"),
        )
        assertEquals(1, HomeRules.groupByLogin(reads) { it }.size)
        assertTrue(reads[0].sameLogin(reads[2]))
    }

    @Test
    fun `another reset time or another provider is another login`() {
        val groups = HomeRules.groupByLogin(
            listOf(usage(9.0, "2026-11-27T08:20:00+00:00"), usage(9.0, "2026-11-27T09:45:00+00:00"), usage(9.0, "2026-11-27T08:20:00+00:00", "zai"), usage(40.0, "2026-11-27T08:20:30+00:00")),
        ) { it }
        assertEquals(listOf(2, 1, 1), groups.map { it.size })
        assertNotEquals(true, usage(1.0, null).sameLogin(usage(1.0, "2026-11-27T08:20:00+00:00")))
        assertTrue(usage(1.0, null).sameLogin(usage(2.0, null)))
    }

    @Test
    fun `the usage call asks for a refresh and nothing else`() {
        assertEquals("""{"refresh":true}""", Requests.modelOptionsRefresh().toString())
        assertTrue(Requests.activeList().isEmpty())
    }
}
