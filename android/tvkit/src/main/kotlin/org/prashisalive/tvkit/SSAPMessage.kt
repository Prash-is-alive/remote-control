package org.prashisalive.tvkit

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Messages on the main SSAP socket (port of `SSAPMessage.swift`). */
object SSAPMessage {
    /** `{"id": "req_1", "type": "request", "uri": "ssap://audio/getVolume", "payload": {...}}`; no payload key when null. */
    fun request(id: String, uri: String, payload: JsonElement?): JsonObject = envelope(id, "request", uri, payload)

    fun subscribe(id: String, uri: String, payload: JsonElement?): JsonObject = envelope(id, "subscribe", uri, payload)

    private fun envelope(id: String, type: String, uri: String, payload: JsonElement?): JsonObject {
        val message = linkedMapOf<String, Any?>("id" to id, "type" to type, "uri" to "ssap://$uri")
        if (payload != null) message["payload"] = payload
        return json(message) as JsonObject
    }
}

/** A message from the TV, parsed just enough to route it. */
data class SSAPIncoming(
    val id: String?,
    val type: String?,
    val payload: JsonElement,
    val error: String?,
) {
    constructor(json: JsonElement) : this(
        id = json["id"].stringValue,
        type = json["type"].stringValue,
        payload = json["payload"] ?: JsonObject(emptyMap()),
        error = json["error"].displayText,
    )

    /** Why the TV refused, or null when it didn't (`type: error`, or `returnValue: false` in the payload). */
    val failure: String?
        get() {
            if (type == "error") return error ?: "TV returned an error"
            if (payload["returnValue"].boolValue == false) return payload["errorText"].displayText ?: "TV returned an error"
            return null
        }
}
