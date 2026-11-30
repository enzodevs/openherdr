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
private data class PendingCreate(
    val target: ShellTarget,
    val request: String,
    val pane: String,
    val label: String,
    val folder: String,
    val command: String?,
    val commandAttempted: Boolean = false,
)

private val desktopRandom = java.security.SecureRandom()
private fun desktopId(prefix: String) = prefix + UUID(desktopRandom.nextLong(), desktopRandom.nextLong()).toString().replace("-", "")

/** Bound a retry to the original parent, backend instance and request, even after rediscovery. */
internal class CoreCreations(file: File? = null) {
    private val lock = Mutex()
    private val journal = file?.let(::AtomicFile)
    private val pending: MutableMap<String, PendingCreate> by lazy {
        val bytes = try { journal?.readFully() } catch (_: FileNotFoundException) { null }
        bytes?.let { Json.decodeFromString(it.decodeToString()) } ?: mutableMapOf()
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

    suspend fun workspace(backend: CoreBackend, label: String?, folder: String?, command: String?) =
        create(backend, CreateObject.Workspace, null, null, null, label, folder, command)

    suspend fun tab(backend: CoreBackend, parent: SpaceTarget, label: String?, command: String?) =
        create(backend, CreateObject.Tab, parent.machine, parent.space, null, label, null, command)

    suspend fun shell(backend: CoreBackend, parent: ShellTarget, command: String? = null) =
        create(backend, CreateObject.Shell, parent.machine, parent.space, parent.tab, null, null, command)

    private suspend fun create(backend: CoreBackend, kind: CreateObject, machine: String?, space: String?, tab: String?,
                               label: String?, folder: String?, command: String?): String = lock.withLock {
        val key = backend.id.key("create", listOf(kind.name, machine, space, tab).joinToString("/") { escapeId(it.orEmpty()) })
        val client = backend.client
        val previous = pending[key]
        val operation: PendingCreate
        val address: String
        if (previous != null) {
            operation = previous
            val record = try {
                client.findCreation(machine, previous.request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw CreationUncertain(e)
            }
            if (record != null && record.string("state") !in setOf("live", "finished"))
                throw CreationUncertain(IOException("Unknown state for the previous terminal"))
            if (record == null || record.string("state") == "finished") {
                save(key, null)
                throw IOException("Checked the previous request. Its shell is no longer live. Confirm to create again.")
            }
            address = requireNotNull(record.string("address"))
        } else {
            val document = client.layout(machine)
            // Existing-tab shell creation relies on labels alone and needs no desktop layout write.
            val spaces = if (kind == CreateObject.Shell) document?.objects("spaces").orEmpty()
                else CoreLayout.decode(document).spaces
            val target = ShellTarget(machine, space ?: desktopId("sp"), tab ?: desktopId("tb"))
            val parent = space?.let { requireNotNull(spaces.singleOrNull { group -> group.string("id") == it }) { "Space is no longer available" } }
            require(tab == null || parent?.objects("tabs")?.count { it.string("id") == tab } == 1) { "Tab is no longer available" }
            operation = PendingCreate(target, UUID.randomUUID().toString(), desktopId("p"), label.orEmpty(),
                folder ?: parent?.string("folder").orEmpty(), command?.takeUnless { it.isBlank() })
            save(key, operation)
            address = try {
                client.run(target.space, target.tab, machine, operation.folder, operation.request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CreationUncertain) {
                throw e
            } catch (e: Exception) {
                save(key, null) // definite rejection, or no mutation reached the socket
                throw e
            }
        }

        if (kind != CreateObject.Shell) {
            try {
                place(client, operation, kind == CreateObject.Workspace, address)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CreationUncertain) {
                throw e
            } catch (e: Exception) {
                throw IOException("Shell $address exists. Its layout could not be saved: ${e.message}. Retry to finish placement.", e)
            }
        }
        if (operation.command != null && !operation.commandAttempted) {
            save(key, operation.copy(commandAttempted = true))
            try {
                client.submit(address, operation.command)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A send may already have reached the program. The next check opens this same shell.
                throw IOException("Shell $address was created. Check the terminal for the start command. Retry to open it. ${e.message}", e)
            }
        }
        save(key, null)
        address
    }

    private suspend fun CoreClient.findCreation(machine: String?, request: String): JsonObject? {
        val listing = list(all = true)
        if (machine != null && listing.objects("machines").none {
            it.string("state") == "connected" && it.string("name") == machine
        }) throw IOException("Target machine is offline")
        val matches = listing.getValue("terminals").jsonArray.map { it.jsonObject }.filter {
            val address = requireNotNull(it.string("address"))
            address.substringBeforeLast('/', "").ifEmpty { null } == machine &&
                (it["labels"] as? JsonObject)?.string("openherdr.create") == request
        }
        require(matches.size <= 1) { "Multiple terminals matched this request" }
        return matches.singleOrNull()
    }

    private suspend fun place(client: CoreClient, op: PendingCreate, newSpace: Boolean, address: String) {
        repeat(8) {
            val revision = client.layoutRevision(op.target.machine)
            val layout = CoreLayout.decode(revision.value)
            val updated = layout.place(op.target, newSpace, op.label, op.folder, op.pane, address)
            if (updated == layout.document) return
            try {
                client.setLayout(op.target.machine, revision.version, updated)
                return
            } catch (e: HerdrException) {
                if (e.code != "conflict") throw e
            }
        }
        throw IOException("Desktop layout is changing repeatedly")
    }
}
