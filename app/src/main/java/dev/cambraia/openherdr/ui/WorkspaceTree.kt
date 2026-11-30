package dev.cambraia.openherdr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cambraia.openherdr.data.PaneNode
import dev.cambraia.openherdr.data.TabNode
import dev.cambraia.openherdr.data.Topology
import dev.cambraia.openherdr.data.WorkspaceNode
import dev.cambraia.openherdr.data.BackendId
import dev.cambraia.openherdr.data.BackendKind
import dev.cambraia.openherdr.protocol.Agent
import dev.cambraia.openherdr.protocol.AgentStatus
import dev.cambraia.openherdr.protocol.CreationUncertain
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Any pane as a card: agent avatar or terminal mark, what it is, and where it runs. */
@Composable
fun PaneCard(node: PaneNode, home: String?, modifier: Modifier = Modifier, offline: Boolean = false, onClick: () -> Unit) {
    val blocked = node.agent?.status == AgentStatus.Blocked
    Panel(
        modifier.fillMaxWidth(),
        onClick = onClick,
        color = if (blocked) MaterialTheme.colorScheme.errorContainer else Graphite.raised,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            PaneMark(node)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(node.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                node.detail?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = if (node.agent == null) Mono else null,
                        color = Graphite.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                node.cwd?.let { CwdLine(Topology.tilde(it, home)) }
            }
            if (offline) Text("Offline", style = MaterialTheme.typography.labelMedium, color = Graphite.muted)
            else node.agent?.let { StatusPill(it.status) }
        }
    }
}

@Composable
fun CwdLine(path: String, modifier: Modifier = Modifier) {
    Text(
        path,
        fontFamily = Mono,
        fontSize = 12.sp,
        color = Graphite.faint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.semantics { contentDescription = "Directory $path" },
    )
}

/** The agent's avatar, or a terminal mark that lights up while a command runs. */
@Composable
fun PaneMark(node: PaneNode, size: Dp = 48.dp) {
    val agent = node.agent
    if (agent != null) {
        AgentAvatar(agent, size)
        return
    }
    val running = node.command != null
    Surface(
        color = if (running) Graphite.highest else Graphite.high,
        contentColor = if (running) Graphite.text else Graphite.faint,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(Glyphs.Terminal, contentDescription = null, modifier = Modifier.size(size * 0.46f)) }
    }
}

data class MenuAction(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

@Composable
fun Overflow(description: String, actions: List<MenuAction>) {
    if (actions.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = description, tint = Graphite.muted) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Graphite.high) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label, color = if (action.danger) Graphite.needsYou else Graphite.text) },
                    onClick = { open = false; action.onClick() },
                )
            }
        }
    }
}

/** A workspace is the parent: the larger title, with its tabs hanging from a rail underneath. */
@Composable
fun WorkspaceHeader(node: WorkspaceNode, modifier: Modifier = Modifier, origin: String? = null, collapsed: Boolean, onToggle: () -> Unit, actions: List<MenuAction>) {
    val turn by animateFloatAsState(if (collapsed) 0f else 90f, label = "fold")
    Row(
        modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(14.dp))
            .clickable(onClickLabel = if (collapsed) "Expand workspace" else "Collapse workspace", onClick = onToggle)
            .padding(start = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Glyphs.Chevron, contentDescription = null, tint = Graphite.muted, modifier = Modifier.padding(end = 6.dp).size(20.dp).rotate(turn))
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                node.title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                listOfNotNull(origin, plural(node.tabs.size, "tab"), plural(node.panes.size, "pane")).joinToString(" · ", prefix = "  "),
                style = MaterialTheme.typography.labelMedium,
                color = Graphite.faint,
                maxLines = 1,
            )
            if (collapsed) node.status?.let { Dot(it.hue(), 8.dp, Modifier.padding(start = 10.dp)) }
        }
        Overflow("Workspace ${node.title} actions", actions)
    }
}

/** A tab sits one step in from its workspace: a smaller title, how many panes, its status when folded. */
@Composable
fun TabHeader(node: TabNode, modifier: Modifier = Modifier, collapsed: Boolean, onToggle: () -> Unit, actions: List<MenuAction>) {
    val turn by animateFloatAsState(if (collapsed) 0f else 90f, label = "fold")
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = if (collapsed) "Expand tab" else "Collapse tab", onClick = onToggle)
            .padding(start = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Glyphs.Chevron, contentDescription = null, tint = Graphite.faint, modifier = Modifier.padding(end = 6.dp).size(16.dp).rotate(turn))
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                node.title,
                style = MaterialTheme.typography.titleSmall,
                color = Graphite.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text("  ${node.panes.size}", style = MaterialTheme.typography.labelMedium, color = Graphite.faint, maxLines = 1)
            // Folded, the header still says whether anything inside wants attention.
            if (collapsed) node.panes.mapNotNull { it.agent?.status }.minByOrNull { it.attentionRank }?.let { Dot(it.hue(), 6.dp, Modifier.padding(start = 10.dp)) }
        }
        Overflow("Tab ${node.title} actions", actions)
    }
}

/**
 * Everything inside a workspace is set in from it and joined by a rail on the left, so a tab reads
 * as belonging to the workspace above rather than as its sibling. The rail reaches up across the
 * list's gap to meet the item before it.
 */
fun Modifier.underWorkspace(): Modifier = padding(start = 18.dp).drawBehind {
    val x = -8.dp.toPx()
    drawLine(Graphite.outline, Offset(x, -8.dp.toPx()), Offset(x, size.height), strokeWidth = 1.dp.toPx())
}

fun plural(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"

/** What closing will end, one line per pane, so the confirmation names real things. */
fun describePanes(panes: List<PaneNode>, home: String?): List<String> = panes.map { node ->
    listOfNotNull(node.title, node.command?.takeIf { it != node.title && node.agent == null }, node.cwd?.let { Topology.tilde(it, home) })
        .distinct().joinToString(" · ")
}

/**
 * A dialog whose action talks to the server: it stays open while the request runs and shows
 * the server's error inline, so a failed close or rename is never silently lost.
 */
@Composable
private fun ActionDialog(
    title: String,
    confirm: String,
    danger: Boolean = false,
    enabled: Boolean = true,
    onConfirm: suspend () -> Unit,
    onDismiss: () -> Unit,
    describe: (Exception) -> String = { it.message ?: "Request failed" },
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!pending) onDismiss() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                content()
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.needsYou,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && !pending,
                onClick = {
                    pending = true
                    error = null
                    scope.launch {
                        try {
                            onConfirm()
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = describe(e)
                        } finally {
                            pending = false
                        }
                    }
                },
            ) { Text(if (pending) "Working…" else confirm, color = if (danger && !pending) Graphite.needsYou else MaterialTheme.colorScheme.primary) }
        },
        dismissButton = { TextButton(enabled = !pending, onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Field(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    placeholder: String? = null,
    mono: Boolean = false,
    last: Boolean = false,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
        enabled = enabled,
        textStyle = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono) else MaterialTheme.typography.bodyMedium,
        keyboardOptions = KeyboardOptions(
            capitalization = if (mono) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            autoCorrectEnabled = !mono,
            imeAction = if (last) ImeAction.Done else ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun RenameDialog(title: String, initial: String, allowEmpty: Boolean = false, onRename: suspend (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    ActionDialog(title, "Rename", enabled = allowEmpty || name.isNotBlank(), onConfirm = { onRename(name.trim()) }, onDismiss = onDismiss) {
        Field(name, { name = it }, "Name", last = true)
        if (allowEmpty) Text("Leave empty to clear the name.", style = MaterialTheme.typography.bodySmall, color = Graphite.muted)
    }
}

/** What a create lands in, said the way the PC shows it. */
private fun BackendKind.landing(named: Boolean): String = when (this) {
    BackendKind.Tui -> "Created in the background; the PC keeps its current focus."
    BackendKind.Core -> if (named) "Herdr desktop names it after its folder. Rename it on the desktop." else "Added to Herdr desktop on the PC."
}

fun BackendKind.product(): String = when (this) {
    BackendKind.Tui -> "herdr"
    BackendKind.Core -> "Herdr desktop"
}

/** Whether a pinned backend instance can take a request right now. */
enum class Reach { Ready, Waiting, Restarted }

/**
 * [Reach.Restarted]: the same kind is back under another instance, which can never resolve or
 * receive a request pinned to the old one, so nothing falls back to it.
 */
fun reach(pinned: BackendId, connected: Set<BackendId>): Reach = when {
    pinned in connected -> Reach.Ready
    connected.any { it.profile == pinned.profile && it.kind == pinned.kind } -> Reach.Restarted
    else -> Reach.Waiting
}

/** A create the destination never confirmed, pinned to its instance and request. */
data class Unconfirmed(val backend: BackendId, val requestId: String)

/**
 * Agents seen on this server, most used first, as one-tap start commands. herdr reports the
 * integration's id ("claude", "codex", "pi"), which is also the command that starts it.
 */
fun startCommandSuggestions(agents: List<Agent>, limit: Int = 4): List<String> =
    agents.mapNotNull { it.agent?.trim() }
        .filter { CommandWord.matches(it) }
        .groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(limit).map { it.key }

private val CommandWord = Regex("^[a-z][a-z0-9._-]{0,31}$")

/**
 * Why the create dialog's action is unavailable, or null when it can run. An unconfirmed request
 * waits for its own instance; a fresh create waits for the pinned destination. Neither falls back.
 */
fun createBlocker(target: BackendId?, unconfirmed: Unconfirmed?, destinations: List<BackendId>, connected: Set<BackendId>, offered: Int): String? {
    unconfirmed?.let { u ->
        return when (reach(u.backend, connected)) {
            Reach.Ready -> null
            Reach.Waiting -> "Waiting for ${u.backend.kind.product()} to reconnect. The request stays listed on the board."
            Reach.Restarted -> "${u.backend.kind.product()} restarted, so this request can no longer be checked. " +
                "Look for it on the PC, then forget it on the board."
        }
    }
    return when {
        target == null -> "Not connected. Wait for the server to come back."
        target in connected && target in destinations -> null
        destinations.any { it.kind == target.kind && it in connected } -> "${target.kind.product()} restarted. Tap ${target.kind.title} to use it again."
        offered > 1 -> "${target.kind.title} is not available right now. Choose another or wait."
        else -> "${target.kind.product()} is not available right now. Wait for it to reconnect."
    }
}

internal data class CreateFields(
    val destination: BackendId?,
    val tuiGeneration: Long,
    val label: String = "",
    val cwd: String = "",
    val command: String = "",
) {
    fun singleReplacement(available: List<BackendId>, pending: Unconfirmed?): BackendId? =
        available.singleOrNull()?.takeIf { pending == null && destination != null && it != destination &&
            it.profile == destination.profile && it.kind == destination.kind }
}

/**
 * Every create: an optional name, directory and start command. [destinations] lists where the new
 * group can go; with more than one, a segmented choice opens on [initial]. Tabs, panes and shells
 * pass their parent's backend alone and get no choice.
 *
 * The chosen [BackendId] is pinned, instance included: when it drops, the dialog waits instead of
 * sending to another backend. Herdr desktop may answer that a create is uncertain; the fields then
 * lock and the button checks that one request through [onResolve], only while its instance is
 * [connected]. Herdr desktop names new groups after their folder, so the name field is Terminal-only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateDialog(
    title: String,
    destinations: List<BackendId>,
    connected: Set<BackendId>,
    home: String?,
    withLabel: Boolean = true,
    withCwd: Boolean = false,
    initial: BackendId? = null,
    suggestions: List<String> = emptyList(),
    initialGeneration: Long,
    tuiGeneration: Long,
    onCreate: suspend (backend: BackendId, label: String?, cwd: String?, command: String?, tuiGeneration: Long?) -> Unit,
    onResolve: suspend (Unconfirmed) -> Unit,
    stillPending: suspend (requestId: String) -> Boolean,
    onDismiss: () -> Unit,
) {
    var fields by remember { mutableStateOf(CreateFields(initial ?: destinations.firstOrNull(), initialGeneration)) }
    var unconfirmed by remember { mutableStateOf<Unconfirmed?>(null) }
    val target = fields.destination
    val editable = unconfirmed == null
    // The choice keeps every kind offered since opening, so a dropped one reads as unavailable instead of vanishing.
    val kinds = remember { sortedSetOf<BackendKind>() }.apply { addAll(destinations.map { it.kind }); target?.let { add(it.kind) } }
    fun current(kind: BackendKind) = destinations.firstOrNull { it.kind == kind && it in connected }
    val named = withLabel && target?.kind == BackendKind.Tui
    val staleTui = target?.kind == BackendKind.Tui && fields.tuiGeneration != tuiGeneration
    val blocked = if (staleTui) "Terminal session changed. Reopen this dialog." else createBlocker(target, unconfirmed, destinations, connected, kinds.size)
    ActionDialog(
        title, if (unconfirmed != null) "Check again" else "Create",
        enabled = blocked == null,
        onConfirm = {
            val pending = unconfirmed
            val backend = target ?: throw java.io.IOException("Not connected")
            try {
                if (pending != null) onResolve(pending)
                else onCreate(
                    backend,
                    fields.label.trim().ifEmpty { null }.takeIf { named },
                    if (withCwd) expandHome(fields.cwd.trim(), home) else null,
                    fields.command.trim().ifEmpty { null },
                    fields.tuiGeneration.takeIf { backend.kind == BackendKind.Tui },
                )
            } catch (e: CreationUncertain) {
                unconfirmed = Unconfirmed(pending?.backend ?: backend, e.requestId)
                throw e
            } catch (e: Exception) {
                // A failed check unlocks only once the request is gone; otherwise it stays bound.
                if (pending != null && runCatching { stillPending(pending.requestId) }.getOrDefault(true).not()) unconfirmed = null
                throw e
            }
        },
        onDismiss = onDismiss,
        describe = { e ->
            if (e is CreationUncertain) "${unconfirmed?.backend?.kind?.product() ?: "herdr"} has not confirmed this request. " +
                "The shell may already exist, so check it before creating another."
            else e.message ?: "Request failed"
        },
    ) {
        if (kinds.size > 1) {
            Text("Open in", style = MaterialTheme.typography.labelLarge, color = Graphite.muted)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                kinds.forEachIndexed { index, kind ->
                    val option = current(kind)
                    SegmentedButton(
                        selected = kind == target?.kind,
                        onClick = { option?.let { fields = fields.copy(destination = it, tuiGeneration = tuiGeneration) } },
                        enabled = editable && option != null,
                        shape = SegmentedButtonDefaults.itemShape(index, kinds.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = Graphite.highest,
                            activeContentColor = Graphite.text,
                            inactiveContainerColor = Color.Transparent,
                            inactiveContentColor = Graphite.muted,
                        ),
                    ) { Text(kind.title) }
                }
            }
        }
        if (kinds.size == 1) fields.singleReplacement(destinations.filter { it in connected }, unconfirmed)?.let { replacement ->
            TextButton(onClick = { fields = fields.copy(destination = replacement, tuiGeneration = tuiGeneration) }) {
                Text("Use ${replacement.kind.title}")
            }
        }
        if (named) Field(fields.label, { fields = fields.copy(label = it) }, "Name", placeholder = "Optional", enabled = editable)
        if (withCwd) Field(fields.cwd, { fields = fields.copy(cwd = it) }, "Directory", placeholder = "~", mono = true, enabled = editable)
        Field(fields.command, { fields = fields.copy(command = it) }, "Start command", placeholder = "Optional, e.g. claude", mono = true, last = true, enabled = editable)
        if (suggestions.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions.forEach { word ->
                    val selected = fields.command.trim() == word
                    FilterChip(
                        selected = selected,
                        onClick = { fields = fields.copy(command = if (selected) "" else word) },
                        enabled = editable,
                        label = { Text(word, fontFamily = Mono) },
                    )
                }
            }
        }
        Text(blocked ?: target?.kind?.landing(withLabel).orEmpty(), style = MaterialTheme.typography.bodySmall, color = Graphite.muted)
    }
}

/** `~/x` → `<home>/x`. Blank means herdr's default. */
fun expandHome(path: String, home: String?): String? = when {
    path.isEmpty() -> null
    home != null && path == "~" -> home
    home != null && path.startsWith("~/") -> home + path.removePrefix("~")
    else -> path
}

@Composable
fun ConfirmCloseDialog(title: String, lines: List<String>, warning: String?, onClose: suspend () -> Unit, onDismiss: () -> Unit) {
    ActionDialog(title, "Close", danger = true, onConfirm = onClose, onDismiss = onDismiss) {
        if (lines.isNotEmpty()) {
            Text("This ends:", style = MaterialTheme.typography.bodyMedium)
            Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                lines.forEach { Text("• $it", fontFamily = Mono, fontSize = 12.sp, color = Graphite.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
        warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.needsYou) }
    }
}

/** Closing anything that holds agents stops them, which deserves its own sentence. */
fun agentWarning(panes: List<PaneNode>): String? {
    val agents = panes.count { it.agent != null }
    return if (agents == 0) null else "${plural(agents, "agent")} will be stopped. This cannot be undone."
}
