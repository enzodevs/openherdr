package dev.cambraia.openherdr.data

import dev.cambraia.openherdr.protocol.*
import dev.cambraia.openherdr.ssh.CoreSocketPaths
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CoreBackendTest {
    private fun lines(file: String) = javaClass.getResource("/herdr-core/$file.ndjson")!!.readText().trim().lines()
    private fun responses(file: String) = lines(file).map { Json.parseToJsonElement(it).jsonObject }.filter { "result" in it }
    private val terminals get() = responses("terminals").first { "terminals" in it.getValue("result").jsonObject }
        .getValue("result").jsonObject.objects("terminals")
    private val doc get() = responses("layout").last().getValue("result").jsonObject.getValue("value").jsonObject

    @Test fun codecRequiresMatchingIdsAndDecodesErrorKinds() {
        val capture = lines("discovery")
        assertEquals(Json.parseToJsonElement(capture[0]), Json.parseToJsonElement(CoreProtocol.request(1, "terminal.list", buildJsonObject {})))
        assertEquals("0.1.22", CoreProtocol.result(capture[3], 2).string("version"))
        assertThrows(java.io.IOException::class.java) { CoreProtocol.result(capture[3], 1) }
        assertEquals("unsupported_generation", assertThrows(HerdrException::class.java) { CoreProtocol.result(capture[5], 3) }.code)
    }

    @Test fun joinsByAddressAndLeavesStaleNodesEmpty() {
        val projection = CoreTopology()
        val snap = projection.join(terminals, mapOf(null to doc))
        val tree = Topology.build(snap)
        assertEquals(listOf("t1"), tree.first().panes.map { it.id })
        assertEquals("Unplaced terminals", tree.last().title)
        assertEquals("t2", tree.last().panes.single().id)
        assertEquals("sp1", snap.shellTargets.values.single().space)
        assertEquals(AgentStatus.Idle, snap.agents.single().status) // first report without shared seen is locally seen
        val stale = projection.join(terminals.drop(1), mapOf(null to doc))
        assertTrue(Topology.build(stale).first().panes.isEmpty())
        assertEquals(1, stale.panes.size)
    }

    @Test fun nestedAndFloatingTerminalsKeepDesktopOrderAcrossMachines() {
        val root = Json.parseToJsonElement("""
            {"type":"column","children":[{"type":"stack","children":[{"type":"block","content":{"terminal":"t2"}}]}],
             "floating":[{"id":"float","content":{"terminal":"t1"}}]}
        """).jsonObject
        val space = doc.objects("spaces").single()
        val tab = space.objects("tabs").single()
        val nested = buildJsonObject {
            putJsonArray("spaces") {
                add(JsonObject(space + ("tabs" to JsonArray(listOf(JsonObject(tab + ("root" to root)))))))
            }
        }
        val remoteRecords = terminals.map { JsonObject(it + ("address" to JsonPrimitive("node/" + it.string("address")))) }
        val snapshot = CoreTopology().join(terminals + remoteRecords, mapOf(null to nested, "node" to nested))
        val tree = Topology.build(snapshot)
        assertEquals(listOf("t2","t1"), tree.first().panes.map { it.id })
        assertEquals(listOf("node/t2","node/t1"), tree.last().panes.map { it.id })
        assertEquals("node", snapshot.shellTargets.getValue(tree.last().tabs.single().tab.id).machine)
    }

    @Test fun recoveryAliasLeavesShellCaptionAvailableToTheDesktop() {
        val request = "a93663fd-d6dc-42dd-8bd6-3c2a4486efad"
        val base = terminals.first() + ("labels" to buildJsonObject { put("openherdr.create", request) })
        fun pane(name: String) = CoreTopology().join(listOf(JsonObject(base + ("name" to JsonPrimitive(name)))),
            emptyMap()).panes.single()
        assertNull(pane(request.replace("-", "")).label)
        assertEquals("reviewer", pane("reviewer").label)
    }

    @Test fun malformedMachineLayoutKeepsItsTerminalsUnplaced() {
        val remote = terminals.map { JsonObject(it + ("address" to JsonPrimitive("node/" + it.string("address")))) }
        val broken = buildJsonObject { put("spaces", JsonArray(doc.objects("spaces") + buildJsonObject { put("id", "bad"); put("tabs", JsonArray(listOf(JsonNull))) })) }
        val snapshot = CoreTopology().join(terminals + remote, mapOf(null to doc, "node" to broken))
        assertEquals(listOf("t1"), snapshot.panes.filter { it.workspaceId != "unplaced" }.map { it.id })
        assertEquals(setOf("t2", "node/t1", "node/t2"), snapshot.panes.filter { it.workspaceId == "unplaced" }.map { it.id }.toSet())
        assertEquals(1, snapshot.shellTargets.size)
        assertTrue(snapshot.warnings.single().contains("node"))
    }

    @Test fun duplicateLayoutIdsFallBackWithUniqueBoardKeys() {
        val space = doc.objects("spaces").single()
        val tab = space.objects("tabs").single()
        val duplicateTabs = JsonObject(space + ("tabs" to JsonArray(listOf(tab, tab))))
        val remote = terminals.map { JsonObject(it + ("address" to JsonPrimitive("node/" + it.string("address")))) }
        for (spaces in listOf(listOf(space, space), listOf(duplicateTabs))) {
            val malformed = buildJsonObject { put("spaces", JsonArray(spaces)) }
            val id = BackendId("p", BackendKind.Core, "core")
            val snap = CoreTopology().join(terminals + remote, mapOf(null to doc, "node" to malformed)).qualified(id)
            assertTrue(snap.warnings.single().contains("Layout on node: Duplicate"))
            val tree = Topology.build(snap)
            val unplaced = tree.single { it.workspace.id == id.key("space", "unplaced") }
            assertTrue(remote.all { record -> unplaced.panes.any { it.id == id.key("pane", record.string("address")!!) } })
            assertEquals(1, snap.shellTargets.size)
            val keys = tree.flatMap { ws -> listOf("ws-${ws.workspace.id}") + ws.tabs.flatMap { t ->
                listOf("tab-${t.tab.id}") + t.panes.map { it.id }
            } }
            assertEquals(keys.distinct(), keys)
        }
    }

    @Test fun sharedTurnAndLocalFallbackProduceDesktopAlerts() {
        val fixture = terminals.last()
        val projection = CoreTopology()
        fun agents(word: String, turn: Int, seen: String?) = projection.join(listOf(buildJsonObject {
            fixture.forEach { (k,v) -> put(k,v) }
            putJsonObject("status") { put("app","fixture"); put("state",word) }
            put("turn",turn)
            putJsonObject("labels") { seen?.let { put("herdr.seen",it) } }
        }), emptyMap()).agents
        val working = agents("working",0,null)
        assertEquals(AgentStatus.Working, working.single().status)
        val done = agents("idle",1,null)
        assertEquals(AgentAlert.Kind.Finished, AgentAlerts.transitions(working,done).single().kind)
        assertEquals(AgentStatus.Done, agents("done",1,"0").single().status)
        val idle = agents("done",1,"1")
        assertEquals(AgentStatus.Idle,idle.single().status)
        for (word in listOf("blocked","error"))
            assertEquals(AgentAlert.Kind.NeedsInput, AgentAlerts.transitions(idle,agents(word,1,"1")).single().kind)
    }

    @Test fun sessionRequiresLabelsAndMachineLocalLayoutIdsDoNotCollide() {
        val fixture = terminals.last()
        fun project(kind: String, value: String) = CoreTopology().join(listOf(buildJsonObject {
            fixture.forEach { (k,v) -> put(k,v) }
            putJsonObject("labels") { put("openherdr.session.kind",kind); put("openherdr.session.value",value) }
        }), mapOf(null to doc,"vps" to doc))
        assertNull(CoreTopology().join(terminals,emptyMap()).agents.single().session)
        assertNull(project("unknown","anything").agents.single().session)
        assertEquals(AgentSessionRef("pi","path","/tmp/log.jsonl"), project("pi","/tmp/log.jsonl").agents.single().session)
        assertEquals("id",project("codex","thread-id").agents.single().session!!.kind)
        assertEquals(2,project("claude","session-id").shellTargets.keys.distinct().size)
        val scope = BackendId("profile/1",BackendKind.Core,"one/two")
        val key = scope.key("pane","foo/t1")
        assertEquals(scope to "foo/t1",BackendId.parse(key,"pane"))
        assertThrows(IllegalArgumentException::class.java) { BackendId.parse(key,"tab") }
    }

    @Test fun subscriptionInvalidatesOnEventsAndLossOnly() {
        lines("events").drop(2).forEach { assertTrue(CoreProtocol.invalidates(it)) }
        assertFalse(CoreProtocol.invalidates(lines("reconnect")[2]))
        assertTrue(CoreProtocol.invalidates("""{"jsonrpc":"2.0","method":"missed","params":{"seq":5,"terminals":[]}}"""))
        assertFalse(CoreProtocol.invalidates("""{"jsonrpc":"2.0","method":"event","params":{"type":"doc","data":{"name":"other"}}}"""))
    }

    @Test fun defaultCandidatesPreferRuntimeThenState() {
        val runtime="/run/user/1001/herdr-core/default.sock"
        assertEquals(listOf(runtime,"/home/demo/.local/state/herdr-core/default/default.sock"),CoreSocketPaths.candidates("/home/demo",1001,null))
    }

    @Test fun missingConfiguredSocketCannotSelectLiveDefault() {
        val defaults = CoreSocketPaths.candidates("/home/demo", 1001, null)
        val attempted = mutableListOf<String>()
        val selected = CoreSocketPaths.candidates("/home/demo", 1001, "/absent.sock").firstOrNull {
            attempted += it
            it in defaults
        }
        assertNull(selected)
        assertEquals(listOf("/absent.sock"), attempted)
    }
}
