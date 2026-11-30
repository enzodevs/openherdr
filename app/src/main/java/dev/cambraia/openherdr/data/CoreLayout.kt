package dev.cambraia.openherdr.data

import kotlinx.serialization.json.*

/** A lossless machine document. Edits copy only the objects on the path to the new group. */
internal class CoreLayout(value: JsonObject?) {
    val document = value ?: buildJsonObject { put("spaces", JsonArray(emptyList())) }
    val spaces = document.arrayOrEmpty("spaces").map { it.jsonObject }
    private val tabSpaces = mutableMapOf<String, String>()
    private val terminalTabs = mutableMapOf<String, MutableSet<String>>()

    init {
        val spaceIds = mutableSetOf<String>()
        for (space in spaces) {
            val id = space.id()
            require(spaceIds.add(id)) { "Duplicate space ID $id" }
            space.text("name")
            space.text("folder")
            for (entry in space.arrayOrEmpty("tabs")) {
                val tab = entry.jsonObject
                val tabId = tab.id()
                require(tabSpaces.put(tabId, id) == null) { "Duplicate tab ID $tabId" }
                tab.text("name")
                tab["root"]?.let { visit(tabId, it.jsonObject, root = true) }
            }
        }
    }

    private fun content(tab: String, obj: JsonObject) {
        val kind = listOf("terminal", "mod", "tab", "context", "agent").singleOrNull { it in obj }
        require(kind != null) { "Unrecognized desktop block content" }
        val ref = obj.text(kind)
        require(ref != null) { "Missing $kind" }
        if (kind in setOf("tab", "context")) obj["pane"]?.let { require(it == JsonNull || DesktopNodeFields.pane(it)) { "Invalid desktop pane frame" } }
        if (kind == "terminal") terminalTabs.getOrPut(ref) { mutableSetOf() }.add(tab)
    }

    private fun visit(tab: String, node: JsonObject, root: Boolean = false) {
        DesktopNodeFields.node(node, root)
        node.text("id")
        if (node["title"] != JsonNull) node.text("title")
        node.flag("hidden")
        when (node.text("type")) {
            "block" -> content(tab, node.getValue("content").jsonObject)
            "row", "column", "stack" -> node.array("children").forEach { visit(tab, it.jsonObject) }
            else -> error("Unrecognized desktop node type")
        }
        if ("floating" in node) for (entry in node.array("floating")) {
            val float = entry.jsonObject
            DesktopNodeFields.floating(float)
            float.id()
            float.flag("hidden")
            require(float.text("edge") in setOf(null, "top", "bottom", "left", "right")) { "Invalid floating edge" }
            require(float.text("align") in setOf(null, "start", "center", "end")) { "Invalid floating alignment" }
            content(tab, float.getValue("content").jsonObject)
        }
    }

    fun space(id: String) = spaces.singleOrNull { it.id() == id }
    fun contains(target: ShellTarget) = tabSpaces[target.tab] == target.space

    /** The window may already have adopted this terminal or someone may have renamed or moved it. */
    fun place(target: ShellTarget, newSpace: Boolean, label: String, folder: String, paneId: String, address: String): JsonObject {
        val terminal = target.machine?.let { address.removePrefix("$it/") } ?: address
        val owners = terminalTabs[terminal].orEmpty()
        val existing = space(target.space)
        require(existing != null || newSpace) { "Space is no longer available" }
        val tabOwner = tabSpaces[target.tab]
        require(tabOwner == null || (tabOwner == target.space && owners == setOf(target.tab))) { "Created tab changed on the desktop" }
        require(owners.isEmpty() || owners == setOf(target.tab)) { "Created terminal was moved on the desktop" }

        require(!newSpace || existing == null || tabOwner == target.space) { "Created space changed on the desktop" }

        val tabs = existing?.arrayOrEmpty("tabs").orEmpty()
        val adopted = tabs.map { it.jsonObject }.singleOrNull { it.id() == target.tab }
        val tabName = if (newSpace) "" else label
        val tab = adopted?.namedIfEmpty(tabName) ?: buildJsonObject {
            put("id", target.tab)
            put("name", tabName)
            putJsonObject("root") {
                put("id", target.tab)
                put("type", "row")
                putJsonArray("children") {
                    add(buildJsonObject {
                        put("id", paneId)
                        put("type", "block")
                        putJsonObject("content") { put("terminal", terminal) }
                    })
                }
            }
        }
        val base = existing ?: buildJsonObject {
            put("id", target.space)
            put("name", "")
            put("folder", folder)
        }
        val named = if (newSpace) base.namedIfEmpty(label) else base
        val updated = JsonObject(named + ("tabs" to tabs.replaceOrAppend(adopted, tab)))
        return JsonObject(document + ("spaces" to spaces.replaceOrAppend(existing, updated)))
    }

    companion object {
        fun decode(value: JsonObject?) = try {
            CoreLayout(value)
        } catch (e: Exception) {
            throw IllegalArgumentException("Cannot decode herdr-app layout: ${e.message}", e)
        }
    }
}

private fun List<JsonElement>.replaceOrAppend(old: JsonObject?, new: JsonObject) =
    JsonArray(if (old == null) this + new else map { if (it == old) new else it })

private fun JsonObject.namedIfEmpty(name: String) =
    if (name.isNotEmpty() && text("name").isNullOrEmpty()) JsonObject(this + ("name" to JsonPrimitive(name))) else this

private fun JsonObject.id() = requireNotNull(text("id")?.takeIf { it.isNotBlank() }) { "Missing desktop ID" }
private fun JsonObject.array(key: String) = requireNotNull(this[key] as? JsonArray) { "Expected array for $key" }
private fun JsonObject.arrayOrEmpty(key: String) = if (key in this) array(key) else JsonArray(emptyList())
private fun JsonObject.text(key: String) = get(key)?.let {
    require(it is JsonPrimitive && it.isString) { "Expected string for $key" }
    it.content
}
private fun JsonObject.flag(key: String) {
    require(key !in this || this[key] == JsonPrimitive(true) || this[key] == JsonPrimitive(false)) { "Expected boolean for $key" }
}
