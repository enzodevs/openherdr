package dev.cambraia.openherdr.data

import dev.cambraia.openherdr.protocol.*
import dev.cambraia.openherdr.ssh.QueueInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class CoreCreationsTest {
    @get:Rule val files = TemporaryFolder()
    private val exchanges = javaClass.getResource("/herdr-core/create-adoption.ndjson")!!.readText()
        .trim().lines().chunked(2).map { (request, reply) ->
            Json.parseToJsonElement(request).jsonObject to Json.parseToJsonElement(reply).jsonObject
        }
    private fun body(index: Int) = exchanges[index].second.getValue("result").jsonObject
    private val desktop = body(5).getValue("value").jsonObject
    private val space = desktop.objects("spaces").single()
    private val first = space.objects("tabs").first()
    private val target = ShellTarget(null, space.string("id")!!, first.string("id")!!)

    @Test fun freshCreateNeverRunsOlderCommandAndRestartRetainsBothRequests() = runBlocking {
        val journal = File(files.root, "creates.json")
        val core = CaptureCore()
        val backend = core.backend()
        val original = CoreCreations(journal)
        core.drop = "terminal.run"
        val a = assertThrows(CreationUncertain::class.java) {
            runBlocking { original.workspace(backend, "/a", "agent a") }
        }.requestId
        val restarted = CoreCreations(journal)
        val saved = restarted.pendingCreates("fixture").single()
        assertEquals(a, saved.requestId)
        assertEquals(backend.id, saved.backend)
        assertEquals(CreateObject.Workspace, saved.kind)
        assertEquals("/a", saved.folder)
        assertEquals("agent a", saved.command)
        assertTrue(restarted.pendingCreates("different profile").isEmpty())
        val retry = assertThrows(CreationUncertain::class.java) {
            runBlocking { restarted.workspace(backend, "/a", "agent a") }
        }
        assertEquals(a, retry.requestId)
        assertEquals("t2", restarted.workspace(backend, "/b", null))
        core.drop = "terminal.run"
        val b = assertThrows(CreationUncertain::class.java) {
            runBlocking { restarted.workspace(backend, "/c", "agent c") }
        }.requestId
        assertEquals(3, core.calls.count { it == "terminal.run" })
        assertTrue(core.sent.isEmpty())

        val recovery = CoreCreations(journal)
        assertEquals(setOf(a, b), recovery.pendingCreates("fixture").map { it.requestId }.toSet())
        recovery.abandon(b)
        assertThrows(IOException::class.java) { runBlocking { recovery.resolve(backend, b) } }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { recovery.resolve(core.backend("replacement"), a) }
        }
        assertFalse("terminal.get" in core.calls)
        assertEquals("t1", CoreCreations(journal).resolve(backend, a))
        assertTrue(core.sent.isEmpty())
        val recovered = CoreCreations(journal).pendingCreates("fixture").single()
        assertEquals("t1", recovered.inspectedAddress)
        assertEquals("agent a", recovered.command)
        assertEquals("t4", CoreCreations(journal).workspace(backend, "/a", "agent a"))
    }

    @Test fun connectedMachineOmittedFromListNeedsDirectDestinationResult() = runBlocking {
        val core = CaptureCore()
        val backend = core.backend()
        val creates = CoreCreations()
        val remote = SpaceTarget("worker", target.space)
        core.runUnavailable = true
        val request = assertThrows(CreationUncertain::class.java) {
            runBlocking { creates.tab(backend, remote, "worker agent") }
        }.requestId
        val aggregate = backend.client.list(all = true)
        assertEquals("connected", aggregate.objects("machines").single().string("state"))
        assertTrue(aggregate.objects("terminals").isEmpty())
        core.lookupError = "unavailable"
        assertThrows(CreationUncertain::class.java) { runBlocking { creates.resolve(backend, request) } }
        assertEquals(listOf(request), creates.pendingCreates("fixture").map { it.requestId })
        val named = "worker/" + request.replace("-", "")
        val record = core.terminals.getValue(named)
        core.lookupError = null
        core.terminals[named] = JsonObject(record - "labels")
        assertThrows(CreationUncertain::class.java) { runBlocking { creates.resolve(backend, request) } }
        core.terminals[named] = record
        assertEquals("worker/t1", creates.resolve(backend, request))
        assertTrue(core.sent.isEmpty())
        assertEquals(1, core.calls.count { it == "terminal.run" })
    }

    @Test fun negativeLookupBeforeRegistrationKeepsRequestAndRetriesWithOriginalAlias() = runBlocking {
        for (ordering in listOf("original before check", "original during retry", "retry first")) {
            val journal = File(files.root, "pending-$ordering")
            val core = CaptureCore().apply { drop = "terminal.run"; delayRegistration = true }
            val backend = core.backend()
            val creates = CoreCreations(journal)
            val id = assertThrows(CreationUncertain::class.java) {
                runBlocking { creates.workspace(backend, "/tmp", "agent") }
            }.requestId
            assertTrue(core.terminals.isEmpty())
            assertThrows(CreationUncertain::class.java) { runBlocking { creates.resolve(backend, id) } }
            val restarted = CoreCreations(journal)
            assertTrue(restarted.pendingCreates("fixture").single().retryAvailable)
            assertThrows(CreationUncertain::class.java) { runBlocking { restarted.workspace(backend, "/tmp", "agent") } }
            val alias = id.replace("-", "")
            when (ordering) {
                "original before check" -> core.completeOriginal()
                "original during retry" -> core.completeBeforeRetryRegisters = true
            }
            assertEquals("t1", restarted.retry(backend, id))
            if (ordering == "retry first") core.completeOriginal()
            assertEquals(setOf(alias), core.terminals.keys)
            assertEquals(1, core.spawnCount)
            assertTrue(core.sent.isEmpty())
            assertFalse(restarted.pendingCreates("fixture").single().retryAvailable)
        }
    }

    @Test fun inspectingChangedForegroundKeepsManualCommandAndDeliversNoInput() = runBlocking {
        val core = CaptureCore().apply { drop = "terminal.run" }
        val backend = core.backend()
        val creates = CoreCreations()
        val request = assertThrows(CreationUncertain::class.java) {
            runBlocking { creates.workspace(backend, "/tmp", "agent") }
        }.requestId
        val alias = request.replace("-", "")
        val launched = core.terminals.getValue(alias)
        core.terminals[alias] = JsonObject(launched + ("pid" to JsonNull))
        assertThrows(CreationUncertain::class.java) { runBlocking { creates.resolve(backend, request) } }
        assertNull(creates.pendingCreates("fixture").single().inspectedAddress)
        core.terminals[alias] = launched
        core.terminals.replaceAll { _, record -> JsonObject(record + ("foreground" to buildJsonObject {
            put("pid", 42); put("name", "ssh"); putJsonArray("argv") { add("ssh"); add("other-host") }
        })) }
        assertEquals("t1", creates.resolve(backend, request))
        val saved = creates.pendingCreates("fixture").single()
        assertEquals("t1", saved.inspectedAddress)
        assertEquals("agent", saved.command)
        assertFalse(saved.commandAttempted)
        assertTrue(core.sent.isEmpty())
        core.terminals.replaceAll { _, record -> JsonObject(record + ("state" to JsonPrimitive("finished"))) }
        assertThrows(IOException::class.java) { runBlocking { creates.resolve(backend, request) } }
        assertTrue(creates.pendingCreates("fixture").isEmpty())
    }

    @Test fun interruptedCommandIsNeverReplayedOnCheck() = runBlocking {
        val journal = File(files.root, "creates.json")
        val core = CaptureCore().apply { drop = "terminal.send" }
        val backend = core.backend()
        val failed = assertThrows(CreationUncertain::class.java) {
            runBlocking { CoreCreations(journal).workspace(backend, "/tmp", "agent") }
        }
        assertTrue(CoreCreations(journal).pendingCreates("fixture").single().commandAttempted)
        assertEquals("t1", CoreCreations(journal).resolve(backend, failed.requestId))
        assertEquals(listOf("terminal.run", "terminal.send", "terminal.get"), core.calls)
        assertEquals(listOf("t1" to "agent"), core.sent)
    }

    @Test fun legacyRemoteRequestSurvivesOmissionAndCanResolveAfterDesktopMove() = runBlocking {
        val journal = File(files.root, "creates.json")
        val core = CaptureCore()
        val backend = core.backend()
        val remote = target.copy(machine = "worker")
        val oldKey = backend.id.key("create", "Tab/worker/${target.space}/")
        val old = buildJsonObject {
            put("target", Json.encodeToJsonElement(remote))
            put("request", "legacy")
            put("label", "Old tab")
            put("pane", "oldPane")
            put("folder", "/original")
            put("command", "already sent")
            put("commandAttempted", true)
        }
        journal.writeText(JsonObject(mapOf(oldKey to old)).toString())
        val creates = CoreCreations(journal)
        val saved = creates.pendingCreates("fixture").single()
        assertEquals(remote, saved.target)
        assertEquals(CreateObject.Tab, saved.kind)
        assertThrows(CreationUncertain::class.java) { runBlocking { creates.resolve(backend, "legacy") } }
        assertEquals(saved, CoreCreations(journal).pendingCreates("fixture").single())
        core.listed = listOf(JsonObject(body(2) + mapOf(
            "address" to JsonPrimitive("worker/t1"),
            "labels" to buildJsonObject { put("openherdr.create", "legacy"); put("herdr.tab", "moved") })))
        core.terminals["worker/t1"] = core.listed.single()
        assertEquals("worker/t1", creates.resolve(backend, "legacy"))
        assertEquals(listOf("terminal.list", "terminal.list", "terminal.get"), core.calls)
        assertTrue(CoreCreations(journal).pendingCreates("fixture").isEmpty())
    }

    private inner class CaptureCore {
        var drop: String? = null
        var runUnavailable = false
        var lookupError: String? = null
        var delayRegistration = false
        var completeBeforeRetryRegisters = false
        var spawnCount = 0
        private var delayed: Pair<String, JsonObject>? = null

        fun completeOriginal() {
            val (alias, record) = requireNotNull(delayed)
            if (terminals.putIfAbsent(alias, record) == null) spawnCount++
            delayed = null
        }

        var listed = emptyList<JsonObject>()
        val terminals = mutableMapOf<String, JsonObject>()
        val sent = mutableListOf<Pair<String, String>>()
        val calls = mutableListOf<String>()

        private fun errorReply(kind: String) = buildJsonObject {
            putJsonObject("error") { put("message", kind); putJsonObject("data") { put("kind", kind) } }
        }

        private fun reply(instance: String, method: String, params: JsonObject): JsonObject {
            if (method != "hello") calls += method
            val result = when (method) {
                "hello" -> buildJsonObject { put("generation", 1); putJsonObject("core") { put("id", instance) } }
                "doc.get" -> body(5)
                "terminal.run" -> {
                    val labels = params.getValue("labels").jsonObject
                    assertEquals(JsonPrimitive(true), params["keep"])
                    assertEquals("0", labels.string("herdr.seen"))
                    assertTrue(labels.string("herdr.space")!!.matches(Regex("sp[0-9a-f]{32}")))
                    assertTrue(labels.string("herdr.tab")!!.matches(Regex("tb[0-9a-f]{32}")))
                    val name = params.getValue("name").jsonPrimitive.content
                    assertEquals(labels.string("openherdr.create")!!.replace("-", ""), name)
                    val prefix = params.string("on")?.let { "$it/" }.orEmpty()
                    val address = prefix + "t" + (terminals.size + 1)
                    val record = JsonObject(body(2) + mapOf("labels" to labels, "address" to JsonPrimitive(address)))
                    if (delayRegistration) {
                        delayRegistration = false
                        delayed = prefix + name to record
                        return errorReply("unavailable")
                    }
                    if (completeBeforeRetryRegisters) completeOriginal()
                    if (terminals.putIfAbsent(prefix + name, record) != null) return errorReply("name_taken")
                    spawnCount++
                    if (runUnavailable) return errorReply("unavailable")
                    record
                }
                "terminal.list" -> buildJsonObject {
                    put("terminals", JsonArray(listed))
                    putJsonArray("machines") { add(buildJsonObject { put("name", "worker"); put("state", "connected") }) }
                }
                "terminal.get" -> {
                    lookupError?.let { return errorReply(it) }
                    terminals[params.string("terminal")!!] ?: return errorReply("not_found")
                }
                "terminal.send" -> {
                    sent += params.string("terminal")!! to params.string("text")!!
                    buildJsonObject { put("started", false) }
                }
                else -> error(method)
            }
            return buildJsonObject { put("result", result) }
        }

        suspend fun backend(instance: String = "isolated"): CoreBackend {
            val client = CoreClient(StreamOpener {
                val inputQueue = QueueInputStream()
                object : SocketStream {
                    override val input = inputQueue
                    override val output = object : ByteArrayOutputStream() {
                        override fun flush() {
                            val request = Json.parseToJsonElement(toString("UTF-8")).jsonObject
                            reset()
                            val method = request.string("method")!!
                            val envelope = reply(instance, method, request.getValue("params").jsonObject)
                            if (drop == method) {
                                drop = null
                                inputQueue.close()
                            } else {
                                val message = JsonObject(envelope + ("id" to request.getValue("id")) + ("jsonrpc" to JsonPrimitive("2.0")))
                                inputQueue.sink.write(("$message\n").toByteArray())
                            }
                        }
                    }
                    override fun close() = inputQueue.close()
                }
            })
            return CoreBackend(BackendId("fixture", BackendKind.Core, client.hello()), client)
        }
    }
}
