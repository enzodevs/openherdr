package dev.cambraia.openherdr.protocol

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
