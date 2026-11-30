package dev.cambraia.openherdr.data

import androidx.core.util.AtomicFile
import dev.cambraia.openherdr.protocol.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

data class SpaceTarget(val machine: String?, val space: String)
enum class CreateObject { Workspace, Tab, Shell, SplitPane }

@Serializable
data class PendingCreate(
    val requestId: String,
    val backend: BackendId,
    val kind: CreateObject,
    val target: ShellTarget,
    val folder: String,
    val command: String?,
    val commandAttempted: Boolean = false,
    // Older launches have a request label but no directly addressable alias.
    internal val terminalName: String? = null,
    val retryAvailable: Boolean = false,
    val inspectedAddress: String? = null,
)

private val desktopRandom = java.security.SecureRandom()
private fun desktopId(prefix: String) = prefix + UUID(desktopRandom.nextLong(), desktopRandom.nextLong()).toString().replace("-", "")

internal class CoreCreations(file: File? = null) {
    private val lock = Mutex()
    private val journal = file?.let(::AtomicFile)
    private val pending: MutableMap<String, PendingCreate> by lazy {
        val bytes = try { journal?.readFully() } catch (_: FileNotFoundException) { null }
        val records = bytes?.let { Json.parseToJsonElement(it.decodeToString()).jsonObject }.orEmpty()
        val requests = mutableMapOf<String, PendingCreate>()
        for ((key, value) in records) {
            val request = if ('/' in key) {
                val (backend, parent) = BackendId.parse(key, "create")
                val old = value.jsonObject
                PendingCreate(
                    requestId = old.getValue("request").jsonPrimitive.content,
                    backend = backend,
                    kind = CreateObject.valueOf(parent.substringBefore('/')),
                    target = Json.decodeFromJsonElement(old.getValue("target")),
                    folder = old.getValue("folder").jsonPrimitive.content,
                    command = old["command"]?.jsonPrimitive?.contentOrNull,
                    commandAttempted = old["commandAttempted"]?.jsonPrimitive?.boolean ?: false,
                )
            } else Json.decodeFromJsonElement<PendingCreate>(value).also { require(it.requestId == key) }
            require(requests.put(request.requestId, request) == null) { "Duplicate pending request ID" }
        }
        requests
    }

    private fun save(key: String, value: PendingCreate?) {
        val next = pending.toMutableMap()
        if (value == null) next.remove(key) else next[key] = value
        journal?.let { file ->
            val bytes = Json.encodeToString(next).toByteArray()
            val out = file.startWrite()
            try {
                out.write(bytes)
                file.finishWrite(out)
                if (!file.readFully().contentEquals(bytes)) throw IOException("Could not save pending core request")
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }
        pending.clear()
        pending.putAll(next)
    }

    suspend fun pendingCreates(profile: String) = lock.withLock { pending.values.filter { it.backend.profile == profile } }

    suspend fun abandon(requestId: String) = lock.withLock {
        require(requestId in pending) { "Create request is no longer pending" }
        save(requestId, null)
    }

    suspend fun workspace(backend: CoreBackend, folder: String?, command: String?) =
        create(backend, CreateObject.Workspace, null, null, null, folder, command)

    suspend fun tab(backend: CoreBackend, parent: SpaceTarget, command: String?) =
        create(backend, CreateObject.Tab, parent.machine, parent.space, null, null, command)

    suspend fun shell(backend: CoreBackend, parent: ShellTarget, command: String? = null) =
        create(backend, CreateObject.Shell, parent.machine, parent.space, parent.tab, null, command)

    private suspend fun create(backend: CoreBackend, kind: CreateObject, machine: String?, space: String?, tab: String?,
                               folder: String?, command: String?): String = lock.withLock {
        val parent = space?.let { id ->
            backend.client.layout(machine)?.objects("spaces")?.singleOrNull { it.string("id") == id }
                ?: throw IOException("Space is no longer available")
        }
        require(tab == null || parent?.objects("tabs")?.count { it.string("id") == tab } == 1) { "Tab is no longer available" }
        val cwd = folder ?: parent?.string("folder").orEmpty()
        val start = command?.takeUnless { it.isBlank() }
        // An ordinary retry of identical input must never launch or submit a second time.
        pending.values.firstOrNull {
            it.inspectedAddress == null && it.backend == backend.id && it.kind == kind && it.target.machine == machine &&
                (space == null || it.target.space == space) && (tab == null || it.target.tab == tab) &&
                it.folder == cwd && it.command == start
        }?.let { throw CreationUncertain(IOException("Matching create request is pending"), it.requestId) }

        val target = ShellTarget(machine, space ?: desktopId("sp"), tab ?: desktopId("tb"))
        val requestId = UUID.randomUUID().toString()
        val name = requestId.replace("-", "") // core accepts launch aliases of up to 32 characters
        val operation = PendingCreate(requestId, backend.id, kind, target, cwd, start, terminalName = name)
        save(requestId, operation)
        val address = try {
            backend.client.run(target.space, target.tab, machine, cwd, requestId, name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CreationUncertain) {
            throw e
        } catch (e: Exception) {
            save(requestId, null) // definite rejection, or no mutation reached the socket
            throw e
        }
        finish(backend.client, operation, address)
    }

    suspend fun resolve(backend: CoreBackend, requestId: String): String = lock.withLock {
        val op = request(backend, requestId)
        val record = lookup(backend.client, op) ?: run {
            if (op.inspectedAddress == null) save(requestId, op.copy(retryAvailable = true))
            throw CreationUncertain(IOException("The launch has not registered yet"), requestId)
        }
        inspect(op, record)
    }

    /** Confirmed retry of the same launch. The destination reserves live aliases under its registry lock. */
    suspend fun retry(backend: CoreBackend, requestId: String): String = lock.withLock {
        val op = request(backend, requestId)
        val name = requireNotNull(op.terminalName) { "This older request has no retry alias" }
        require(op.retryAvailable && op.inspectedAddress == null) { "Check the original request before retrying" }
        lookup(backend.client, op)?.let { return@withLock inspect(op, it) }
        // A delayed original launch can register between the lookup and this run.
        try {
            backend.client.run(op.target.space, op.target.tab, op.target.machine, op.folder, requestId, name)
        } catch (e: HerdrException) {
            if (e.code != "name_taken") throw e
        }
        val record = lookup(backend.client, op) ?: throw CreationUncertain(IOException("Awaiting registration"), requestId)
        inspect(op, record)
    }

    private fun request(backend: CoreBackend, id: String): PendingCreate {
        val op = pending[id] ?: throw IOException("Create request is no longer pending")
        require(op.backend == backend.id) { "Create request belongs to another backend instance" }
        return op
    }

    private suspend fun lookup(client: CoreClient, op: PendingCreate): JsonObject? = try {
        val address = op.terminalName?.let { name -> op.target.machine?.let { "$it/$name" } ?: name }
            ?: legacyAddress(client, op)
        client.get(address).also {
            require(it.matches(op)) { "Destination returned a different terminal" }
            require(it.string("state") in setOf("live", "finished")) { "Unknown terminal state" }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is HerdrException && e.code == "not_found" && op.terminalName != null) null
        else throw CreationUncertain(e, op.requestId)
    }

    private fun inspect(op: PendingCreate, record: JsonObject): String {
        if (record.string("state") == "finished") {
            save(op.requestId, null)
            throw IOException("The requested shell has finished.")
        }
        if ((record.string("pid")?.toLongOrNull() ?: 0) <= 0)
            throw CreationUncertain(IOException("Core is still starting the shell"), op.requestId)
        val address = requireNotNull(record.string("address"))
        // Inspection never sends input. Keep an unattempted command available for manual copying.
        val remaining = if (op.command != null && !op.commandAttempted)
            op.copy(inspectedAddress = address, retryAvailable = false) else null
        save(op.requestId, remaining)
        return address
    }

    private fun JsonObject.matches(op: PendingCreate): Boolean {
        val address = string("address") ?: return false
        return address.substringAfterLast('/').isNotBlank() &&
            address.substringBeforeLast('/', "").ifEmpty { null } == op.target.machine &&
            (get("labels") as? JsonObject)?.string("openherdr.create") == op.requestId
    }

    // Old launches have no alias. A list can supply a candidate for a direct check,
    // but an omitted forwarded machine cannot establish absence.
    private suspend fun legacyAddress(client: CoreClient, op: PendingCreate): String {
        val matches = client.list(all = true).objects("terminals").filter { it.matches(op) }
        return matches.singleOrNull()?.string("address") ?: throw IOException("Could not locate the original terminal")
    }

    private suspend fun finish(client: CoreClient, op: PendingCreate, address: String): String {
        if (op.command != null && !op.commandAttempted) {
            save(op.requestId, op.copy(commandAttempted = true))
            try {
                client.submit(address, op.command)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw CreationUncertain(IOException("Check shell $address for the start command", e), op.requestId)
            }
        }
        save(op.requestId, null)
        return address
    }
}
