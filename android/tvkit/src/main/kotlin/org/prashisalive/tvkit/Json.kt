package org.prashisalive.tvkit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Readers for loosely typed SSAP payloads (port of the accessors on `JSONValue.swift`):
 * `payload["volumeStatus"]["volume"].intValue`. Every accessor accepts null, so chains never throw.
 */
operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

operator fun JsonElement?.get(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)

val JsonElement?.stringValue: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Integers, whole doubles and numeric strings ("85" is how webOS reports some settings). */
val JsonElement?.intValue: Int?
    get() {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        if (p.isString) return p.content.trim().toIntOrNull()
        p.longOrNull?.let { return it.toInt() }
        val d = p.doubleOrNull ?: return null
        return if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toInt() else null
    }

val JsonElement?.doubleValue: Double?
    get() = (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.doubleOrNull

val JsonElement?.boolValue: Boolean?
    get() = (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.booleanOrNull

val JsonElement?.arrayValue: List<JsonElement>? get() = this as? JsonArray

val JsonElement?.objectValue: Map<String, JsonElement>? get() = this as? JsonObject

val JsonElement?.isNull: Boolean get() = this == null || this is JsonNull

/** Python-style truthiness, used where the backend wrote `bool(value)` or `if value`. */
val JsonElement?.isTruthy: Boolean
    get() = when (this) {
        null, JsonNull -> false
        is JsonArray -> isNotEmpty()
        is JsonObject -> isNotEmpty()
        is JsonPrimitive -> when {
            isString -> content.isNotEmpty()
            booleanOrNull != null -> booleanOrNull!!
            else -> (doubleOrNull ?: 0.0) != 0.0
        }
    }

/** The value as display text, the way Python's `str()` would show it. */
val JsonElement?.displayText: String?
    get() = when (this) {
        null, JsonNull -> null
        is JsonPrimitive -> when {
            isString -> content
            booleanOrNull != null -> if (booleanOrNull!!) "True" else "False"
            longOrNull != null -> longOrNull.toString()
            else -> {
                val d = doubleOrNull
                if (d != null && d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else content
            }
        }
        else -> TVJson.encode(this)
    }

object TVJson {
    private val plain = Json { encodeDefaults = true }

    fun encode(value: JsonElement): String = plain.encodeToString(JsonElement.serializer(), value)

    /** Keys sorted at every level, for stable diagnostics and golden tests. */
    fun encodeSorted(value: JsonElement): String = encode(sorted(value))

    fun decode(text: String): JsonElement = plain.parseToJsonElement(text)

    fun decodeOrNull(text: String): JsonElement? = try {
        decode(text)
    } catch (_: Exception) {
        null
    }

    private fun sorted(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.entries.sortedBy { it.key }.associate { it.key to sorted(it.value) })
        is JsonArray -> JsonArray(value.map(::sorted))
        else -> value
    }
}

/** Small builders so payloads read like the Swift literals: `obj("volume" to 10)`. */
fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { it.first to json(it.second) })

fun arr(vararg items: Any?): JsonArray = JsonArray(items.map(::json))

fun json(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to json(it.value) })
    is Iterable<*> -> JsonArray(value.map(::json))
    is Array<*> -> JsonArray(value.map(::json))
    else -> error("Not a JSON value: $value")
}
