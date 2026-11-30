package dev.cambraia.openherdr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.cambraia.openherdr.data.BackendId
import dev.cambraia.openherdr.data.CreateObject
import dev.cambraia.openherdr.data.PendingCreate
import dev.cambraia.openherdr.data.Topology
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun CreateObject.noun() = when (this) {
    CreateObject.Workspace -> "workspace"
    CreateObject.Tab -> "tab"
    CreateObject.Shell, CreateObject.SplitPane -> "shell"
}

/** What the row says under its title: the next step for this request's [Reach]. */
fun pendingAdvice(pending: PendingCreate, reach: Reach): String {
    val product = pending.backend.kind.product()
    return when (reach) {
        Reach.Ready -> "It may already be running. Check again opens it; Forget only clears this note."
        Reach.Waiting -> "Waiting for $product to reconnect before it can be checked."
        Reach.Restarted -> "$product restarted, so this request can no longer be checked. Look for it on the PC, then forget it."
    }
}

/**
 * A create the destination never confirmed. It persists until it is checked or forgotten, so a
 * later create never quietly resumes it. Check again is offered only while the original instance
 * is connected; Forget clears the local note and leaves any shell that started running.
 */
@Composable
fun PendingCreateRow(
    pending: PendingCreate,
    home: String?,
    connected: Set<BackendId>,
    onCheck: suspend () -> Unit,
    onForget: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val reach = reach(pending.backend, connected)
    fun run(action: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Request failed"
            } finally {
                busy = false
            }
        }
    }
    Panel(modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Unconfirmed ${pending.kind.noun()} in ${pending.backend.kind.product()}",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(end = 8.dp),
            )
            if (pending.folder.isNotBlank()) CwdLine(Topology.tilde(pending.folder, home))
            pending.command?.let {
                Text("Start command: $it", style = MaterialTheme.typography.bodySmall, fontFamily = Mono, color = Graphite.muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(pendingAdvice(pending, reach), style = MaterialTheme.typography.bodySmall, color = Graphite.muted, modifier = Modifier.padding(end = 8.dp))
            error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.needsYou,
                    modifier = Modifier.padding(end = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(enabled = !busy, onClick = { run(onForget) }) { Text("Forget") }
                FilledTonalButton(enabled = !busy && reach == Reach.Ready, onClick = { run(onCheck) }) {
                    Text(if (busy) "Working…" else "Check again")
                }
            }
        }
    }
}
