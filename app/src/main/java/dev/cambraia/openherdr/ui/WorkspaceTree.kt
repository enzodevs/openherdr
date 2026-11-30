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
import dev.cambraia.openherdr.protocol.AgentStatus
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
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!pending) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                content()
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.needsYou) }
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
                            error = e.message ?: "Request failed"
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
private fun Field(value: String, onValue: (String) -> Unit, label: String, placeholder: String? = null, mono: Boolean = false, last: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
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

/** New workspace (with a directory) or new tab; both can start a command right away. */
@Composable
fun NewShellDialog(tab: String, onCreate: suspend (String?) -> Unit, onDismiss: () -> Unit) {
    var command by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    ActionDialog("New shell in $tab", if (checking) "Check live terminals" else "Create", onConfirm = {
        try {
            onCreate(command.trim().ifEmpty { null })
        } catch (e: dev.cambraia.openherdr.protocol.CreationUncertain) {
            checking = true
            throw e
        } catch (e: Exception) {
            checking = false
            throw e
        }
    }, onDismiss = onDismiss) {
        Field(command, { command = it }, "Run command", placeholder = "Optional, e.g. codex", mono = true, last = true)
    }
}

@Composable
fun CreateDialog(
    title: String,
    withCwd: Boolean,
    home: String?,
    onCreate: suspend (label: String?, cwd: String?, command: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var cwd by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }
    ActionDialog(
        title, "Create",
        onConfirm = { onCreate(label.trim().ifEmpty { null }, if (withCwd) expandHome(cwd.trim(), home) else null, command.trim().ifEmpty { null }) },
        onDismiss = onDismiss,
    ) {
        Field(label, { label = it }, "Name", placeholder = "Optional")
        if (withCwd) Field(cwd, { cwd = it }, "Directory", placeholder = "~", mono = true)
        Field(command, { command = it }, "Run command", placeholder = "Optional, e.g. npm run dev", mono = true, last = true)
        Text("Created in the background; the PC keeps its current focus.", style = MaterialTheme.typography.bodySmall, color = Graphite.muted)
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
