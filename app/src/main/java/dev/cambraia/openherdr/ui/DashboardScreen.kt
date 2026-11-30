package dev.cambraia.openherdr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.cambraia.openherdr.data.TabNode
import dev.cambraia.openherdr.data.Topology
import dev.cambraia.openherdr.data.WorkspaceNode
import dev.cambraia.openherdr.data.PendingCreate
import dev.cambraia.openherdr.data.GroupClosePlan
import dev.cambraia.openherdr.data.CreateObject
import dev.cambraia.openherdr.data.BackendId
import dev.cambraia.openherdr.data.BackendKind
import dev.cambraia.openherdr.data.CreateDefaults
import dev.cambraia.openherdr.data.Connection
import dev.cambraia.openherdr.data.ServerProfile
import dev.cambraia.openherdr.data.Snapshot
import dev.cambraia.openherdr.protocol.Agent
import dev.cambraia.openherdr.protocol.AgentStatus

/** Server-side changes the tree can make; each suspends until herdr has answered. */
interface TreeActions {
    suspend fun pendingCreates(profile: String): List<PendingCreate>
    suspend fun resolvePendingCreate(backend: BackendId, requestId: String): String
    suspend fun retryPendingCreate(backend: BackendId, requestId: String): String
    suspend fun abandonPendingCreate(requestId: String)
    /** Returns the new workspace's first pane. */
    suspend fun createWorkspace(backend: BackendId, label: String?, cwd: String?, command: String?, tuiGeneration: Long?): String
    suspend fun createShell(backend: BackendId, tabId: String, command: String?): String
    suspend fun createTab(backend: BackendId, workspaceId: String, label: String?, command: String?, tuiGeneration: Long?): String
    /** Splits [targetPaneId] ("right" or "down"); returns the new pane. */
    suspend fun createPane(backend: BackendId, targetPaneId: String, direction: String, cwd: String?, label: String?, command: String?, tuiGeneration: Long?): String
    suspend fun renameWorkspace(workspaceId: String, label: String)
    suspend fun renameTab(tabId: String, label: String)
    suspend fun closeGroup(key: String, type: String, plan: GroupClosePlan)
}

private sealed interface TreeDialog {
    data class NewWorkspace(val tuiGeneration: Long) : TreeDialog
    data class NewShell(val tab: TabNode) : TreeDialog
    data class NewTab(val ws: WorkspaceNode, val tuiGeneration: Long) : TreeDialog
    data class NewPane(val tab: TabNode, val direction: String, val tuiGeneration: Long) : TreeDialog
    data class RenameWorkspace(val ws: WorkspaceNode) : TreeDialog
    data class RenameTab(val tab: TabNode) : TreeDialog
    data class CloseWorkspace(val ws: WorkspaceNode, val plan: GroupClosePlan) : TreeDialog
    data class CloseTab(val tab: TabNode, val plan: GroupClosePlan) : TreeDialog
}

/** Agents tab: the live board of the connected server, or a server picker when disconnected. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AgentsTab(
    connection: Connection,
    snapshot: Snapshot,
    profiles: List<ServerProfile>,
    bottomInset: androidx.compose.ui.unit.Dp,
    onConnect: (ServerProfile) -> Unit,
    onAddServer: () -> Unit,
    onOpenPane: (String) -> Unit,
    actions: TreeActions,
    onRetry: () -> Unit,
    onDeviceKey: () -> Unit,
    onTrust: (Connection.NeedsTrust) -> Unit,
    onDisconnect: () -> Unit,
    /** The destination last used for a new workspace on this server, when it has one. */
    rememberedDestination: () -> BackendKind? = { null },
    onDestinationUsed: (BackendKind) -> Unit = {},
    listState: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    collapsed: MutableList<String> = remember { mutableStateListOf() },
) {
    val profile = connection.activeProfile
    val live = connection is Connection.Connected
    // Actions need the backend now, not its cached rows from before a reconnect.
    fun online(backend: BackendId) = live && backend in snapshot.backends
    val destinations = if (live) snapshot.createDestinations(CreateObject.Workspace) else emptyList()
    val createWorkspace = destinations.isNotEmpty()
    // The origin hint only tells rows apart while more than one backend is on the board.
    val mixed = (snapshot.backends.map { it.kind } + snapshot.workspaces.map { BackendId.parse(it.id, "space").first.kind }).toSet().size > 1
    // Dialogs belong to the server profile; a backend reconnect never discards a create in progress.
    var dialog by remember(profile?.id) { mutableStateOf<TreeDialog?>(null) }
    // Renames act on the TUI session they were opened in (closes re-check their own plan below).
    androidx.compose.runtime.LaunchedEffect(snapshot.tuiConnection) {
        if (dialog is TreeDialog.RenameWorkspace || dialog is TreeDialog.RenameTab) dialog = null
    }
    val connected = if (live) snapshot.backends else emptySet()
    // Unconfirmed creates live in the backend's journal, so they come back after a restart.
    var pendingVersion by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val pending by androidx.compose.runtime.produceState(emptyList<PendingCreate>(), profile?.id, pendingVersion) {
        value = profile?.id?.let { id -> runCatching { actions.pendingCreates(id) }.getOrNull() } ?: emptyList()
    }
    var notice by remember(profile?.id) { mutableStateOf<String?>(null) }
    suspend fun stillPending(requestId: String) =
        profile?.id?.let { id -> actions.pendingCreates(id).any { it.requestId == requestId } } ?: false
    suspend fun resolve(backend: BackendId, requestId: String) = try {
        onOpenPane(actions.resolvePendingCreate(backend, requestId))
    } finally {
        pendingVersion++
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomInset),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "header") {
            ScreenHeader(
                title = profile?.name ?: "Workspaces",
                subtitle = connection.summary(),
                inset = 8.dp,
            ) {
                if (snapshot.loaded && createWorkspace) {
                    FilledTonalIconButton(onClick = { dialog = TreeDialog.NewWorkspace(snapshot.tuiConnection) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Add, contentDescription = "New workspace")
                    }
                }
                if (profile != null) {
                    FilledTonalIconButton(onClick = onDisconnect, shapes = IconButtonDefaults.shapes()) {
                        Icon(Glyphs.Power, contentDescription = "Disconnect")
                    }
                }
            }
        }
        if (snapshot.loaded && snapshot.warnings.isNotEmpty()) item(key = "backend-warning") {
            Panel(Modifier.fillMaxWidth().animateItem()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Part of this server could not be read", style = MaterialTheme.typography.titleSmall)
                    snapshot.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.muted) }
                }
            }
        }
        notice?.let { message ->
            item(key = "pending-notice") {
                Panel(Modifier.fillMaxWidth().animateItem()) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(message, style = MaterialTheme.typography.bodySmall, color = Graphite.muted, modifier = Modifier.weight(1f))
                        androidx.compose.material3.TextButton(onClick = { notice = null }) { Text("OK") }
                    }
                }
            }
        }
        if (profile != null) items(pending, key = { "pending-${it.requestId}" }) { request ->
            PendingCreateRow(
                request, snapshot, connected,
                onCheck = {
                    try {
                        resolve(request.backend, request.requestId)
                    } catch (e: Exception) {
                        // A check that settles the request removes its row; keep the answer on the board.
                        if (e !is kotlinx.coroutines.CancellationException && !stillPending(request.requestId)) notice = e.message
                        throw e
                    }
                },
                onRetry = {
                    try { onOpenPane(actions.retryPendingCreate(request.backend, request.requestId)) }
                    finally { pendingVersion++ }
                },
                onForget = {
                    try { actions.abandonPendingCreate(request.requestId) } finally { pendingVersion++ }
                },
                modifier = Modifier.animateItem(),
            )
        }
        when {
            profile == null && profiles.isEmpty() -> item(key = "first-run") {
                EmptyState(
                    shape = MaterialShapes.Cookie9Sided.toShape(),
                    title = "Add your first server",
                    body = "OpenHerdr connects over SSH to the machine where herdr runs. Nothing is installed there.",
                    modifier = Modifier.padding(top = 48.dp),
                ) { Button(onClick = onAddServer) { Text("Add server") } }
            }
            profile == null -> {
                item(key = "pick") { SectionLabel("Connect to") }
                items(profiles, key = { it.id }) { server ->
                    ServerCard(server, live = false, onClick = { onConnect(server) }, modifier = Modifier.animateItem())
                }
            }
            connection is Connection.Failed && !connection.retrying -> item(key = "auth") {
                EmptyState(
                    shape = MaterialShapes.Ghostish.toShape(),
                    title = "Could not sign in",
                    body = connection.message,
                    tint = Graphite.needsYou.copy(alpha = 0.35f),
                    modifier = Modifier.padding(top = 32.dp),
                ) {
                    Button(onClick = onDeviceKey) { Text("Show device key") }
                    OutlinedButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) { Text("Try again") }
                }
            }
            connection is Connection.Refused -> item(key = "refused") {
                EmptyState(
                    shape = MaterialShapes.Burst.toShape(),
                    title = "Server identity changed",
                    body = "Connection refused for your safety.",
                    tint = Graphite.needsYou.copy(alpha = 0.35f),
                    modifier = Modifier.padding(top = 32.dp),
                ) { Button(onClick = onDisconnect) { Text("Close") } }
            }
            !snapshot.loaded -> item(key = "loading") {
                Column(Modifier.fillMaxWidth().padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ContainedLoadingIndicator(Modifier.size(72.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(connection.summary(), color = Graphite.muted)
                }
            }
            snapshot.workspaces.isEmpty() && snapshot.panes.isEmpty() -> item(key = "empty") {
                EmptyState(
                    shape = MaterialShapes.Flower.toShape(),
                    title = "No workspaces yet",
                    body = emptyBody(live, snapshot.backends.map { it.kind }.toSet(), createWorkspace),
                    modifier = Modifier.padding(top = 32.dp),
                ) { if (createWorkspace) Button(onClick = { dialog = TreeDialog.NewWorkspace(snapshot.tuiConnection) }) { Text("New workspace") } }
            }
            else -> {
                val tree = Topology.build(snapshot)
                if (snapshot.agents.isNotEmpty()) item(key = "summary") { Summary(snapshot.agents) }
                val waiting = Topology.needsYou(tree)
                if (waiting.isNotEmpty()) {
                    item(key = "needs") { SectionLabel("Needs you", trailing = "${waiting.size}", modifier = Modifier.animateItem()) }
                    items(waiting, key = { "needs-${it.id}" }) { node ->
                        PaneCard(node, snapshot.home, Modifier.animateItem(), offline = !online(BackendId.parse(node.id, "pane").first)) { onOpenPane(node.id) }
                    }
                }
                tree.forEach { ws ->
                    val backend = BackendId.parse(ws.workspace.id, "space").first
                    val kind = backend.kind
                    val online = online(backend)
                    item(key = "ws-${ws.workspace.id}") {
                        WorkspaceHeader(
                            ws,
                            Modifier.animateItem(),
                            collapsed = ws.workspace.id in collapsed,
                            onToggle = { if (!collapsed.remove(ws.workspace.id)) collapsed.add(ws.workspace.id) },
                            origin = listOfNotNull(kind.title.takeIf { mixed }, "Offline".takeIf { !online }).joinToString(" · ").ifEmpty { null },
                            actions = if (!online) emptyList() else listOfNotNull(
                                MenuAction("New tab") { dialog = TreeDialog.NewTab(ws, snapshot.tuiConnection) }.takeIf { kind.managesLayout || ws.workspace.id in snapshot.spaceTargets },
                                MenuAction("Rename workspace") { dialog = TreeDialog.RenameWorkspace(ws) }.takeIf { kind.managesLayout },
                                MenuAction("Close workspace…", danger = true) { snapshot.confirmDisplayedGroup(ws.workspace.id, "space", ws.panes)?.let { dialog = TreeDialog.CloseWorkspace(ws, it) } }.takeIf { kind.managesLayout },
                            ),
                        )
                    }
                    if (ws.workspace.id !in collapsed) ws.tabs.forEach { tab ->
                        item(key = "tab-${tab.tab.id}") {
                            TabHeader(
                                tab,
                                Modifier.animateItem().underWorkspace(),
                                collapsed = tab.tab.id in collapsed,
                                onToggle = { if (!collapsed.remove(tab.tab.id)) collapsed.add(tab.tab.id) },
                                actions = if (!online) emptyList() else if (!kind.managesLayout) listOfNotNull(
                                    MenuAction("New shell") { dialog = TreeDialog.NewShell(tab) }.takeIf { tab.tab.id in snapshot.shellTargets },
                                ) else listOfNotNull(
                                    // A split needs a pane to split; herdr never leaves a tab without one.
                                    MenuAction("New pane to the right") { dialog = TreeDialog.NewPane(tab, "right", snapshot.tuiConnection) }.takeIf { tab.panes.isNotEmpty() },
                                    MenuAction("New pane below") { dialog = TreeDialog.NewPane(tab, "down", snapshot.tuiConnection) }.takeIf { tab.panes.isNotEmpty() },
                                    MenuAction("Rename tab") { dialog = TreeDialog.RenameTab(tab) },
                                    MenuAction("Close tab…", danger = true) { snapshot.confirmDisplayedGroup(tab.tab.id, "tab", tab.panes)?.let { dialog = TreeDialog.CloseTab(tab, it) } },
                                ),
                            )
                        }
                        if (tab.tab.id !in collapsed) items(tab.panes, key = { it.id }) { node ->
                            PaneCard(node, snapshot.home, Modifier.animateItem().underWorkspace(), offline = !online) { onOpenPane(node.id) }
                        }
                    }
                }
            }
        }
    }

    val suggestions = remember(snapshot.agents) { startCommandSuggestions(snapshot.agents) }
    // Tabs, panes and shells are pinned to their parent's backend instance; no choice, no fallback.
    fun parent(key: String, type: String) = listOf(BackendId.parse(key, type).first)
    val created: suspend (suspend () -> String) -> Unit = { create ->
        try { onOpenPane(create()) } finally { pendingVersion++ }
    }
    @Composable
    fun Create(title: String, destinations: List<BackendId>, withLabel: Boolean = true, withCwd: Boolean = false, initial: BackendId? = null,
               initialGeneration: Long = snapshot.tuiConnection, onCreate: suspend (BackendId, String?, String?, String?, Long?) -> String) = CreateDialog(
        title, destinations, connected, snapshot.home, withLabel = withLabel, withCwd = withCwd, initial = initial, suggestions = suggestions,
        initialGeneration = initialGeneration, tuiGeneration = snapshot.tuiConnection,
        onCreate = { b, label, cwd, command, gen -> created { onCreate(b, label, cwd, command, gen) } },
        onResolve = { resolve(it.backend, it.requestId) },
        stillPending = ::stillPending,
        onDismiss = { dialog = null },
    )
    when (val d = dialog) {
        null -> Unit
        is TreeDialog.NewWorkspace -> Create(
            "New workspace", destinations, withCwd = true, initialGeneration = d.tuiGeneration,
            initial = remember(d) { CreateDefaults.pick(destinations, rememberedDestination()) },
        ) { backend, label, cwd, command, gen ->
            actions.createWorkspace(backend, label, cwd, command, gen).also { onDestinationUsed(backend.kind) }
        }
        is TreeDialog.NewShell -> Create("New shell in ${d.tab.title}", parent(d.tab.tab.id, "tab"), withLabel = false) { b, _, _, command, _ ->
            actions.createShell(b, d.tab.tab.id, command)
        }
        is TreeDialog.NewTab -> Create("New tab in ${d.ws.title}", parent(d.ws.workspace.id, "space"), initialGeneration = d.tuiGeneration) { b, label, _, command, gen ->
            actions.createTab(b, d.ws.workspace.id, label, command, gen)
        }
        is TreeDialog.NewPane -> Create("New pane in ${d.tab.title}", parent(d.tab.tab.id, "tab"), initialGeneration = d.tuiGeneration) { b, label, _, command, gen ->
            val beside = d.tab.panes.last()
            actions.createPane(b, beside.id, d.direction, beside.cwd, label, command, gen)
        }
        is TreeDialog.RenameWorkspace -> RenameDialog(
            "Rename workspace", d.ws.workspace.label,
            onRename = { actions.renameWorkspace(d.ws.workspace.id, it) }, onDismiss = { dialog = null },
        )
        is TreeDialog.RenameTab -> RenameDialog(
            "Rename tab", d.tab.tab.label.takeIf { it != d.tab.tab.number.toString() }.orEmpty(),
            onRename = { actions.renameTab(d.tab.tab.id, it) }, onDismiss = { dialog = null },
        )
        is TreeDialog.CloseWorkspace -> if (d.plan != snapshot.groupClosePlan(d.ws.workspace.id, "space")) {
            androidx.compose.runtime.LaunchedEffect(d) { dialog = null }
        } else ConfirmCloseDialog(
            "Close workspace ${d.ws.title}?", describePanes(d.ws.panes, snapshot.home), agentWarning(d.ws.panes),
            onClose = { actions.closeGroup(d.ws.workspace.id, "space", d.plan) }, onDismiss = { dialog = null },
        )
        is TreeDialog.CloseTab -> if (d.plan != snapshot.groupClosePlan(d.tab.tab.id, "tab")) {
            androidx.compose.runtime.LaunchedEffect(d) { dialog = null }
        } else ConfirmCloseDialog(
            "Close tab ${d.tab.title}?", describePanes(d.tab.panes, snapshot.home), agentWarning(d.tab.panes),
            onClose = { actions.closeGroup(d.tab.tab.id, "tab", d.plan) }, onDismiss = { dialog = null },
        )
    }

    if (connection is Connection.NeedsTrust) {
        TrustHostDialog(connection.failure.hostId, connection.failure.pin, onTrust = { onTrust(connection) }, onCancel = onDisconnect)
    }
    if (connection is Connection.Refused) {
        HostKeyChangedDialog(connection.failure.hostId, connection.failure.expected, connection.failure.actual, onClose = onDisconnect)
    }
}

@Composable
private fun Summary(agents: List<Agent>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Stat("Need you", agents.count { it.status == AgentStatus.Blocked }, AgentStatus.Blocked, Modifier.weight(1f))
        Stat("Working", agents.count { it.status == AgentStatus.Working }, AgentStatus.Working, Modifier.weight(1f))
        Stat("Done", agents.count { it.status == AgentStatus.Done }, AgentStatus.Done, Modifier.weight(1f))
    }
}

@Composable
private fun Stat(label: String, count: Int, status: AgentStatus, modifier: Modifier) {
    val loud = status == AgentStatus.Blocked && count > 0
    Panel(modifier, color = if (loud) MaterialTheme.colorScheme.errorContainer else Graphite.raised) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text("$count", style = MaterialTheme.typography.headlineLarge, color = if (count > 0) status.hue() else Graphite.faint)
            Text(label, style = MaterialTheme.typography.labelMedium, color = Graphite.muted)
        }
    }
}

/** A server as a card: tinted mark, name and address; [live] marks the connected one. */
@Composable
fun ServerCard(
    server: ServerProfile,
    live: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = { Icon(Glyphs.Chevron, contentDescription = null, tint = Graphite.faint) },
) {
    Panel(modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            ServerMark(server)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(server.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (live) Dot(Graphite.done, 6.dp, Modifier.padding(start = 6.dp))
                }
                Text(
                    "${server.user}@${server.host}" + (if (server.port != 22) ":${server.port}" else "") +
                        (server.herdrSession?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = Mono,
                    color = Graphite.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { trailing() }
        }
    }
}

private val MarkTints = listOf(Color(0xFF8CC4FF), Color(0xFF86DCA9), Color(0xFFE5B8FF), Color(0xFFFFC98A), Color(0xFF8FE3E0))

/**
 * Two letters and a tint picked from the host, so "PC (Wi-Fi)" and "PC (WireGuard)" differ:
 * the capitals of the part in parentheses when there is one ("WF", "WG"), else of the name.
 */
@Composable
private fun ServerMark(server: ServerProfile) {
    val letters = serverInitials(server.name)
    val tint = MarkTints[Math.floorMod(server.host.hashCode(), MarkTints.size)]
    Surface(
        color = tint.copy(alpha = 0.14f),
        contentColor = tint,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.18f)),
        modifier = Modifier.size(44.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(letters, fontFamily = Display, style = MaterialTheme.typography.labelLarge)
        }
    }
}

fun serverInitials(name: String): String {
    val focus = Regex("\\(([^)]+)\\)").find(name)?.groupValues?.get(1) ?: name
    val capitals = focus.filter { it.isUpperCase() || it.isDigit() }
    val words = focus.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    return when {
        capitals.length >= 2 -> capitals.take(2)
        words.size >= 2 -> "${words[0].first()}${words[1].first()}"
        words.isNotEmpty() -> words[0].take(2)
        else -> "?"
    }.uppercase()
}

/** Why the board is empty and what can fill it, per backend that is connected. */
fun emptyBody(live: Boolean, kinds: Set<BackendKind>, canCreate: Boolean): String = when {
    !live -> "Reconnecting. Workspaces appear when the server is back."
    canCreate && BackendKind.Core in kinds && BackendKind.Tui in kinds -> "Create one here, in herdr or in Herdr desktop."
    canCreate && BackendKind.Core in kinds -> "Create one here or in Herdr desktop."
    canCreate -> "Create one here or in herdr."
    BackendKind.Core in kinds -> "Start a terminal in Herdr desktop to see it here."
    else -> "Start herdr on this server to see it here."
}

fun Connection.summary(): String = when (this) {
    Connection.Idle -> "Not connected"
    is Connection.Connecting -> if (attempt == 0) "Connecting…" else "Reconnecting…"
    is Connection.Connected -> "Live · ${profile.user}@${profile.host}"
    is Connection.NeedsTrust -> "Waiting for you to trust the server"
    is Connection.Refused -> "Refused"
    is Connection.Failed -> if (retrying) "Reconnecting… $message" else "Could not sign in"
}
