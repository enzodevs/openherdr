package dev.cambraia.openherdr.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.io.EOFException
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

internal fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().map { it.jsonObject }

object CoreProtocol {
    fun request(id: Long, method: String, params: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        put("params", params)
    }.toString() + "\n"

    fun result(line: String?, id: Long): JsonObject {
        val message = message(line)
        if (message["id"] != JsonPrimitive(id)) throw IOException("Mismatched core response ID")
        (message["error"] as? JsonObject)?.let {
            val kind = (it["data"] as? JsonObject)?.string("kind") ?: "rpc_error"
            throw HerdrException(kind, it.string("message") ?: "Core RPC failed")
        }
        return message["result"] as? JsonObject ?: throw IOException("Missing core result")
    }

    private fun message(line: String?): JsonObject {
        val obj = Json.parseToJsonElement(line ?: throw EOFException("Core closed the connection")).jsonObject
        if (obj.string("jsonrpc") != "2.0") throw IOException("Expected core JSON-RPC 2.0")
        return obj
    }

    /** Heartbeats carry no changes. Unknown event kinds can safely invalidate the listing. */
    fun invalidates(line: String): Boolean {
        val obj = message(line)
        return when (obj.string("method")) {
            "missed" -> true
            "event" -> {
                val p = obj.getValue("params").jsonObject
                p.string("type") != "doc" || (p["data"] as? JsonObject)?.string("name") == "herdr-app"
            }
            else -> false
        }
    }
}

class SubmissionUncertain(cause: Throwable) :
    IOException("Delivery is uncertain. Check the terminal before sending again. Your draft is saved.", cause)

class CreationUncertain(cause: Throwable) :
    IOException("Creation is uncertain. Check the previous request before creating again.", cause)

class CoreClient(private val opener: StreamOpener, private val io: CoroutineDispatcher = Dispatchers.IO,
                 private val rpcTimeoutMillis: Long = 30_000) {
    private val ids = AtomicLong()
    @Volatile private var instance: String? = null
    internal var canStartShell = false
        private set
    internal var canWriteLayout = false
        private set
    private val generation = buildJsonObject { put("generation", 1) }

    private fun exchange(stream: SocketStream, reader: java.io.BufferedReader, method: String, params: JsonObject, writing: AtomicBoolean? = null): JsonObject {
        val id = ids.incrementAndGet()
        val request = CoreProtocol.request(id, method, params).toByteArray()
        writing?.set(true)
        stream.output.write(request)
        stream.output.flush()
        return CoreProtocol.result(reader.readLine(), id)
    }

    private fun handshake(stream: SocketStream, reader: java.io.BufferedReader): JsonObject {
        val result = exchange(stream, reader, "hello", generation)
        require(result["generation"] == JsonPrimitive(1)) { "Unsupported core generation" }
        return result
    }

    private fun JsonObject.instanceId() = getValue("core").jsonObject.string("id")?.takeIf { it.isNotBlank() }
        ?: throw IOException("Missing core identity")

    // Opening an SSH channel is blocking. A cancelled caller can leave immediately even
    // when a provider ignores interruption. A stream returned after cancellation is closed.
    private suspend fun acquire(): SocketStream = suspendCancellableCoroutine { reply ->
        val worker = CoroutineScope(Dispatchers.IO).launch {
            try {
                runInterruptible {
                    reply.resume(opener.open()) { _, stream, _ -> stream.close() }
                }
            } catch (e: Exception) {
                reply.resumeWith(Result.failure(e))
            }
        }
        reply.invokeOnCancellation { worker.cancel() }
    }

    private suspend fun <T> withStream(block: (SocketStream) -> T): T = withContext(io) {
        acquire().use { stream ->
            suspendCancellableCoroutine { reply ->
                reply.invokeOnCancellation { stream.close() }
                if (reply.isActive) reply.resumeWith(runCatching { block(stream) })
            }
        }
    }

    suspend fun hello(): String {
        val discovered = withTimeoutOrNull(15_000) {
            withStream { handshake(it, it.input.bufferedReader()) }
        } ?: throw IOException("Timed out waiting for core hello")
        val methods = (discovered["methods"] as? JsonArray).orEmpty()
        canStartShell = JsonPrimitive("terminal.run") in methods &&
            JsonPrimitive("shell") in (discovered["features"] as? JsonArray).orEmpty()
        canWriteLayout = JsonPrimitive("doc.get") in methods && JsonPrimitive("doc.set") in methods
        instance = discovered.instanceId()
        return discovered.instanceId()
    }

    // Replacing the socket can reuse t1 for a different program. Verify the instance on
    // the very connection carrying the operation before delivering any input or kill.
    private fun checkInstance(stream: SocketStream, reader: java.io.BufferedReader) {
        val expected = checkNotNull(instance) { "Discover core before opening a terminal" }
        if (handshake(stream, reader).instanceId() != expected) throw IOException("Core instance changed")
    }

    private suspend fun call(method: String, params: JsonObject = buildJsonObject {}, uncertain: ((Exception) -> IOException)? = null): JsonObject {
        val writing = uncertain?.let { AtomicBoolean(false) }
        try {
            return withTimeoutOrNull(rpcTimeoutMillis) {
                val context = coroutineContext
                withStream { stream ->
                    val reader = stream.input.bufferedReader()
                    checkInstance(stream, reader)
                    context.ensureActive()
                    exchange(stream, reader, method, params, writing)
                }
            } ?: throw IOException("Timed out waiting for $method")
        } catch (e: CancellationException) {
            throw e
        } catch (e: HerdrException) {
            // A forwarded call can lose its reply inside core. Even a local holder timeout
            // can follow a successful spawn. Only explicit rejections release a create request.
            if (writing?.get() == true && method in setOf("terminal.run", "doc.set") &&
                e.code !in setOf("invalid_params", "invalid_template", "config", "name_taken", "not_found",
                    "machine_unknown", "unknown_method", "needs_update", "needs_login", "denied", "conflict")
            ) throw uncertain(e)
            throw e
        } catch (e: Exception) {
            if (writing?.get() == true) throw uncertain(e)
            throw e
        }
    }

    suspend fun list(all: Boolean = false) = call("terminal.list", buildJsonObject { if (all) put("all", true) })
    private fun terminal(address: String, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("terminal", address)
        fields()
    }
    suspend fun get(address: String) = call("terminal.get", terminal(address))
    private fun document(machine: String?, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("name", "herdr-app")
        machine?.let { put("on", it) }
        fields()
    }

    data class LayoutRevision(val value: JsonObject?, val version: Long)

    suspend fun layoutRevision(machine: String?): LayoutRevision {
        val r = call("doc.get", document(machine))
        val version = (r["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        require(version != null && version >= 0) { "Layout document has no valid revision" }
        val value = r.getValue("value")
        require(value == JsonNull || value is JsonObject) { "Cannot decode herdr-app layout document" }
        return LayoutRevision(value as? JsonObject, version)
    }

    suspend fun layout(machine: String?) = layoutRevision(machine).value

    suspend fun setLayout(machine: String?, revision: Long, value: JsonObject) {
        val result = call("doc.set", document(machine) {
            put("version", revision)
            put("value", value)
        }, uncertain = ::CreationUncertain)
        if (result["version"] != JsonPrimitive(revision + 1))
            throw CreationUncertain(IOException("Missing layout write acknowledgement"))
    }

    suspend fun read(address: String, lines: Int): PaneRead {
        val r = call("terminal.read", terminal(address) { put("lines", lines.coerceAtLeast(0)) })
        return PaneRead(address, r.getValue("text").jsonPrimitive.content, truncated = r["complete"] == JsonPrimitive(false))
    }

    suspend fun submit(address: String, text: String) {
        if (text.isEmpty()) call("terminal.keys", terminal(address) { putJsonArray("keys") { add("enter") } }, uncertain = ::SubmissionUncertain)
        else call("terminal.send", terminal(address) { put("text", text) }, uncertain = ::SubmissionUncertain)
    }

    suspend fun keys(address: String, keys: List<String>) {
        call("terminal.keys", terminal(address) { put("keys", JsonArray(keys.map(::JsonPrimitive))) })
    }

    suspend fun run(space: String, tab: String, machine: String?, cwd: String?, requestId: String): String {
        val r = call("terminal.run", buildJsonObject {
            cwd?.takeIf { it.isNotBlank() }?.let { put("cwd", it) }
            machine?.let { put("on", it) }
            put("keep", true)
            putJsonObject("labels") {
                put("openherdr.create", requestId)
                put("herdr.space", space)
                put("herdr.tab", tab)
                put("herdr.seen", "0")
            }
        }, uncertain = ::CreationUncertain)
        return r.string("address")?.takeIf {
            it.substringAfterLast('/').isNotBlank() && it.substringBeforeLast('/', "").ifEmpty { null } == machine
        } ?: throw CreationUncertain(IOException("Missing or unexpected terminal address"))
    }

    suspend fun kill(address: String) { call("terminal.kill", terminal(address)) }

    suspend fun label(address: String, key: String, value: String) {
        call("terminal.label", terminal(address) { putJsonObject("labels") { put(key, value) } })
    }

    suspend fun put(address: String, name: String, bytes: ByteArray): String {
        require(bytes.size <= 8 * 1024 * 1024) { "Core attachments are limited to 8 MiB" }
        return call("terminal.put", terminal(address) {
            put("name", name)
            put("data", Base64.getEncoder().encodeToString(bytes))
        }).getValue("path").jsonPrimitive.content
    }

    fun events(): Flow<Unit> = callbackFlow {
        val stream = withTimeoutOrNull(15_000) { acquire() } ?: throw IOException("Timed out opening core events")
        launch(io) {
            runCatching {
                val reader = stream.input.bufferedReader()
                withTimeoutOrNull(15_000) {
                    runInterruptible {
                        checkInstance(stream, reader)
                        exchange(stream, reader, "events.subscribe", buildJsonObject {})
                    }
                } ?: throw IOException("Timed out subscribing to core events")
                send(Unit) // reconcile after subscription establishment, including after EOF
                while (true) {
                    // The server sends a heartbeat every 15 s even when nothing changes.
                    val line = withTimeoutOrNull(45_000) { runInterruptible { reader.readLine() } } ?: break
                    if (CoreProtocol.invalidates(line)) send(Unit)
                }
            }.onSuccess { channel.close() }.onFailure { channel.close(it) }
        }
        awaitClose { stream.close() }
    }.flowOn(io)
}
