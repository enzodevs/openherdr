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

    @Test fun adoptsOnceAndPreservesConcurrentNamesUnknownFieldsAndHiddenFloatingBlocks() {
        val extra = Json.parseToJsonElement("""{"id":"mod","hidden":true,"type":"block","content":{"mod":"files","props":{"x":42}},
            "floating":[{"id":"preview","content":{"agent":"focused"},"hidden":true}],"extension":[null,{}]}""")
        val root = first.getValue("root").jsonObject
        val richRoot = JsonObject(root + ("children" to JsonArray(root.objects("children") + extra)))
        val tabs = space.objects("tabs").toMutableList()
        tabs[0] = JsonObject(first + ("root" to richRoot))
        val decorated = JsonObject(space + ("tabs" to JsonArray(tabs)) + ("future" to extra))
        val doc = JsonObject(desktop + ("spaces" to JsonArray(listOf(decorated))) + ("top" to extra))
        val edited = CoreLayout.decode(doc).place(target, true, "Phone", "/tmp", "unused", "t1")
        assertEquals(JsonObject(doc + ("spaces" to JsonArray(listOf(JsonObject(decorated + ("name" to JsonPrimitive("Phone"))))))), edited)
        assertEquals(edited, CoreLayout.decode(edited).place(target, true, "Old request", "/tmp", "unused", "t1"))
    }

    @Test fun remoteTabUsesMachineLocalTerminalAndEmptySpaceKeepsItsIdentity() {
        val parent = JsonObject(space - "tabs")
        val doc = buildJsonObject { put("spaces", JsonArray(listOf(parent))) }
        val remote = target.copy(machine = "worker")
        val edited = CoreLayout.decode(doc).place(remote, false, "Build", "", "p1", "worker/t4")
        val tab = edited.objects("spaces").single().objects("tabs").single()
        assertEquals("Build", tab.string("name"))
        assertEquals("t4", tab["root"]!!.jsonObject.objects("children").single()["content"]!!.jsonObject.string("terminal"))
        assertTrue(CoreLayout.decode(edited).contains(remote))
    }

    @Test fun malformedUnrelatedSubtreePreventsRunAndWrite() = runBlocking {
        val broken = listOf("""{"type":"future"}""", """{"type":"row","children":[null]}""",
            """{"type":"block","content":{"mod":42}}""", """{"type":"row","children":[],"hidden":"false"}""",
            """{"type":"stack","children":[],"floating":[{"id":"bad","content":null}]}""",
            """{"type":"block","content":{"terminal":"x"},"size":{"weight":"huge"}}""",
            """{"type":"row","children":[],"options":{"mode":{"kind":"switch","label":"Mode","default":true,"set":{"on":{}}}}}""")
        for (root in broken) {
            val core = CaptureCore()
            core.document = Json.parseToJsonElement("""{"spaces":[{"id":"other","tabs":[{"id":"bad","root":$root}]}]}""").jsonObject
            val backend = core.backend()
            val ex = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { CoreCreations().workspace(backend, "Phone", "/tmp", null) }
            }
            assertTrue(ex.message!!.contains("Cannot decode"))
            assertEquals(listOf("doc.get"), core.calls)
        }
    }

    @Test fun conflictedSetRefetchesAndMergesTheDesktopAdoptionAndEdit() = runBlocking {
        val core = CaptureCore().apply { race = true }
        val address = CoreCreations().workspace(core.backend(), "Phone", "/tmp/core-fixture/home", "example agent")
        assertEquals("t1", address)
        assertEquals(listOf("doc.get", "terminal.run", "doc.get", "doc.set", "doc.get", "doc.set", "terminal.send"), core.calls)
        val spaces = core.document!!.objects("spaces")
        assertEquals("Phone", spaces.single().string("name"))
        assertEquals("Desktop edit", spaces.single().objects("tabs").last().string("name"))
        assertEquals(core.adopted!!.objects("spaces").single().getValue("tabs"), spaces.single().getValue("tabs"))
    }

    @Test fun committedWriteWithoutReplySurvivesManagerRestartAndDoesNotCreateOrSubmitTwice() = runBlocking {
        val journal = File(files.root, "creates.json")
        val core = CaptureCore().apply { drop = "doc.set" }
        val first = core.backend()
        assertThrows(CreationUncertain::class.java) {
            runBlocking { CoreCreations(journal).workspace(first, "Phone", "/tmp", "agent") }
        }
        assertEquals("t1", CoreCreations(journal).workspace(core.backend(), "Phone", "/tmp", "agent"))
        assertEquals(1, core.calls.count { it == "terminal.run" })
        assertEquals(1, core.calls.count { it == "doc.set" })
        assertEquals(1, core.calls.count { it == "terminal.send" })
        assertTrue("terminal.list" in core.calls)
    }

    @Test fun coreReportedForwardingTimeoutStillReconcilesTheSpawn() = runBlocking {
        val core = CaptureCore().apply { runUnavailable = true }
        val creates = CoreCreations()
        val backend = core.backend()
        assertThrows(CreationUncertain::class.java) {
            runBlocking { creates.workspace(backend, "Phone", "/tmp", null) }
        }
        assertEquals("t1", creates.workspace(backend, "Phone", "/tmp", null))
        assertEquals(1, core.calls.count { it == "terminal.run" })
        assertTrue("terminal.list" in core.calls)
    }

    @Test fun interruptedCommandIsNeverReplayedOnCheck() = runBlocking {
        val journal = File(files.root, "creates.json")
        val core = CaptureCore().apply { drop = "terminal.send" }
        val backend = core.backend()
        assertThrows(IOException::class.java) {
            runBlocking { CoreCreations(journal).workspace(backend, "Phone", "/tmp", "agent") }
        }
        assertEquals("t1", CoreCreations(journal).workspace(backend, "Phone", "/tmp", "agent"))
        assertEquals(1, core.calls.count { it == "terminal.run" })
        assertEquals(1, core.calls.count { it == "terminal.send" })
    }

    /** Replay the captured competing desktop write, substituting the fresh IDs chosen by the phone. */
    private inner class CaptureCore {
        var document: JsonObject? = null
        var adopted: JsonObject? = null
        var drop: String? = null
        var race = false
        var runUnavailable = false
        var version = 0L
        lateinit var labels: JsonObject
        val calls = mutableListOf<String>()

        private fun reply(method: String, params: JsonObject): JsonObject {
            if (method != "hello") calls += method
            val result = when (method) {
                "hello" -> buildJsonObject { put("generation", 1); putJsonObject("core") { put("id", "isolated") } }
                "doc.get" -> buildJsonObject { put("version", version); put("value", document ?: JsonNull) }
                "terminal.run" -> {
                    labels = params.getValue("labels").jsonObject
                    assertEquals(JsonPrimitive(true), params["keep"])
                    assertEquals("0", labels.string("herdr.seen"))
                    assertTrue(labels.string("herdr.space")!!.matches(Regex("sp[0-9a-f]{32}")))
                    assertTrue(labels.string("herdr.tab")!!.matches(Regex("tb[0-9a-f]{32}")))
                    if (runUnavailable) return buildJsonObject {
                        putJsonObject("error") {
                            put("message", "lost the line during the call")
                            putJsonObject("data") { put("kind", "unavailable") }
                        }
                    }
                    body(2)
                }
                "terminal.list" -> buildJsonObject {
                    put("terminals", JsonArray(listOf(JsonObject(body(2) + ("labels" to labels)))))
                }
                "doc.set" -> {
                    assertEquals(JsonPrimitive(version), params["version"])
                    if (race) {
                        race = false
                        val updated = desktop.toString().replace(target.space, labels.string("herdr.space")!!)
                            .replace(target.tab, labels.string("herdr.tab")!!)
                        adopted = Json.parseToJsonElement(updated).jsonObject
                        document = adopted
                        version = body(5).getValue("version").jsonPrimitive.long
                        return exchanges[4].second
                    }
                    document = params.getValue("value").jsonObject
                    buildJsonObject { put("version", ++version) }
                }
                "terminal.send" -> buildJsonObject { put("started", false) }
                else -> error(method)
            }
            return buildJsonObject { put("result", result) }
        }

        suspend fun backend(): CoreBackend {
            val client = CoreClient(StreamOpener {
                val inputQueue = QueueInputStream()
                object : SocketStream {
                    override val input = inputQueue
                    override val output = object : ByteArrayOutputStream() {
                        override fun flush() {
                            val request = Json.parseToJsonElement(toString("UTF-8")).jsonObject
                            reset()
                            val method = request.string("method")!!
                            val envelope = reply(method, request.getValue("params").jsonObject)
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
