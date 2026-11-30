package dev.cambraia.openherdr.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.layout.height
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.platform.LocalConfiguration
import dev.cambraia.openherdr.data.Drafts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import dev.cambraia.openherdr.data.PaneNode
import dev.cambraia.openherdr.data.Topology
import dev.cambraia.openherdr.protocol.AgentStatus
import dev.cambraia.openherdr.protocol.PaneRead
import dev.cambraia.openherdr.data.BackendKind
import dev.cambraia.openherdr.protocol.Ansi
import dev.cambraia.openherdr.transcript.ChatFeed
import dev.cambraia.openherdr.transcript.QuestionKeys
import dev.cambraia.openherdr.transcript.ChatItem
import dev.cambraia.openherdr.transcript.RemoteFiles
import dev.cambraia.openherdr.transcript.TranscriptLocator
import dev.cambraia.openherdr.voice.Dictation
import dev.cambraia.openherdr.voice.DictationState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keys for answering agent prompts without the on-screen keyboard. */
private val QuickKeys = listOf(
    "Enter" to listOf("enter"), "y" to listOf("y"), "n" to listOf("n"),
    "1" to listOf("1"), "2" to listOf("2"), "3" to listOf("3"),
    "↑" to listOf("up"), "↓" to listOf("down"), "Tab" to listOf("tab"),
    "⇧Tab" to listOf("shift+tab"), "Space" to listOf("space"), "Esc" to listOf("esc"),
)

internal sealed interface ChatState {
    data object Loading : ChatState
    data class Unavailable(val reason: String) : ChatState
    data class Ready(val items: List<ChatItem>, val loaded: LoadedTurn?) : ChatState

    fun update(items: List<ChatItem>, requested: LoadedTurn?): Ready {
        val previous = this as? Ready
        val turn = if (previous != null && previous.items.lastOrNull() == items.lastOrNull()) previous.loaded else requested
        return Ready(items, turn)
    }
}

internal data class LoadedTurn(val pane: String, val turn: Long)

internal fun LoadedTurn?.visibleTurn(openPane: String, current: Long?, resumed: Boolean): Long? =
    this?.turn?.takeIf { resumed && pane == openPane && it == current }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AgentScreen(
    paneId: String,
    node: PaneNode?,
    home: String?,
    revision: Long,
    files: () -> RemoteFiles?,
    backend: BackendKind,
    tuiConnection: Long,
    turn: Long?,
    onSeen: suspend (Long) -> Unit,
    upload: suspend (String, ByteArray) -> String,
    dictation: Dictation,
    drafts: Drafts,
    draftKey: String,
    online: Boolean,
    read: suspend (String) -> PaneRead,
    submit: suspend (String, String) -> Unit,
    sendKeys: suspend (String, List<String>) -> Unit,
    onRename: suspend (String?) -> Unit,
    coreClosePlan: suspend () -> Map<String, String>,
    onClose: suspend (Set<String>) -> Unit,
    onBack: () -> Unit,
) {
    val agent = node?.agent
    val chatCapable = agent?.let(TranscriptLocator::format) != null &&
        (backend != BackendKind.Core || (agent.session != null && files() != null))
    // Keyed on chatCapable too: a shell that becomes an agent opens on its chat.
    var mode by rememberSaveable(paneId, chatCapable) { mutableIntStateOf(if (chatCapable) 0 else 1) }
    val showChat = mode == 0 && chatCapable
    val blocked = agent?.status == AgentStatus.Blocked

    var output by remember { mutableStateOf("") }
    var outputTurn by remember { mutableStateOf<LoadedTurn?>(null) }
    val latestTurn by rememberUpdatedState(turn)
    var chat by remember(paneId, agent?.session) { mutableStateOf<ChatState>(ChatState.Loading) }
    // The draft lives outside the screen: it outlasts navigation, a lost link and the process.
    val draft = drafts[draftKey]
    var expanded by rememberSaveable(paneId) { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var sent by remember { mutableIntStateOf(0) }
    var attaching by remember { mutableStateOf(false) }
    var keysOpen by rememberSaveable { mutableStateOf(false) }
    var confirmInterrupt by remember { mutableStateOf(false) }
    var renaming by remember(online, tuiConnection) { mutableStateOf(false) }
    var closing by remember(online, tuiConnection) { mutableStateOf<Map<String, String>?>(null) }
    var seen by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val voice by dictation.state.collectAsStateWithLifecycle()

    suspend fun reload() {
        if (!online) return
        val requestedTurn = latestTurn
        runCatching { read(paneId) }
            .onSuccess {
                output = it.text.trimEnd()
                outputTurn = requestedTurn?.let { n -> LoadedTurn(it.paneId, n) }
            }
            .onFailure { snackbar.showSnackbar(it.message ?: "Could not read output") }
    }

    fun act(block: suspend () -> Unit) {
        if (!online) return
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        scope.launch {
            runCatching { block() }.onFailure { snackbar.showSnackbar(it.message ?: "Could not send") }
            delay(250)
            reload()
        }
    }

    // A choice answered from a card: never sent twice, and only when the screen shows that question.
    var answered by remember { mutableStateOf<Set<String>>(emptySet()) }
    fun answer(question: ChatItem.Question, index: Int) {
        if (!online || question.key in answered) return
        answered = answered + question.key
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        scope.launch {
            val screen = runCatching { read(paneId).text }.getOrNull()?.let { if (backend.ansi) Ansi.parse(it).text else it }
            val keys = screen?.let { QuestionKeys.choose(question.questions[0], index, it) }
            if (keys == null) {
                answered = answered - question.key
                mode = 1
                snackbar.showSnackbar("The question is not on screen as expected. Answer it here in the terminal.")
                return@launch
            }
            runCatching { sendKeys(paneId, keys) }.onFailure {
                answered = answered - question.key
                snackbar.showSnackbar(it.message ?: "Could not send")
            }
            delay(250)
            reload()
            // The transcript normally marks it answered well before this; if not, let the user retry.
            delay(8_000)
            answered = answered - question.key
        }
    }

    // The draft is cleared only once the server took it, so a dead link never eats a prompt.
    fun send() {
        val text = draft.trim()
        if (!online || text.isEmpty() || sending) return
        sending = true
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        scope.launch {
            val result = runCatching { submit(paneId, text) }
            sending = false
            result.onSuccess {
                if (drafts[draftKey].trim() == text) drafts[draftKey] = ""
                sent++
                expanded = false
                delay(250)
                reload()
            }.onFailure {
                snackbar.showSnackbar(if (it is dev.cambraia.openherdr.protocol.SubmissionUncertain) it.message.orEmpty()
                    else "Could not send. Your draft is saved. ${it.message.orEmpty()}".trim())
            }
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) dictation.start(draftKey) else scope.launch { snackbar.showSnackbar("Microphone permission is needed for dictation") }
    }

    fun onMic() {
        when (voice) {
            DictationState.Unavailable -> scope.launch { snackbar.showSnackbar("Speech model not installed. See Settings → Voice.") }
            DictationState.Idle -> {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (granted) dictation.start(draftKey) else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            else -> Unit
        }
    }

    val exportTake = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)!!.use(dictation::export) }
            }
            snackbar.showSnackbar(if (saved.isSuccess) "Recording saved" else "Could not save the recording: ${saved.exceptionOrNull()?.message}")
        }
    }

    // A long dictation lands in the big editor, ready to be reviewed.
    var transcribing by remember { mutableStateOf(false) }
    LaunchedEffect(voice) {
        if (transcribing && voice == DictationState.Idle && draft.length > 160) expanded = true
        transcribing = voice is DictationState.Transcribing
    }

    // Attachments are copied to the server and referenced by path, which is what an agent can open.
    fun attach(uri: Uri?) {
        if (uri == null || attaching) return
        attaching = true
        scope.launch {
            val path = withContext(Dispatchers.IO) {
                runCatching {
                    val type = context.contentResolver.getType(uri)
                    val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readNBytes(MAX_ATTACHMENT + 1) }
                    if (bytes.size > MAX_ATTACHMENT) error("Larger than ${MAX_ATTACHMENT / 1_000_000} MB")
                    upload("attachment." + (MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "bin"), bytes)
                }
            }
            attaching = false
            path.onSuccess { drafts.append(draftKey, it) }
                .onFailure { snackbar.showSnackbar("Could not attach: ${it.message}") }
        }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::attach)
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent(), ::attach)

    LaunchedEffect(Unit) { dictation.refresh() }
    @Composable fun Acknowledge(loaded: LoadedTurn?) {
        LaunchedEffect(paneId, loaded, turn, online) {
            if (!online || loaded == null) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                withFrameNanos { } // the successful read has entered the visible composition
                val presented = loaded.visibleTurn(paneId, latestTurn, lifecycle.currentState == Lifecycle.State.RESUMED)
                if (presented != null) {
                    try { onSeen(presented) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { snackbar.showSnackbar(e.message ?: "Could not mark seen") }
                }
            }
        }
    }

    // Closed here or on the PC: once the pane has been seen and is gone, leave.
    LaunchedEffect(node == null) {
        if (node != null) seen = true else if (seen) onBack()
    }

    // Terminal output: polled while the terminal is shown, or while a prompt waits for an answer.
    LaunchedEffect(paneId, showChat, blocked, online) {
        if (!online || showChat && !blocked) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                reload()
                delay(1_500)
            }
        }
    }
    LaunchedEffect(revision) { if (!showChat || blocked) reload() }

    // Conversation: located from the session herdr reports, then followed as the file grows.
    val session = agent?.session
    LaunchedEffect(paneId, session, chatCapable, online) {
        if (!chatCapable || !online) return@LaunchedEffect
        if (session == null) {
            chat = ChatState.Unavailable("herdr has not reported this agent's session yet. Install the herdr integration for it, e.g. herdr integration install claude, then restart the agent.")
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // A reconnect brings a new SFTP session; the feed is rebuilt on it and the chat catches up.
            // An agent that has not been spoken to yet has no session file; keep looking for it.
            var remote: RemoteFiles? = null
            var feed: ChatFeed? = null
            var wait = 0
            while (true) {
                val current = files()
                if (current != null && (current !== remote || feed == null) && wait-- <= 0) {
                    val source = withContext(Dispatchers.IO) { runCatching { TranscriptLocator.locate(agent, current) } }
                    if (source.isSuccess) {
                        remote = current
                        feed = source.getOrNull()?.let { ChatFeed(current, it) }
                        if (feed == null) {
                            chat = ChatState.Unavailable("This conversation has no session file on the server yet. It appears with the agent's first message.")
                            wait = 3
                        }
                    }
                }
                feed?.let { live ->
                    val requestedTurn = latestTurn
                    withContext(Dispatchers.IO) { runCatching { live.poll() } }
                        .onSuccess { items ->
                            if (items != null) chat = chat.update(items, requestedTurn?.let { LoadedTurn(paneId, it) })
                        }
                }
                delay(1_200)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Graphite.page)) {
        Column(Modifier.fillMaxSize().imePadding()) {
            PaneHeader(
                node, paneId, home, chatCapable, mode, onMode = { mode = it }, onBack = onBack,
                actions = if (!online) emptyList() else listOfNotNull(
                    MenuAction("Rename pane") { renaming = true }.takeIf { backend.managesLayout },
                    MenuAction("Close pane…", danger = true) {
                        if (backend == BackendKind.Core) scope.launch {
                            try { closing = coreClosePlan() }
                            catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) { snackbar.showSnackbar(e.message ?: "Could not list affected terminals") }
                        } else if (node != null) closing = mapOf(paneId to describePanes(listOf(node), home).single())
                    },
                ),
            )

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = showChat,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "mode",
                ) { chatMode ->
                    if (chatMode) {
                        ChatView(chat, answered, online, onAnswer = ::answer, onOpenTerminal = { mode = 1 }, sent = sent, working = agent?.status == AgentStatus.Working) {
                            if (showChat) Acknowledge(it)
                        }
                    } else {
                        TerminalView(output, backend.ansi) { if (!showChat) Acknowledge(outputTurn) }
                    }
                }
            }

            AnimatedVisibility(
                visible = blocked,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                PromptBanner(
                    online = online,
                    excerpt = if (showChat) output.lines().filter { it.isNotBlank() }.takeLast(10).joinToString("\n") else null,
                    onKeys = { keys -> act { sendKeys(paneId, keys) } },
                )
            }

            Composer(
                draft = draft,
                onDraft = { drafts[draftKey] = it },
                voice = voice,
                placeholder = if (agent != null) "Message the agent" else "Run a command",
                sendOnEnter = agent == null,
                expanded = expanded,
                onExpanded = { expanded = it },
                online = online,
                sending = sending,
                attaching = attaching,
                keysOpen = keysOpen || !showChat,
                canToggleKeys = showChat,
                onToggleKeys = { keysOpen = !keysOpen },
                onKeys = { keys -> act { sendKeys(paneId, keys) } },
                onInterrupt = { confirmInterrupt = true },
                onMic = ::onMic,
                onPause = dictation::pause,
                onResume = dictation::resume,
                onFinish = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    dictation.finish()
                },
                onDiscard = dictation::discard,
                onRetry = dictation::retry,
                onExport = { exportTake.launch("dictation.wav") },
                onPhoto = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onFile = { pickFile.launch("*/*") },
                onPaste = { attach(clipboardImage(context)) },
                onSend = ::send,
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 140.dp))
    }

    if (confirmInterrupt) {
        AlertDialog(
            onDismissRequest = { confirmInterrupt = false },
            title = { Text("Send Ctrl+C?") },
            text = {
                Text(
                    if (agent != null) "This interrupts what the agent is doing and may end its session."
                    else "This interrupts the command running in this pane.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmInterrupt = false
                    act { sendKeys(paneId, listOf("ctrl+c")) }
                }) { Text("Interrupt") }
            },
            dismissButton = { TextButton(onClick = { confirmInterrupt = false }) { Text("Cancel") } },
        )
    }
    if (renaming && node != null) {
        RenameDialog("Rename pane", node.pane.label.orEmpty(), allowEmpty = true, onRename = { onRename(it.ifEmpty { null }) }, onDismiss = { renaming = false })
    }
    val plan = closing
    if (plan != null && node != null) {
        ConfirmCloseDialog(
            "Close pane ${node.title}?", plan.values.toList(),
            if (backend == BackendKind.Core) "All listed terminals will stop. This cannot be undone." else agentWarning(listOf(node)),
            onClose = {
                try { onClose(plan.keys) } catch (e: dev.cambraia.openherdr.data.ClosePlanChanged) {
                    closing = e.affected
                    throw e
                }
            }, onDismiss = { closing = null },
        )
    }
}

@Composable
private fun PaneHeader(
    node: PaneNode?,
    paneId: String,
    home: String?,
    chatCapable: Boolean,
    mode: Int,
    onMode: (Int) -> Unit,
    onBack: () -> Unit,
    actions: List<MenuAction>,
) {
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 4.dp, bottom = 8.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            node?.let { PaneMark(it, size = 40.dp) }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(node?.title ?: paneId, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                node?.detail?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                node?.cwd?.let { CwdLine(Topology.tilde(it, home)) }
            }
            node?.agent?.let { StatusPill(it.status) }
            if (node != null && actions.isNotEmpty()) Overflow("Pane actions", actions)
        }
        if (chatCapable) {
            Segmented(
                options = listOf("Chat", "Terminal"),
                selected = mode,
                onSelect = onMode,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChatView(
    state: ChatState,
    answered: Set<String>,
    online: Boolean,
    onAnswer: (ChatItem.Question, Int) -> Unit,
    onOpenTerminal: () -> Unit,
    sent: Int,
    working: Boolean,
    presented: @Composable (LoadedTurn?) -> Unit,
) {
    when (state) {
        ChatState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
        is ChatState.Unavailable -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(MaterialShapes.Pill.toShape(), "Chat unavailable", state.reason) {
                Button(onClick = onOpenTerminal) { Text("Open terminal") }
            }
        }
        is ChatState.Ready -> {
            val items = state.items
            val list = rememberLazyListState()
            val lastItem = items.lastOrNull()
            if (lastItem != null && lastItem !is ChatItem.User && list.layoutInfo.visibleItemsInfo.any { it.key == lastItem.key }) {
                presented(state.loaded)
            }
            // The chat follows its end until the user scrolls away from it, and again once they come
            // back or send something. Judged when a scroll settles, not when content arrives: the
            // keyboard opening or a long reply would otherwise look like "the user scrolled up".
            var follow by remember { mutableStateOf(true) }
            LaunchedEffect(list) {
                snapshotFlow { list.isScrollInProgress }.collect { scrolling -> if (!scrolling) follow = !list.canScrollForward }
            }
            LaunchedEffect(sent) { follow = true }
            val last = items.lastIndex + if (working) 1 else 0
            // canScrollForward covers content that grows after it is laid out (markdown renders late).
            LaunchedEffect(items, working, follow, list.layoutInfo.viewportSize, list.canScrollForward, sent) {
                if (follow && !list.isScrollInProgress && items.isNotEmpty()) list.scrollToItem(last, Int.MAX_VALUE / 2)
            }
            // Replies that arrive while the chat is open wipe in; the history that was already there does not.
            val history = remember { items.mapTo(HashSet()) { it.key } }
            val revealed = remember { HashSet<String>() }
            val scope = rememberCoroutineScope()
            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(MaterialShapes.Puffy.toShape(), "No messages yet", "Say something to the agent below.")
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items, key = { it.key }, contentType = { it::class }) { item ->
                        when (item) {
                            is ChatItem.User -> UserBubble(item.text)
                            is ChatItem.Assistant -> AssistantText(
                                item.text,
                                if (item.key in history || item.key in revealed) Modifier else Modifier.reveal { revealed += item.key },
                            )
                            is ChatItem.Thought -> ThoughtRow(item.text)
                            is ChatItem.Tool -> ToolCard(item)
                            is ChatItem.Question -> QuestionCard(
                                item,
                                sending = item.key in answered, online = online,
                                onChoose = { onAnswer(item, it) },
                                onOpenTerminal = onOpenTerminal,
                            )
                        }
                    }
                    if (working) item(key = "working", contentType = "working") { WorkingRow() }
                }
                AnimatedVisibility(
                    visible = !follow && list.canScrollForward,
                    enter = fadeIn(), exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = {
                            follow = true
                            scope.launch { list.animateScrollToItem(last) }
                        },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Graphite.highest),
                        modifier = Modifier.size(40.dp),
                    ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Go to the latest message") }
                }
                }
            }
        }
    }
}

/** The agent is busy: its next message has not been written to the session file yet. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WorkingRow() {
    Row(Modifier.padding(start = 4.dp, top = 2.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        LoadingIndicator(Modifier.size(22.dp), color = Graphite.working)
        Text("Working", style = MaterialTheme.typography.bodyMedium, color = Graphite.muted, modifier = Modifier.padding(start = 10.dp))
    }
}

/**
 * Session files hold whole messages, so there is nothing to stream. A new reply is wiped in from
 * the top instead, which reads the same way without pretending the text is still being written.
 */
@Composable
private fun Modifier.reveal(onDone: () -> Unit): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(durationMillis = 900, easing = LinearOutSlowInEasing))
        onDone()
    }
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val edge = progress.value * 1.2f
        if (edge < 1.2f) {
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Black,
                    (edge - 0.2f).coerceIn(0f, 1f) to Color.Black,
                    edge.coerceIn(0f, 1f) to Color.Transparent,
                    1f to Color.Transparent,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(
            color = Graphite.highest,
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            SelectionContainer {
                Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp))
            }
        }
    }
}

@Composable
private fun AssistantText(text: String, modifier: Modifier = Modifier) {
    val type = MaterialTheme.typography
    SelectionContainer {
        Markdown(
            content = text,
            colors = markdownColor(text = Graphite.text, codeBackground = Graphite.raised, inlineCodeBackground = Graphite.high),
            typography = markdownTypography(
                text = type.bodyLarge,
                paragraph = type.bodyLarge,
                h1 = type.titleLarge, h2 = type.titleLarge, h3 = type.titleMedium,
                h4 = type.titleSmall, h5 = type.titleSmall, h6 = type.titleSmall,
                code = type.bodySmall.copy(fontFamily = Mono, fontSize = 12.sp, lineHeight = 17.sp),
                inlineCode = type.bodyLarge.copy(fontFamily = Mono, fontSize = 14.sp),
                bullet = type.bodyLarge, list = type.bodyLarge, ordered = type.bodyLarge,
                quote = type.bodyLarge.copy(color = Graphite.muted),
            ),
            modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun ThoughtRow(text: String) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { open = !open }.padding(horizontal = 4.dp, vertical = 4.dp).animateContentSize(),
    ) {
        Box(Modifier.padding(top = 3.dp).width(2.dp).heightIn(min = 14.dp).background(Graphite.outline, CircleShape))
        Column(Modifier.padding(start = 10.dp)) {
            Text("Thinking", style = MaterialTheme.typography.labelMedium, color = Graphite.faint)
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic,
                color = Graphite.muted,
                maxLines = if (open) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ToolCard(tool: ChatItem.Tool) {
    var open by remember { mutableStateOf(false) }
    val state = when {
        !tool.finished -> "running"
        tool.failed -> "failed"
        else -> "done"
    }
    Panel(
        Modifier.fillMaxWidth().animateContentSize().semantics { contentDescription = "${tool.name} ${tool.detail}, $state" },
        onClick = { if (tool.finished) open = !open },
        shape = MaterialTheme.shapes.medium,
        color = Graphite.surface,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                when {
                    !tool.finished -> LoadingIndicator(Modifier.size(20.dp))
                    tool.failed -> Dot(Graphite.needsYou, 5.dp)
                    else -> Dot(Graphite.done, 5.dp)
                }
            }
            Text(tool.name, style = MaterialTheme.typography.labelLarge, color = Graphite.text, modifier = Modifier.padding(start = 10.dp))
            Text(
                tool.detail,
                fontFamily = Mono, fontSize = 12.sp, color = Graphite.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 10.dp),
            )
        }
        if (open && tool.output != null) {
            Box(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                    .background(Terminal.background, MaterialTheme.shapes.small)
                    .heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(12.dp),
            ) {
                SelectionContainer {
                    Text(tool.output.ifEmpty { "(no output)" }, fontFamily = Mono, fontSize = 12.sp, lineHeight = 17.sp, color = Terminal.foreground)
                }
            }
        }
    }
}

/**
 * An agent's question with its options. A single-choice question is answered by tapping an
 * option; multi-select, free text and Claude's multi-question forms go to the terminal.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun QuestionCard(item: ChatItem.Question, sending: Boolean, online: Boolean, onChoose: (Int) -> Unit, onOpenTerminal: () -> Unit) {
    val pending = !item.finished
    Panel(
        Modifier.fillMaxWidth().animateContentSize().semantics { if (pending) liveRegion = LiveRegionMode.Polite },
        color = if (pending) Graphite.raised else Graphite.surface,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (pending) Graphite.needsYou else if (item.failed) Graphite.faint else Graphite.done, 5.dp)
                Text(
                    when {
                        pending -> "Question for you"
                        item.failed -> "Not answered"
                        else -> "Answered"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Graphite.muted,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            item.questions.forEach { ask ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ask.header?.let { Text(it.uppercase(), style = MaterialTheme.typography.labelSmall, color = Graphite.faint) }
                    Text(ask.question, style = MaterialTheme.typography.titleMedium)
                    ask.details?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.muted) }
                    if (pending && ask.multiSelect) {
                        Text("Pick several", style = MaterialTheme.typography.labelSmall, color = Graphite.faint)
                    }
                    if (pending) {
                        ask.options.forEachIndexed { index, option ->
                            OptionRow(
                                number = index + 1,
                                option = option,
                                enabled = online && item.simple && !sending,
                                onClick = { onChoose(index) },
                            )
                        }
                    }
                }
            }
            if (pending) {
                if (sending) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator(Modifier.size(20.dp))
                        Text("Sending your choice…", style = MaterialTheme.typography.bodySmall, color = Graphite.muted, modifier = Modifier.padding(start = 8.dp))
                    }
                } else {
                    if (!item.simple) {
                        Text(
                            "Answer this one in the terminal: use ↑ ↓, Space to mark and Enter to confirm.",
                            style = MaterialTheme.typography.bodySmall, color = Graphite.muted,
                        )
                    }
                    OutlinedButton(onClick = onOpenTerminal, shapes = ButtonDefaults.shapes()) {
                        Text(if (item.simple) "Other answer in terminal" else "Answer in terminal")
                    }
                }
            } else if (!item.answer.isNullOrBlank()) {
                Text(item.answer, style = MaterialTheme.typography.bodySmall, color = Graphite.muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun OptionRow(number: Int, option: ChatItem.Option, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = Graphite.high,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$number", fontFamily = Mono, fontSize = 13.sp, color = Graphite.faint, modifier = Modifier.width(22.dp))
            Column(Modifier.weight(1f)) {
                Text(option.label, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Graphite.text else Graphite.muted)
                option.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Graphite.muted) }
            }
        }
    }
}

@Composable
private fun TerminalView(output: String, ansi: Boolean, presented: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    if (output.isNotEmpty() && scroll.value == scroll.maxValue) presented()
    LaunchedEffect(output) {
        if (scroll.maxValue - scroll.value < 400) scroll.animateScrollTo(scroll.maxValue)
    }
    Surface(
        color = Terminal.background,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
    ) {
        Box(Modifier.verticalScroll(scroll).padding(16.dp)) { TerminalText(output.ifEmpty { "…" }, ansi = ansi) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PromptBanner(online: Boolean, excerpt: String?, onKeys: (List<String>) -> Unit) {
    Panel(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(Graphite.needsYou, 5.dp)
                Text("Waiting for your answer", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 6.dp))
            }
            if (!excerpt.isNullOrBlank()) {
                Box(
                    Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(max = 180.dp)
                        .background(Terminal.background, MaterialTheme.shapes.small)
                        .verticalScroll(rememberScrollState(), reverseScrolling = true).padding(10.dp),
                ) { TerminalText(excerpt) }
            }
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = online, onClick = { onKeys(listOf("y")) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f)) { Text("y") }
                FilledTonalButton(enabled = online, onClick = { onKeys(listOf("n")) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f)) { Text("n") }
                OutlinedButton(enabled = online, onClick = { onKeys(listOf("enter")) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f)) { Text("Enter") }
            }
        }
    }
}

private const val MAX_ATTACHMENT = 25_000_000

/** The image the user just copied (a screenshot, usually), or null. */
private fun clipboardImage(context: Context): Uri? {
    val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip ?: return null
    if (clip.itemCount == 0 || clip.description?.hasMimeType("image/*") != true) return null
    return clip.getItemAt(0).uri
}

private fun clock(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

/**
 * One card: the prompt on top at full width, its actions underneath. While dictating, the card
 * shows the take instead; the draft underneath is untouched.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Composer(
    draft: String,
    onDraft: (String) -> Unit,
    placeholder: String,
    voice: DictationState,
    sendOnEnter: Boolean,
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    online: Boolean,
    sending: Boolean,
    attaching: Boolean,
    keysOpen: Boolean,
    canToggleKeys: Boolean,
    onToggleKeys: () -> Unit,
    onKeys: (List<String>) -> Unit,
    onInterrupt: () -> Unit,
    onMic: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onDiscard: () -> Unit,
    onRetry: () -> Unit,
    onExport: () -> Unit,
    onPhoto: () -> Unit,
    onFile: () -> Unit,
    onPaste: () -> Unit,
    onSend: () -> Unit,
) {
    val context = LocalContext.current
    Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
        AnimatedVisibility(keysOpen, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QuickKeys.forEach { (label, keys) -> KeyButton(label, enabled = online) { onKeys(keys) } }
                KeyButton("Ctrl+C", enabled = online, danger = true, onClick = onInterrupt)
            }
        }
        AnimatedVisibility(!online, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(
                "Offline, reconnecting. Your draft is kept and can be sent when the link is back.",
                style = MaterialTheme.typography.bodySmall,
                color = Graphite.needsYou,
                modifier = Modifier.padding(horizontal = 24.dp).padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Column(
            Modifier.padding(horizontal = 12.dp).padding(top = 10.dp).fillMaxWidth()
                .background(Graphite.raised, RoundedCornerShape(28.dp))
                .border(1.dp, Graphite.hairline, RoundedCornerShape(28.dp)).animateContentSize(),
        ) {
            when (voice) {
                is DictationState.Recording -> RecordingBar(voice, onPause, onResume, onFinish, onDiscard)
                is DictationState.Transcribing -> TranscribingRow(voice)
                is DictationState.Failed -> FailedTake(voice, onRetry, onExport, onDiscard)
                else -> {
                    TextField(
                        value = draft,
                        onValueChange = onDraft,
                        placeholder = { Text(placeholder) },
                        maxLines = if (expanded) Int.MAX_VALUE else 5,
                        shape = RoundedCornerShape(28.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                        // Prompts are reviewed and may span lines, so Enter sends only in plain terminals.
                        keyboardOptions = KeyboardOptions(
                            imeAction = if (sendOnEnter) ImeAction.Send else ImeAction.Default,
                            capitalization = if (sendOnEnter) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                        ),
                        keyboardActions = KeyboardActions(onSend = { onSend() }),
                        modifier = Modifier.fillMaxWidth()
                            .then(if (expanded) Modifier.height((LocalConfiguration.current.screenHeightDp * 0.36f).dp) else Modifier),
                    )
                    Row(Modifier.padding(start = 4.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (canToggleKeys) {
                            IconButton(onClick = onToggleKeys) {
                                Icon(Glyphs.Keyboard, contentDescription = if (keysOpen) "Hide keys" else "Show keys", tint = if (keysOpen) Graphite.text else Graphite.muted)
                            }
                        }
                        var menu by remember { mutableStateOf(false) }
                        var pasteable by remember { mutableStateOf(false) }
                        Box {
                            IconButton(
                                onClick = {
                                    pasteable = clipboardImage(context) != null
                                    menu = true
                                },
                                enabled = online && !attaching,
                            ) {
                                if (attaching) LoadingIndicator(Modifier.size(22.dp)) else Icon(Icons.Default.Add, contentDescription = "Attach", tint = Graphite.muted)
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = Graphite.high) {
                                if (pasteable) DropdownMenuItem(text = { Text("Paste copied image") }, onClick = { menu = false; onPaste() })
                                DropdownMenuItem(text = { Text("Photo or screenshot") }, onClick = { menu = false; onPhoto() })
                                DropdownMenuItem(text = { Text("File") }, onClick = { menu = false; onFile() })
                            }
                        }
                        IconButton(onClick = { onExpanded(!expanded) }) {
                            Icon(
                                if (expanded) Glyphs.Collapse else Glyphs.Expand,
                                contentDescription = if (expanded) "Smaller editor" else "Bigger editor",
                                tint = Graphite.muted,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        FilledTonalIconButton(
                            onClick = onMic,
                            shapes = IconButtonDefaults.shapes(),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Graphite.highest),
                            modifier = Modifier.size(48.dp),
                        ) { Icon(Glyphs.Mic, contentDescription = "Dictate") }
                        FilledIconButton(
                            onClick = onSend,
                            enabled = draft.isNotBlank() && online && !sending,
                            shapes = IconButtonDefaults.shapes(),
                            modifier = Modifier.padding(start = 8.dp).size(48.dp),
                        ) {
                            if (sending) LoadingIndicator(Modifier.size(22.dp)) else Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                        }
                    }
                }
            }
        }
    }
}

/** A take in progress: how long it is against the limit, and discard, pause or finish. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RecordingBar(voice: DictationState.Recording, onPause: () -> Unit, onResume: () -> Unit, onFinish: () -> Unit, onDiscard: () -> Unit) {
    val left = Dictation.MAX_SECONDS - voice.seconds
    var confirm by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        // A few seconds are not worth a question; a long take is.
        IconButton(onClick = { if (voice.seconds < 10) onDiscard() else confirm = true }) {
            Icon(Icons.Default.Close, contentDescription = "Discard recording", tint = Graphite.muted)
        }
        if (!voice.paused) LevelBars(voice.level)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(
                "${clock(voice.seconds)} / ${clock(Dictation.MAX_SECONDS)}",
                fontFamily = Mono,
                style = MaterialTheme.typography.titleMedium,
                color = if (left <= 60) Graphite.needsYou else Graphite.text,
            )
            Text(
                when {
                    left <= 0 -> "Limit reached"
                    left <= 60 -> "Under a minute left, then it transcribes"
                    voice.paused -> "Paused"
                    else -> "Listening"
                },
                style = MaterialTheme.typography.bodySmall,
                color = Graphite.muted,
            )
        }
        FilledTonalIconButton(
            onClick = if (voice.paused) onResume else onPause,
            enabled = left > 0,
            shapes = IconButtonDefaults.shapes(),
            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Graphite.highest),
            modifier = Modifier.size(48.dp),
        ) {
            Icon(if (voice.paused) Glyphs.Mic else Glyphs.Pause, contentDescription = if (voice.paused) "Resume recording" else "Pause recording")
        }
        FilledIconButton(onClick = onFinish, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(start = 8.dp).size(48.dp)) {
            Icon(Icons.Default.Check, contentDescription = "Finish and transcribe")
        }
    }
    if (confirm) DiscardTakeDialog(voice.seconds, onDiscard) { confirm = false }
}

@Composable
private fun LevelBars(level: Float) {
    val bars = remember { FloatArray(5) }
    for (i in 0 until bars.size - 1) bars[i] = bars[i + 1]
    bars[bars.lastIndex] = (level * 9f).coerceIn(0.08f, 1f)
    Row(Modifier.size(width = 28.dp, height = 24.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        bars.forEach { b -> Box(Modifier.width(3.dp).fillMaxHeight(b).background(Graphite.needsYou, CircleShape)) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TranscribingRow(voice: DictationState.Transcribing) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 18.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LoadingIndicator(Modifier.size(24.dp))
        Text(
            if (voice.total > 1) "Transcribing on device, part ${voice.done + 1} of ${voice.total}" else "Transcribing on device",
            style = MaterialTheme.typography.bodyMedium,
            color = Graphite.muted,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

/** A take that did not become text. Its audio is still there, so every way out keeps or saves it first. */
@Composable
private fun FailedTake(voice: DictationState.Failed, onRetry: () -> Unit, onExport: () -> Unit, onDiscard: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 14.dp, bottom = 10.dp)) {
        Text("Recording not transcribed", style = MaterialTheme.typography.titleSmall)
        Text(
            "${voice.message} The audio (${clock(voice.seconds)}) is kept on this phone.",
            style = MaterialTheme.typography.bodySmall,
            color = Graphite.muted,
            modifier = Modifier.padding(top = 4.dp, end = 6.dp),
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onRetry) { Text("Try again") }
            OutlinedButton(onClick = onExport) { Text("Save audio") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { confirm = true }) { Text("Discard", color = Graphite.needsYou) }
        }
    }
    if (confirm) DiscardTakeDialog(voice.seconds, onDiscard) { confirm = false }
}

@Composable
private fun DiscardTakeDialog(seconds: Int, onDiscard: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Discard this recording?") },
        text = { Text("${clock(seconds)} of audio will be deleted. This cannot be undone.") },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onDiscard()
            }) { Text("Discard", color = Graphite.needsYou) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep") } },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun KeyButton(label: String, enabled: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    FilledTonalButton(
        enabled = enabled,
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        colors = if (danger) {
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        } else {
            ButtonDefaults.filledTonalButtonColors(containerColor = Graphite.high, contentColor = Graphite.text)
        },
        contentPadding = ButtonDefaults.SmallContentPadding,
    ) { Text(label) }
}
