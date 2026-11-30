package dev.cambraia.openherdr.data

import dev.cambraia.openherdr.protocol.Agent
import dev.cambraia.openherdr.protocol.HerdrClient
import dev.cambraia.openherdr.protocol.CoreClient
import dev.cambraia.openherdr.ssh.SocketUnavailable
import dev.cambraia.openherdr.protocol.Pane
import dev.cambraia.openherdr.protocol.PaneRead
import dev.cambraia.openherdr.protocol.TabInfo
import dev.cambraia.openherdr.protocol.StreamOpener
import dev.cambraia.openherdr.protocol.Workspace
import dev.cambraia.openherdr.ssh.PinStore
import dev.cambraia.openherdr.ssh.SshFailure
import dev.cambraia.openherdr.transcript.RemoteFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException

/** An authenticated transport to one herdr server. */
interface HerdrLink : StreamOpener, Closeable {
    val isConnected: Boolean
    val socketPath: String get() = "default"
    fun coreOpeners(explicit: String?): List<StreamOpener> = emptyList()

    /** Read-only file access on the host, used to show agent conversations; null when unsupported. */
    val files: RemoteFiles? get() = null
}

/** Opens a [HerdrLink] for a profile. Blocking; throws [SshFailure]. */
fun interface Connector {
    fun connect(profile: ServerProfile): HerdrLink
}

sealed interface Connection {
    data object Idle : Connection
    data class Connecting(val profile: ServerProfile, val attempt: Int) : Connection
    data class Connected(val profile: ServerProfile) : Connection
    data class NeedsTrust(val profile: ServerProfile, val failure: SshFailure.UnknownHostKey) : Connection
    data class Refused(val profile: ServerProfile, val failure: SshFailure.HostKeyChanged) : Connection
    data class Failed(val profile: ServerProfile, val message: String, val retrying: Boolean) : Connection

    val activeProfile: ServerProfile?
        get() = when (this) {
            Idle -> null
            is Connecting -> profile
            is Connected -> profile
            is NeedsTrust -> profile
            is Refused -> profile
            is Failed -> profile
        }
}

data class GroupClosePlan(val connection: Long, val panes: Set<String>)

data class Snapshot(
    val agents: List<Agent> = emptyList(),
    val workspaces: List<Workspace> = emptyList(),
    val tabs: List<TabInfo> = emptyList(),
    val panes: List<Pane> = emptyList(),
    /** Foreground command of each plain pane; absent or null when it sits at the shell prompt. */
    val commands: Map<String, String?> = emptyMap(),
    /** The server user's home directory, to show paths as `~/…`; null until known. */
    val home: String? = null,
    val loaded: Boolean = false,
    val revision: Long = 0,
    val backends: Set<BackendId> = emptySet(),
    val shellTargets: Map<String, ShellTarget> = emptyMap(),
    val turns: Map<String, Long> = emptyMap(),
    val warnings: List<String> = emptyList(),
    val probed: Set<BackendKind> = emptySet(),
    val tuiConnection: Long = 0,
    val tuiRevision: Long = 0,
    val spaceTargets: Map<String, SpaceTarget> = emptyMap(),
    val coreCanCreateSpace: Boolean = false,
) {
    fun createDestinations(objectType: CreateObject): List<BackendId> = backends.filter { id ->
        when (objectType) {
            CreateObject.Workspace -> id.kind == BackendKind.Tui || coreCanCreateSpace
            CreateObject.Tab -> if (id.kind == BackendKind.Core) spaceTargets.isNotEmpty()
                else workspaces.any { BackendId.parse(it.id, "space").first == id }
            CreateObject.Shell -> id.kind == BackendKind.Core && shellTargets.isNotEmpty()
            CreateObject.SplitPane -> id.kind == BackendKind.Tui && panes.any { BackendId.parse(it.id, "pane").first == id }
        }
    }.sortedBy { it.kind.ordinal }

    fun confirmDisplayedGroup(key: String, type: String, shown: List<PaneNode>): GroupClosePlan? =
        groupClosePlan(key, type)?.takeIf { plan -> plan.panes == shown.mapTo(mutableSetOf()) { it.id } }

    fun groupClosePlan(key: String, type: String): GroupClosePlan? {
        val (backend, _) = BackendId.parse(key, type)
        if (backend !in backends || backend.kind != BackendKind.Tui) return null
        val members = when (type) {
            "space" -> if (workspaces.any { it.id == key }) panes.filter { it.workspaceId == key } else return null
            "tab" -> if (tabs.any { it.id == key }) panes.filter { it.tabId == key } else return null
            else -> error("Expected a workspace or tab")
        }
        return GroupClosePlan(tuiConnection, members.mapTo(mutableSetOf()) { it.id })
    }
}

/**
 * Owns the connection to one herdr server: connects, keeps a live event subscription,
 * mirrors agents/workspaces into [snapshot], and reconnects with backoff when the link drops.
 * Events are treated as invalidation signals followed by authoritative reads, as the herdr
 * socket API recommends; a slow poll heals anything a dropped subscription missed.
 */
class ConnectionManager(
    private val scope: CoroutineScope,
    private val connector: Connector,
    private val pins: PinStore,
    private val onAlerts: (ServerProfile, List<AgentAlert>) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pollMillis: Long = 30_000,
    private val livenessMillis: Long = 5_000,
    creationJournal: java.io.File? = null,
) {
    private val _connection = MutableStateFlow<Connection>(Connection.Idle)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    private class Active(val backend: TerminalBackend, val link: HerdrLink) {
        val refresh = Channel<Unit>(Channel.CONFLATED)
        var snapshot: Snapshot = Snapshot()
    }

    private var tuiConnection = 0L
    private var generation = 0L
    private var job: Job? = null
    private val coreCreations = CoreCreations(creationJournal)
    private val active = mutableMapOf<BackendKind, Active>()

    @Synchronized
    fun connect(profile: ServerProfile) {
        disconnect()
        val token = generation
        _connection.value = Connection.Connecting(profile, 0)
        job = scope.launch { run(profile, token) }
    }

    fun trust(state: Connection.NeedsTrust) {
        pins.put(state.failure.hostId, state.failure.pin)
        connect(state.profile)
    }

    @Synchronized
    fun disconnect() {
        generation++
        job?.cancel()
        job = null
        active.clear()
        _connection.value = Connection.Idle
        _snapshot.value = Snapshot()
    }

    @Synchronized
    private fun route(key: String, type: String): Pair<Active, String> {
        val (id, raw) = BackendId.parse(key, type)
        return connected(id) to raw
    }

    suspend fun read(paneId: String, lines: Int? = null): PaneRead {
        val (current, raw) = route(paneId, "pane")
        // Core can scroll an alternate-screen application when asked for history.
        val history = lines ?: if (current.backend is CoreBackend) 0 else 300
        return current.backend.read(raw, history).copy(paneId = paneId)
    }

    suspend fun submit(paneId: String, text: String) {
        val (current, raw) = route(paneId, "pane")
        current.backend.submit(raw, text)
    }

    suspend fun sendKeys(paneId: String, keys: List<String>) {
        val (current, raw) = route(paneId, "pane")
        current.backend.keys(raw, keys)
    }

    fun files(paneId: String): RemoteFiles? {
        val (current, raw) = runCatching { route(paneId, "pane") }.getOrNull() ?: return null
        return current.link.files.takeUnless { current.backend is CoreBackend && '/' in raw }
    }

    suspend fun upload(paneId: String, name: String, bytes: ByteArray): String {
        val (current, raw) = route(paneId, "pane")
        val backend = current.backend
        return if (backend is CoreBackend && '/' in raw) backend.client.put(raw, name, bytes)
        else withContext(io) { current.link.files?.upload(name, bytes) ?: throw IOException("File access unavailable") }
    }

    suspend fun markSeen(paneId: String, visibleTurn: Long) {
        val (current, raw) = route(paneId, "pane")
        (current.backend as? CoreBackend)?.markSeen(raw, visibleTurn)
        current.refresh.trySend(Unit)
    }

    private fun Active.tui() = (backend as? TuiBackend)?.client ?: throw IOException("Layout action unavailable on core")

    private suspend fun tuiChange(key: String, type: String, action: suspend HerdrClient.(String) -> Unit) {
        val (current, raw) = route(key, type)
        current.tui().action(raw)
        current.refresh.trySend(Unit)
    }

    suspend fun renameWorkspace(key: String, label: String) = tuiChange(key, "space") { renameWorkspace(it, label) }
    suspend fun renameTab(key: String, label: String) = tuiChange(key, "tab") { renameTab(it, label) }
    suspend fun renamePane(key: String, label: String?) = tuiChange(key, "pane") { renamePane(it, label) }
    suspend fun closeGroup(key: String, type: String, plan: GroupClosePlan) {
        val (current, raw) = route(key, type)
        val client = current.tui()
        val members = client.panes().filter {
            if (type == "space") it.workspaceId == raw else it.tabId == raw
        }.mapTo(mutableSetOf()) { current.backend.id.key("pane", it.id) }
        if (snapshot.value.groupClosePlan(key, type) != plan || members != plan.panes || route(key, type).first !== current) {
            current.refresh.trySend(Unit)
            throw IOException("The group changed. Review its panes and confirm again.")
        }
        if (type == "space") client.closeWorkspace(raw) else client.closeTab(raw)
        current.refresh.trySend(Unit)
    }

    suspend fun coreClosePlan(key: String): Map<String, String> {
        val (current, raw) = route(key, "pane")
        return (current.backend as CoreBackend).closePlan(raw)
    }

    suspend fun closePane(key: String, confirmed: Set<String>) {
        val (current, raw) = route(key, "pane")
        current.backend.closePane(raw, confirmed)
        current.refresh.trySend(Unit)
    }

    @Synchronized
    private fun connected(id: BackendId) = active[id.kind]?.takeIf { it.backend.id == id }
        ?: throw IOException("The selected ${id.kind.title} instance is disconnected")

    suspend fun pendingCreates(profile: String): List<PendingCreate> = withContext(io) { coreCreations.pendingCreates(profile) }

    suspend fun resolvePendingCreate(backend: BackendId, requestId: String): String {
        val current = connected(backend)
        val core = current.backend as? CoreBackend ?: throw IOException("Pending creates belong to Desktop")
        return created(current, withContext(io) { coreCreations.resolve(core, requestId) }, null)
    }

    suspend fun retryPendingCreate(backend: BackendId, requestId: String): String {
        val current = connected(backend)
        val core = current.backend as? CoreBackend ?: throw IOException("Pending creates belong to Desktop")
        return created(current, withContext(io) { coreCreations.retry(core, requestId) }, null)
    }

    suspend fun abandonPendingCreate(requestId: String) = withContext(io) { coreCreations.abandon(requestId) }

    private fun createClient(current: Active, expected: Long?): HerdrClient {
        fun checkSession() = synchronized(this) {
            if (active[BackendKind.Tui] !== current || expected != tuiConnection)
                throw IOException("Terminal session changed. Reopen the create dialog.")
        }
        checkSession()
        return current.tui().guarded(::checkSession)
    }

    /** Desktop adopts unnamed groups. Only TUI receives [label]. */
    suspend fun createWorkspace(backend: BackendId, label: String?, cwd: String?, command: String?, tuiGeneration: Long? = null): String {
        val current = connected(backend)
        val core = current.backend as? CoreBackend
        return if (core == null) createClient(current, tuiGeneration).let { client ->
            created(current, client.createWorkspace(label, cwd), command, client)
        }
        else created(current, withContext(io) { coreCreations.workspace(core, cwd ?: current.link.files?.home, command) }, null)
    }

    /** Desktop adopts unnamed tabs. Only TUI receives [label]. */
    suspend fun createTab(backend: BackendId, workspaceId: String, label: String?, command: String?, tuiGeneration: Long? = null): String {
        val (current, raw) = route(workspaceId, "space")
        require(current.backend.id == backend) { "Workspace belongs to another backend" }
        val core = current.backend as? CoreBackend
        return if (core == null) createClient(current, tuiGeneration).let { client ->
            created(current, client.createTab(raw, label), command, client)
        }
        else {
            val parent = snapshot.value.spaceTargets[workspaceId] ?: throw IOException("Space is no longer available")
            created(current, withContext(io) { coreCreations.tab(core, parent, command) }, null)
        }
    }

    suspend fun createPane(backend: BackendId, targetPaneId: String, direction: String, cwd: String?, label: String?, command: String?, tuiGeneration: Long? = null): String {
        val (current, raw) = route(targetPaneId, "pane")
        require(current.backend.id == backend) { "Pane belongs to another backend" }
        val client = createClient(current, tuiGeneration)
        val pane = client.splitPane(raw, direction, cwd)
        if (label != null) client.renamePane(pane, label)
        return created(current, pane, command, client)
    }

    suspend fun createShell(backend: BackendId, tabId: String, command: String? = null): String {
        val (current, _) = route(tabId, "tab")
        require(current.backend.id == backend) { "Tab belongs to another backend" }
        val target = _snapshot.value.shellTargets[tabId] ?: throw IOException("Tab is no longer available")
        val core = current.backend as? CoreBackend ?: throw IOException("Core shell creation unavailable")
        return created(current, withContext(io) { coreCreations.shell(core, target, command) }, null)
    }

    private suspend fun created(current: Active, raw: String, command: String?, client: HerdrClient? = null): String {
        current.refresh.trySend(Unit)
        if (!command.isNullOrBlank()) requireNotNull(client).submit(raw, command)
        val key = current.backend.id.key("pane", raw)
        withTimeoutOrNull(5_000) { snapshot.first { s -> s.panes.any { it.id == key } } }
        return key
    }

    @Synchronized
    private fun state(token: Long, value: Connection) {
        if (generation == token) _connection.value = value
    }

    private suspend fun run(profile: ServerProfile, token: Long) {
        var attempt = 0
        val listings = mutableMapOf<BackendKind, Snapshot>()
        while (true) {
            state(token, Connection.Connecting(profile, attempt))
            try {
                var opened: HerdrLink? = null
                try {
                    val link = withContext(io) { connector.connect(profile).also { opened = it } }
                    session(profile, token, link, listings) { attempt = 0 }
                } finally {
                    withContext(NonCancellable + io) { opened?.close() }
                }
            } catch (e: SshFailure.UnknownHostKey) {
                state(token, Connection.NeedsTrust(profile, e))
                return
            } catch (e: SshFailure.HostKeyChanged) {
                state(token, Connection.Refused(profile, e))
                return
            } catch (e: SshFailure.AuthRejected) {
                state(token, Connection.Failed(profile, e.message ?: "Authentication failed", false))
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(this) {
                    if (token == generation) {
                        active.clear()
                        _snapshot.value = _snapshot.value.copy(backends = emptySet(), probed = emptySet())
                        state(token, Connection.Failed(profile, e.message ?: "Connection lost", true))
                    }
                }
            }
            delay(backoff(++attempt))
        }
    }

    private suspend fun discover(kind: BackendKind, profile: ServerProfile, link: HerdrLink): TerminalBackend? {
        if (kind == BackendKind.Tui) {
            val client = HerdrClient(link, io)
            return try {
                require(client.ping() > 0) { "Invalid TUI ping reply" }
                TuiBackend(BackendId(profile.id, kind, link.socketPath), client)
            } catch (_: SocketUnavailable) { null }
        }
        var problem: Exception? = null
        for (open in withContext(io) { link.coreOpeners(profile.coreSocketPath) }) {
            try {
                val client = CoreClient(open, io)
                return CoreBackend(BackendId(profile.id, kind, client.hello()), client)
            } catch (e: SocketUnavailable) {
                if (e.configured) throw e
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e
            }
        }
        if (problem != null) throw problem
        return null
    }

    private suspend fun session(profile: ServerProfile, token: Long, link: HerdrLink, listings: MutableMap<BackendKind, Snapshot>,
                                onHealthy: () -> Unit): Unit = coroutineScope {
        val outcomes = mutableMapOf<BackendKind, String?>()
        fun publish(kind: BackendKind, current: Active?, issue: String?) = synchronized(this@ConnectionManager) {
            if (generation != token) return@synchronized
            val tuiChanged = kind == BackendKind.Tui && (active[kind] !== current ||
                current != null && listings[kind] != current.snapshot)
            outcomes[kind] = issue
            if (kind == BackendKind.Tui && current != null && current !== active[kind]) tuiConnection++
            if (current == null) active.remove(kind) else active[kind] = current
            if (current != null) listings[kind] = current.snapshot
            else if (kind != BackendKind.Tui) listings.remove(kind)
            val parts = BackendKind.entries.mapNotNull { listings[it] }
            val warnings = outcomes.values.filterNotNull() + parts.flatMap { it.warnings }
            val previous = _snapshot.value
            val next = Snapshot(parts.flatMap { it.agents }, parts.flatMap { it.workspaces },
                parts.flatMap { it.tabs }, parts.flatMap { it.panes }, parts.flatMap { it.commands.entries }.associate { it.toPair() },
                home = link.files?.home, loaded = parts.isNotEmpty(), revision = previous.revision,
                tuiRevision = previous.tuiRevision + if (tuiChanged) 1 else 0,
                tuiConnection = tuiConnection, backends = active.values.map { it.backend.id }.toSet(), probed = outcomes.keys.toSet(),
                coreCanCreateSpace = parts.any { it.coreCanCreateSpace },
                spaceTargets = parts.flatMap { it.spaceTargets.entries }.associate { it.toPair() },
                shellTargets = parts.flatMap { it.shellTargets.entries }.associate { it.toPair() },
                turns = parts.flatMap { it.turns.entries }.associate { it.toPair() }, warnings = warnings)
            if (next != previous) _snapshot.value = next.copy(revision = previous.revision + 1)
            if (active.isNotEmpty()) {
                onHealthy()
                state(token, Connection.Connected(profile))
            }
            else if (outcomes.size == BackendKind.entries.size)
                state(token, Connection.Failed(profile, warnings.joinToString(" · ").ifBlank { "No running herdr sockets found" }, true))
        }
        for (kind in BackendKind.entries) launch {
            var attempt = 0
            while (true) {
                try {
                    val backend = discover(kind, profile, link)
                    if (backend == null) {
                        publish(kind, null, null)
                        delay(absenceDelay(kind, ++attempt))
                        continue
                    }
                    val current = Active(backend, link)
                    watch(current) { raw, previous ->
                        val next = raw.qualified(backend.id)
                        synchronized(this@ConnectionManager) {
                            if (generation == token) {
                                current.snapshot = next
                                publish(kind, current, null)
                                AgentAlerts.transitions(previous, next.agents).takeIf { it.isNotEmpty() }?.let { onAlerts(profile, it) }
                            }
                        }
                        attempt = 0
                        next.agents
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    publish(kind, null, if (e is SocketUnavailable && !e.configured) null else "${kind.title}: ${e.message}")
                    delay(if (e is SocketUnavailable) absenceDelay(kind, ++attempt) else backoff(++attempt))
                }
            }
        }
        while (true) {
            delay(livenessMillis)
            if (!link.isConnected) throw IOException("SSH session closed")
        }
    }

    private suspend fun watch(current: Active, publish: (Snapshot, List<Agent>?) -> List<Agent>): Unit = coroutineScope {
        val backend = current.backend
        val subscription = MutableStateFlow<Set<String>?>(if (backend is CoreBackend) emptySet() else null)
        launch {
            subscription.collectLatest { panes ->
                if (panes == null) return@collectLatest
                while (true) {
                    try {
                        backend.events(panes).collect { current.refresh.trySend(Unit) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (backend is TuiBackend) throw e
                        // A fresh read below also tests whether this backend needs rediscovery.
                    }
                    if (backend is TuiBackend) throw IOException("Terminal subscription closed")
                    current.refresh.trySend(Unit)
                    delay(1_000)
                }
            }
        }
        launch { while (true) { delay(pollMillis); current.refresh.trySend(Unit) } }
        var previous: List<Agent>? = null
        if (backend is TuiBackend) current.refresh.trySend(Unit) // core starts with its subscription ack
        for (signal in current.refresh) {
            val snapshot = backend.snapshot()
            previous = publish(snapshot, previous)
            if (backend is TuiBackend) subscription.value = snapshot.agents.mapTo(sortedSetOf()) { it.paneId }
        }
    }

    internal fun absenceDelay(kind: BackendKind, attempt: Int): Long =
        if (kind == BackendKind.Tui) pollMillis.coerceAtMost(30_000) else (pollMillis shl (attempt - 1).coerceIn(0, 5)).coerceAtMost(600_000)

    private fun backoff(attempt: Int): Long = (1_000L shl (attempt - 1).coerceIn(0, 5)).coerceAtMost(30_000)
}
