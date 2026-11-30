package dev.cambraia.openherdr.data

import dev.cambraia.openherdr.protocol.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@kotlinx.serialization.Serializable
data class ShellTarget(val machine: String?, val space: String, val tab: String)

class ClosePlanChanged(val affected: Map<String, String>) :
    java.io.IOException("The affected terminals changed. Review the list and confirm again.")

// Core needs a launch alias for direct recovery. A phone-generated alias is not a pane caption.
private fun JsonObject.displayName(): String? {
    val request = (get("labels") as? JsonObject)?.string("openherdr.create")
    return string("name")?.takeUnless { it == request?.replace("-", "") }
}

internal fun affectedTerminals(address: String, records: List<JsonObject>): Map<String, String> {
    val live = records.filter { it.string("state") == "live" }.associateBy { requireNotNull(it.string("address")) }
    require(address in live) { "Terminal is no longer running" }
    val children = live.values.filter { it["die_with_parent"] == JsonPrimitive(true) }.groupBy { child ->
        val parent = child.string("parent")
        val machine = child.string("address")!!.substringBeforeLast('/', "")
        if (machine.isNotEmpty() && parent != null && '/' !in parent) "$machine/$parent" else parent
    }
    val affected = linkedMapOf<String, String>()
    val pending = ArrayDeque(listOf(address))
    while (pending.isNotEmpty()) {
        val id = pending.removeFirst()
        if (id in affected) continue
        val record = live.getValue(id)
        val foreground = record["foreground"] as? JsonObject
        affected[id] = listOfNotNull(id, record.displayName(), record.string("title"),
            foreground?.string("name"), record.string("cwd")).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        children[id].orEmpty().forEach { pending.add(it.string("address")!!) }
    }
    return affected
}

internal class CoreBackend(override val id: BackendId, val client: CoreClient) : TerminalBackend {
    private val topology = CoreTopology()
    override suspend fun snapshot(): Snapshot {
        val list = client.list()
        val machines = list.objects("machines").filter { it.string("state") == "connected" }.mapNotNull { it.string("name") }
        val warnings = mutableListOf<String>()
        val docs = (listOf(null) + machines).associateWith { machine ->
            try {
                client.layout(machine) ?: JsonObject(emptyMap())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                warnings += "Layout on ${machine ?: "core"}: ${e.message}"
                null
            }
        }
        val snapshot = topology.join(list.objects("terminals"), docs, warnings)
        return snapshot.copy(
            coreCanCreateSpace = client.canStartShell && snapshot.coreCanCreateSpace,
            spaceTargets = if (client.canStartShell) snapshot.spaceTargets else emptyMap(),
            shellTargets = if (client.canStartShell) snapshot.shellTargets else emptyMap(),
        )
    }
    override fun events(agents: Set<String>) = client.events()
    override suspend fun read(address: String, lines: Int) = client.read(address, lines)
    override suspend fun submit(address: String, text: String) = client.submit(address, text)
    override suspend fun keys(address: String, keys: List<String>) = client.keys(address, keys)
    suspend fun closePlan(address: String) = affectedTerminals(address, client.list().objects("terminals"))

    override suspend fun closePane(address: String, confirmed: Set<String>) {
        val latest = closePlan(address)
        if (latest.keys != confirmed) throw ClosePlanChanged(latest)
        client.kill(address)
    }

    suspend fun markSeen(address: String, visibleTurn: Long) {
        val t = client.get(address)
        val turn = t.string("turn")?.toLongOrNull() ?: return
        val seen = (t["labels"] as? JsonObject)?.string("herdr.seen")?.toLongOrNull()
        if (turn == visibleTurn && t["status"] is JsonObject && (seen == null || turn > seen))
            client.label(address, "herdr.seen", turn.toString())
    }
}

/** Machine-local desktop layout and the core's independent, authoritative live-terminal list. */
internal class CoreTopology {
    private data class Place(val space: String, val tab: String, val title: String?)
    private data class Attention(val word: String?, val turn: Long, val unseen: Boolean)
    private val previous = mutableMapOf<String, Attention>()

    private class Layout {
        val spaces = mutableListOf<Workspace>()
        val tabs = mutableListOf<TabInfo>()
        val spaceTargets = mutableMapOf<String, SpaceTarget>()
        val targets = mutableMapOf<String, ShellTarget>()
        val places = mutableMapOf<String, Place>()
    }

    private fun decodeLayout(machine: String?, document: JsonObject, offset: Int) = Layout().apply {
        val spaceIds = mutableSetOf<String>()
        for (space in document["spaces"]?.jsonArray.orEmpty().map { it.jsonObject }) {
            val spaceId = requireNotNull(space.string("id")) { "Missing space ID" }
            require(spaceIds.add(spaceId)) { "Duplicate space ID $spaceId" }
            val key = "${escapeId(machine.orEmpty())}/${escapeId(spaceId)}"
            spaceTargets[key] = SpaceTarget(machine, spaceId)
            val name = space.string("name")?.ifBlank { null }
                ?: space.string("folder")?.substringAfterLast('/')?.ifBlank { null }
                ?: spaceId
            spaces += Workspace(key, offset + spaces.size + 1, listOfNotNull(machine, name).joinToString(" / "))
            for ((index, tab) in space["tabs"]?.jsonArray.orEmpty().map { it.jsonObject }.withIndex()) {
                val tabId = requireNotNull(tab.string("id")) { "Missing tab ID" }
                val tabKey = "$key/${escapeId(tabId)}"
                require(tabKey !in targets) { "Duplicate tab ID $tabId in space $spaceId" }
                tabs += TabInfo(tabKey, key, index + 1, tab.string("name").orEmpty())
                targets[tabKey] = ShellTarget(machine, spaceId, tabId)
                fun visit(node: JsonObject) {
                    val terminal = (node["content"] as? JsonObject)?.string("terminal")
                    if (terminal != null) {
                        val address = machine?.let { "$it/$terminal" } ?: terminal
                        places.putIfAbsent(address, Place(key, tabKey, node.string("title")))
                    }
                    node["children"]?.jsonArray?.forEach { visit(it.jsonObject) }
                    node["floating"]?.jsonArray?.forEach { visit(it.jsonObject) }
                }
                tab["root"]?.takeUnless { it == JsonNull }?.jsonObject?.let(::visit)
            }
        }
    }

    fun join(records: List<JsonObject>, documents: Map<String?, JsonObject?>, issues: List<String> = emptyList()): Snapshot {
        val warnings = issues.toMutableList()
        val spaces = mutableListOf<Workspace>()
        val tabs = mutableListOf<TabInfo>()
        val targets = mutableMapOf<String, ShellTarget>()
        val places = mutableMapOf<String, Place>()
        val spaceTargets = mutableMapOf<String, SpaceTarget>()
        var canCreateSpace = false
        for ((machine, doc) in documents) {
            if (doc == null) continue
            val layout = try {
                decodeLayout(machine, doc, spaces.size)
            } catch (e: Exception) {
                warnings += "Layout on ${machine ?: "core"}: ${e.message}"
                continue
            }
            spaces += layout.spaces
            tabs += layout.tabs
            targets += layout.targets
            if (machine == null) canCreateSpace = true
            spaceTargets += layout.spaceTargets
            places += layout.places
        }
        val panes = mutableListOf<Pane>()
        val agents = mutableListOf<Agent>()
        val commands = mutableMapOf<String, String?>()
        val turns = mutableMapOf<String, Long>()
        val live = records.filter { it.string("state") == "live" }.associateBy { it.string("address") }
        for (address in places.keys + live.keys.filterNotNull()) {
            val record = live[address] ?: continue
            val place = places[address] ?: Place("unplaced", "unplaced", null)
            val labels = record["labels"] as? JsonObject
            val report = record["status"] as? JsonObject
            val fg = record["foreground"] as? JsonObject
            val sessionKind = labels?.string("openherdr.session.kind")?.takeIf { it in setOf("claude", "codex", "pi") }
            val session = sessionKind?.let { kind ->
                labels.string("openherdr.session.value")?.takeIf { it.isNotBlank() }?.let {
                    AgentSessionRef(kind, if (it.startsWith('/') || kind == "pi") "path" else "id", it)
                }
            }
            val argv = ((fg?.get("argv") ?: record["argv"]) as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.content }
            val program = fg?.string("name") ?: argv.firstOrNull()?.substringAfterLast('/')
            val shellPrompt = program in setOf("sh", "bash", "zsh", "fish", "dash", "ksh") &&
                argv.drop(1).all { it == "-i" || it == "-l" || it == "-il" || it == "-li" }
            val app = report?.string("app")?.takeIf { it.isNotBlank() } ?: session?.agent
                ?: program?.takeIf { it in setOf("claude", "codex", "pi") } ?: report?.let { program ?: "Agent" }
            val word = report?.string("state")
            val turn = record.string("turn")?.toLongOrNull() ?: 0
            val status = status(address, word, turn, labels?.string("herdr.seen")?.toLongOrNull()?.takeIf { it >= 0 })
            val title = record.string("title")?.ifBlank { null }
            val pane = Pane(address, place.space, place.tab, app, status, place.title ?: record.displayName(), title,
                record.string("cwd"), fg?.string("cwd"))
            panes += pane
            if (app != null) {
                agents += Agent(address, place.space, place.tab, address, status, app, name = pane.label,
                    title = report?.string("title"), terminalTitle = title, cwd = pane.cwd, foregroundCwd = pane.foregroundCwd,
                    stateChangeSeq = record.string("status_ms")?.toLongOrNull() ?: 0, session = session)
                if (word != null) turns[address] = turn
            } else {
                commands[address] = if (shellPrompt || record.string("reason") != null) null
                    else argv.joinToString(" ").ifBlank { program.orEmpty() }.ifBlank { null }
            }
        }
        previous.keys.retainAll(panes.mapTo(mutableSetOf()) { it.id })
        if (panes.any { it.workspaceId == "unplaced" }) {
            spaces += Workspace("unplaced", spaces.size + 1, "Unplaced terminals")
            tabs += TabInfo("unplaced", "unplaced", 1, "Terminals")
        }
        return Snapshot(agents, spaces, tabs, panes, commands, shellTargets = targets, spaceTargets = spaceTargets, coreCanCreateSpace = canCreateSpace, turns = turns, warnings = warnings)
    }

    private fun status(address: String, word: String?, turn: Long, seen: Long?): AgentStatus {
        val last = previous[address]
        val busy = word == "working" || word == "blocked"
        val unseen = when {
            seen != null -> turn > seen
            busy || last == null -> false
            last.word in setOf("working", "blocked") || turn > last.turn -> true
            else -> last.unseen
        }
        previous[address] = Attention(word, turn, unseen)
        return when (word) {
            null -> AgentStatus.Unknown
            "blocked", "error" -> AgentStatus.Blocked
            "working" -> AgentStatus.Working
            else -> if (unseen) AgentStatus.Done else AgentStatus.Idle
        }
    }
}
