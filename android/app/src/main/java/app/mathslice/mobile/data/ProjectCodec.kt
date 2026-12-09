package app.mathslice.mobile.data

import app.mathslice.mobile.core.model.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON codec for the project manifest (schema 1). Unknown but optional fields are tolerated so a
 * newer backup still opens; every decoded page is validated before it is trusted.
 */
object ProjectCodec {
    const val SCHEMA = 1

    fun bounds(value: Bounds) = JSONObject().put("left", value.left).put("top", value.top).put("right", value.right).put("bottom", value.bottom)

    fun bounds(value: JSONObject) = Bounds(
        value.getDouble("left").toFloat(), value.getDouble("top").toFloat(),
        value.getDouble("right").toFloat(), value.getDouble("bottom").toFloat()
    )

    fun encode(page: Page): JSONObject = JSONObject().apply {
        put("id", page.id); put("name", page.name); put("width", page.width); put("height", page.height)
        put("fingerprint", page.fingerprint); put("createdAt", page.createdAt); put("revision", page.revision)
        put("trashedAt", page.trashedAt ?: JSONObject.NULL); put("sourceUri", page.sourceUri ?: JSONObject.NULL)
        put("mediaUri", page.mediaUri ?: JSONObject.NULL); put("sourceTrashed", page.sourceTrashed)
        if (page.shared) put("shared", true)
        if (page.mediaUriVerified) put("mediaUriVerified", true)
        page.grayscale?.let { put("grayscale", it) }
        put("edit", JSONObject().apply {
            fun cuts(lines: List<Cut>) = JSONArray().apply { lines.forEach { put(JSONObject().put("id", it.id).put("position", it.position)) } }
            put("rows", cuts(page.edit.rows)); put("cols", cuts(page.edit.cols))
            put("excluded", JSONArray(page.edit.excluded.toList()))
            put("crop", bounds(page.edit.crop)); put("mode", page.edit.mode.name)
            put("rotation", page.edit.rotation.name)
            put("boxes", JSONArray().apply { page.edit.boxes.forEach { put(JSONObject().put("id", it.id).put("bounds", bounds(it.bounds)).put("excluded", it.excluded)) } })
        })
        put("exportRevision", page.exportRevision)
        put("exports", JSONArray().apply {
            page.exports.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("uri", it.uri ?: JSONObject.NULL).put("error", it.error ?: JSONObject.NULL)) }
        })
    }

    fun decode(value: JSONObject): Page {
        fun nullable(key: String) = if (value.isNull(key)) null else value.getString(key)
        val edit = value.getJSONObject("edit")
        fun cuts(key: String): List<Cut> = edit.getJSONArray(key).let { array ->
            // Edits saved before the rotation fix may hold descending cuts; sort so they still load.
            (0 until array.length()).map { i -> array.getJSONObject(i).let { Cut(it.getString("id"), it.getDouble("position").toFloat()) } }.sortedBy { it.position }
        }
        val boxes = edit.optJSONArray("boxes") ?: JSONArray()
        val excluded = edit.getJSONArray("excluded")
        val exports = value.optJSONArray("exports") ?: JSONArray()
        val id = value.getString("id")
        require(id.matches(Regex("[a-zA-Z0-9-]{1,80}"))) { "项目标识无效" }
        return Page(
            id = id, name = value.getString("name"), width = value.getInt("width"), height = value.getInt("height"),
            fingerprint = value.getString("fingerprint"), createdAt = value.getLong("createdAt"), revision = value.getLong("revision"),
            trashedAt = if (value.isNull("trashedAt")) null else value.getLong("trashedAt"),
            sourceUri = nullable("sourceUri"), mediaUri = nullable("mediaUri"), sourceTrashed = value.optBoolean("sourceTrashed"),
            shared = value.optBoolean("shared"),
            mediaUriVerified = value.optBoolean("mediaUriVerified"),
            grayscale = if (value.has("grayscale")) value.getBoolean("grayscale") else null,
            edit = Edit(
                rows = cuts("rows"), cols = cuts("cols"),
                excluded = (0 until excluded.length()).map { excluded.getString(it) }.toSet(),
                crop = edit.optJSONObject("crop")?.let(::bounds) ?: Bounds(),
                mode = EditMode.valueOf(edit.optString("mode", "GRID")),
                rotation = Rotation.ofName(edit.optString("rotation", Rotation.NONE.name)),
                boxes = (0 until boxes.length()).map { i ->
                    boxes.getJSONObject(i).let { Extraction(it.getString("id"), bounds(it.getJSONObject("bounds")), it.optBoolean("excluded")) }
                }
            ),
            exportRevision = value.optLong("exportRevision", -1),
            exports = (0 until exports.length()).map { i ->
                exports.getJSONObject(i).let { ExportEntry(it.getString("id"), it.getString("name"), if (it.isNull("uri")) null else it.getString("uri"), if (it.isNull("error")) null else it.getString("error")) }
            }
        ).also(Geometry::validate)
    }
}
