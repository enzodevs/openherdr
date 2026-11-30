package dev.cambraia.openherdr.data

import kotlinx.serialization.json.*

/** Check desktop presentation fields in place. Mod props and extension fields remain arbitrary JSON. */
internal object DesktopNodeFields {
    private fun string(v: JsonElement) = v is JsonPrimitive && v.isString
    private fun number(v: JsonElement) = v is JsonPrimitive && !v.isString && v.floatOrNull?.isFinite() == true
    private fun bool(v: JsonElement) = v == JsonPrimitive(true) || v == JsonPrimitive(false)
    private fun tuple(v: JsonElement, n: Int, valid: (JsonElement) -> Boolean) =
        v is JsonArray && v.size == n && v.all(valid)

    private fun JsonObject.checkFields(vararg keys: String, valid: (JsonElement) -> Boolean) {
        for (key in keys) get(key)?.let { require(it == JsonNull || valid(it)) { "Invalid desktop field $key" } }
    }
    private fun JsonObject.required(key: String, valid: (JsonElement) -> Boolean) =
        require(get(key)?.let(valid) == true) { "Invalid desktop field $key" }

    private fun line(v: JsonElement): Boolean {
        if (v !is JsonObject) return false
        if ("width" in v) v.required("width", ::number)
        if ("color" in v) v.required("color", ::string)
        return true
    }

    private fun background(v: JsonElement): Boolean {
        if (string(v)) return true
        if (v !is JsonObject) return false
        if ("gradient" in v) {
            v.required("gradient") { tuple(it, 2, ::string) }
            if ("angle" in v) v.required("angle", ::number)
        } else {
            v.required("image", ::string)
            if ("fit" in v) v.required("fit") { it in listOf(JsonPrimitive("contain"), JsonPrimitive("cover")) }
        }
        return true
    }

    private fun corners(v: JsonElement): Boolean {
        if (v !is JsonObject) return false
        v.required("outside", ::string)
        v.required("radii") { tuple(it, 4) { r -> number(r) && r.jsonPrimitive.float >= 0 } }
        return true
    }

    private fun header(v: JsonElement): Boolean {
        if (v !is JsonObject) return false
        v.required("content") { string(it) || it is JsonObject && it["mod"]?.let(::string) == true }
        v.checkFields("position", "reveal", valid = ::string)
        v.checkFields("height", valid = ::number)
        if ("program_background" in v) v.required("program_background", ::bool)
        return true
    }

    fun pane(v: JsonElement): Boolean {
        if (v !is JsonObject) return false
        v.checkFields("header", valid = ::header)
        v.checkFields("background", valid = ::background)
        v.checkFields("shadow", valid = ::string)
        v.checkFields("border", "focus", valid = ::line)
        v.checkFields("focus_lone", valid = ::bool)
        v.checkFields("veil", "radius", "gap", valid = ::number)
        v.checkFields("corners", valid = ::corners)
        if ("lone" in v) v.required("lone", ::bool)
        return true
    }

    private val optionKey = Regex("[a-z_][a-z0-9_]*")

    private fun options(value: JsonElement) {
        for ((key, entry) in value.jsonObject) {
            require(optionKey.matches(key) && key != "__proto__") { "Invalid desktop option key" }
            val option = entry.jsonObject
            option.required("kind", ::string)
            val kind = option.getValue("kind").jsonPrimitive.content
            if (kind !in setOf("switch", "choice")) continue // desktop retains unknown kinds as opaque JSON
            option.required("label") { string(it) && it.jsonPrimitive.content.isNotBlank() }
            option.checkFields("description", valid = ::string)
            if (kind == "switch") option.required("default", ::bool)
            else {
                val choices = option.getValue("choices").jsonArray.map { choice ->
                    for (field in listOf("label", "value"))
                        choice.jsonObject.required(field) { string(it) && it.jsonPrimitive.content.isNotBlank() }
                    choice.jsonObject.getValue("value")
                }
                require(choices.size in 2..6 && choices.distinct() == choices && option["default"] in choices) {
                    "Invalid desktop option choices"
                }
            }
            // These project edits onto other nodes. A complete decoder must validate every target path.
            require("set" !in option) { "Desktop option projections are unsupported for editing" }
        }
    }

    fun node(node: JsonObject, root: Boolean) = with(node) {
        checkFields("active", "shadow", "font", "ui_font", "preview", "terminal_menu", "toast", valid = ::string)
        checkFields("min", "max", "radius", "gap", "font_size", "terminal_line_height", "terminal_cell_width",
            "terminal_scroll_speed", "terminal_opacity", valid = ::number)
        checkFields("font_weight", "font_weight_bold") { number(it) && it.jsonPrimitive.intOrNull in 0..65535 }
        checkFields("movable", "closable", "resizable", valid = ::bool)
        for (k in listOf("window_drag", "window_blur")) if (k in node) required(k, ::bool)
        checkFields("traffic_lights", "terminal_padding") { tuple(it, 2, ::number) }
        checkFields("padding") { number(it) || tuple(it, 2, ::number) }
        checkFields("size") { it is JsonObject && (it["px"]?.let(::number) == true || it["weight"]?.let(::number) == true) }
        checkFields("titlebar") { it in listOf(JsonPrimitive("none"), JsonPrimitive("system")) }
        checkFields("cloned_from") { it is JsonObject && it["name"]?.let(::string) == true && it["version"]?.let(::string) == true }
        checkFields("theme") { string(it) || it is JsonObject && it["light"]?.let(::string) == true && it["dark"]?.let(::string) == true }
        checkFields("colors") { it is JsonObject && it.values.all(::string) }
        if ("link_handlers" in node) required("link_handlers") { it is JsonArray && it.all(::string) }
        checkFields("background", valid = ::background)
        checkFields("border", valid = ::line)
        checkFields("divider") { value ->
            if (!line(value)) return@checkFields false
            value.jsonObject.checkFields("hover", "active", valid = ::string)
            true
        }
        checkFields("focus") {
            if (it !is JsonObject) return@checkFields false
            it.checkFields("border", valid = ::line)
            it.checkFields("background", valid = ::string)
            true
        }
        checkFields("corners") { node["type"] != JsonPrimitive("block") && corners(it) }
        checkFields("header", valid = ::header)
        node["options"]?.let {
            require(root) { "Desktop options belong on the root node" }
            options(it)
        }
    }

    fun floating(node: JsonObject) = node.checkFields("peek", valid = ::number)
}
