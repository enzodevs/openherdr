package dev.cambraia.openherdr.protocol

import dev.cambraia.openherdr.data.BackendId
import dev.cambraia.openherdr.data.BackendKind
import dev.cambraia.openherdr.data.CoreBackend
import dev.cambraia.openherdr.data.CoreShellCreations
import dev.cambraia.openherdr.data.ShellTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class CoreClientTest {
    private fun opener(replies: List<String>, writes: MutableList<ByteArrayOutputStream>): StreamOpener {
        val connections = replies.iterator()
        return StreamOpener {
            object : SocketStream {
                override val input = ByteArrayInputStream(connections.next().toByteArray())
                override val output = ByteArrayOutputStream().also { writes.add(it) }
                override fun close() = Unit
            }
        }
    }

    private fun hello(id: Int, instance: String) =
        """{"jsonrpc":"2.0","id":$id,"result":{"generation":1,"core":{"id":"$instance","name":"fixture"}}}""" + "\n"
    private fun result(id: Int, body: String) = """{"jsonrpc":"2.0","id":$id,"result":$body}""" + "\n"
    private fun messages(stream: ByteArrayOutputStream) = stream.toString("UTF-8").trim().lines()
        .map { Json.parseToJsonElement(it).jsonObject }

    private fun captured(file: String, id: Int, index: Int): String {
        val reply = javaClass.getResource("/herdr-core/$file.ndjson")!!.readText().lines()
            .filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
            .filter { "result" in it }[index]
        return JsonObject(reply + ("id" to JsonPrimitive(id))).toString() + "\n"
    }

    @Test fun coreCreateCapabilitiesComeFromHello() = runBlocking {
        val full = CoreClient(opener(listOf(captured("discovery", 1, 1)), mutableListOf()))
        full.hello()
        assertTrue(full.canStartShell && full.canWriteLayout)
        val limited = CoreClient(opener(listOf(hello(1, "older")), mutableListOf()))
        limited.hello()
        assertFalse(limited.canStartShell || limited.canWriteLayout)
    }

    @Test fun dependentCloseRequiresConfirmationOfChangedDescendants() = runBlocking {
        val writes = mutableListOf<ByteArrayOutputStream>()
        fun identity(id: Int) = captured("discovery", id, 1)
        val client = CoreClient(opener(listOf(identity(1),
            identity(2) + captured("dependents", 3, 0),
            identity(4) + captured("dependents", 5, 1),
            identity(6) + captured("dependents", 7, 1),
            identity(8) + captured("lifecycle", 9, 0),
        ), writes))
        val backend = dev.cambraia.openherdr.data.CoreBackend(
            dev.cambraia.openherdr.data.BackendId("fixture", dev.cambraia.openherdr.data.BackendKind.Core, client.hello()), client)
        val first = backend.closePlan("t1")
        assertEquals(setOf("t1", "t2"), first.keys)
        val changed = assertThrows(dev.cambraia.openherdr.data.ClosePlanChanged::class.java) {
            runBlocking { backend.closePane("t1", first.keys) }
        }
        assertEquals(setOf("t1", "t2", "t4"), changed.affected.keys)
        assertFalse(writes.any { "terminal.kill" in it.toString() })
        backend.closePane("t1", changed.affected.keys)
        assertEquals("terminal.kill", messages(writes.last()).last().string("method"))
    }

    @Test(timeout = 5000) fun stalledAcquisitionReturnsBeforeLateStreamAndClosesIt() {
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val client = CoreClient(StreamOpener {
            if (calls.incrementAndGet() == 1) {
                opener(listOf(captured("discovery", 1, 1)), mutableListOf()).open()
            } else {
                // Model a provider that swallows interruption before it returns the channel.
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                object : SocketStream {
                    override val input = ByteArrayInputStream(byteArrayOf())
                    override val output = ByteArrayOutputStream()
                    override fun close() { assertEquals(0, output.size()); closed.countDown() }
                }
            }
        }, rpcTimeoutMillis = 100)
        runBlocking { client.hello() }
        try {
            val failure = assertThrows(IOException::class.java) { runBlocking { client.submit("t1", "draft") } }
            assertFalse(failure is SubmissionUncertain)
            assertTrue(failure.message.orEmpty().contains("Timed out"))
        } finally {
            release.countDown()
        }
        assertTrue(closed.await(1, java.util.concurrent.TimeUnit.SECONDS))
    }

    @Test(timeout = 5000) fun diagnosticStatDeadlineClosesItsOwnChannel() {
        val disconnected = java.util.concurrent.CountDownLatch(1)
        val failure = assertThrows(IOException::class.java) {
            dev.cambraia.openherdr.ssh.boundedSocketStat(100, disconnected::countDown) { disconnected.await() }
        }
        assertTrue(failure.message.orEmpty().contains("metadata"))
    }

    @Test(timeout = 5000) fun stalledRpcClosesChannelAndWrittenSubmissionIsUncertain() {
        val writes = mutableListOf<ByteArrayOutputStream>()
        val closed = java.util.concurrent.atomic.AtomicInteger()
        val client = CoreClient(StreamOpener {
            val input = dev.cambraia.openherdr.ssh.QueueInputStream()
            val replyId = listOf(1, 2, 4)[writes.size]
            input.sink.write(captured("discovery", replyId, 1).toByteArray())
            object : SocketStream {
                override val input = input
                override val output = ByteArrayOutputStream().also { writes.add(it) }
                override fun close() { input.close(); closed.incrementAndGet() }
            }
        }, rpcTimeoutMillis = 200)
        runBlocking { client.hello() }
        val stalled = assertThrows(IOException::class.java) { runBlocking { client.list() } }
        assertTrue(stalled.message.orEmpty().contains("Timed out"))
        assertFalse(stalled is SubmissionUncertain)
        assertThrows(SubmissionUncertain::class.java) { runBlocking { client.submit("t1", "draft") } }
        assertEquals(listOf("hello", "terminal.send"), messages(writes.last()).map { it.string("method") })
        assertEquals(3, writes.size)
        assertTrue(closed.get() >= 3)
    }

    @Test(timeout = 5000) fun withheldRunReplyReconcilesOriginalShellBeforeAnotherCreate() = runBlocking {
        val calls = mutableListOf<String>()
        var acceptedLabels: JsonObject? = null
        var listingAvailable = false
        val open = StreamOpener {
            val replies = dev.cambraia.openherdr.ssh.QueueInputStream()
            object : SocketStream {
                override val input = replies
                override val output = object : ByteArrayOutputStream() {
                    override fun flush() {
                        val rpc = Json.parseToJsonElement(toString("UTF-8")).jsonObject
                        reset()
                        val method = rpc.string("method")!!
                        val id = rpc.string("id")!!.toInt()
                        calls += method
                        val response = when (method) {
                            "hello" -> captured("discovery", id, 1)
                            "doc.get" -> captured("layout", id, 2)
                            "terminal.run" -> {
                                acceptedLabels = rpc.getValue("params").jsonObject.getValue("labels").jsonObject
                                return // core accepted the run, but its acknowledgement never arrives
                            }
                            "terminal.list" -> {
                                if (!listingAvailable) { replies.close(); return }
                                val list = CoreProtocol.result(captured("terminals", id, 3), id.toLong())
                                val shell = JsonObject(list.objects("terminals").first() + ("labels" to acceptedLabels!!))
                                result(id, JsonObject(list + ("terminals" to JsonArray(listOf(shell)))).toString())
                            }
                            else -> error(method)
                        }
                        replies.sink.write(response.toByteArray())
                    }
                }
                override fun close() = replies.close()
            }
        }
        val client = CoreClient(open, rpcTimeoutMillis = 200)
        val id = BackendId("profile", BackendKind.Core, client.hello())
        val creates = CoreShellCreations()
        val tab = ShellTarget(null, "sp1", "tb1")
        assertThrows(CreationUncertain::class.java) { runBlocking { creates.create(CoreBackend(id, client), tab) } }
        assertThrows(CreationUncertain::class.java) { runBlocking { creates.create(CoreBackend(id, client), tab) } }
        listingAvailable = true
        assertEquals("t1", creates.create(CoreBackend(id, client), tab))
        assertEquals(listOf("doc.get", "terminal.run", "terminal.list", "terminal.list"), calls.filter { it != "hello" })
    }

    @Test fun replacingSocketCannotDeliverCloseToAnotherInstance() {
        val writes = mutableListOf<ByteArrayOutputStream>()
        val client = CoreClient(opener(listOf(hello(1,"first"), hello(2,"replacement")), writes), Dispatchers.Unconfined)
        runBlocking { client.hello() }
        assertThrows(IOException::class.java) { runBlocking { client.kill("t1") } }
        assertEquals(listOf("hello"), messages(writes.last()).map { it.string("method") })
    }

    @Test fun sendOnceAndStageFileOnOwningMachine() = runBlocking {
        val writes = mutableListOf<ByteArrayOutputStream>()
        val client = CoreClient(opener(listOf(
            hello(1, "core"), hello(2,"core") + result(3, """{"started":false,"turn":1}"""),
            hello(4,"core") + result(5, """{"bytes":3,"path":"/state/files/t2/fixture.txt"}"""),
        ), writes), Dispatchers.Unconfined)
        client.hello()
        client.submit("vps/t2","fixture prompt")
        assertEquals(listOf("hello","terminal.send"), messages(writes[1]).map { it.string("method") })
        assertEquals("/state/files/t2/fixture.txt",client.put("vps/t2","fixture.txt","ok\n".toByteArray()))
        val params = messages(writes[2]).last().getValue("params").jsonObject
        assertEquals("vps/t2",params.string("terminal"))
        assertEquals("b2sK",params.string("data"))
    }
}
