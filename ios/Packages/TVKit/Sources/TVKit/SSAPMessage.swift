/// Messages on the main SSAP socket.
public enum SSAPMessage {
    /// `{"id": "req_1", "type": "request", "uri": "ssap://audio/getVolume", "payload": {...}}`.
    /// The payload key is left out when there is none, as the backend does.
    public static func request(id: String, uri: String, payload: JSONValue?) -> JSONValue {
        envelope(id: id, type: "request", uri: uri, payload: payload)
    }

    public static func subscribe(id: String, uri: String, payload: JSONValue?) -> JSONValue {
        envelope(id: id, type: "subscribe", uri: uri, payload: payload)
    }

    static func envelope(id: String, type: String, uri: String, payload: JSONValue?) -> JSONValue {
        var message: [String: JSONValue] = [
            "id": .string(id),
            "type": .string(type),
            "uri": .string("ssap://" + uri),
        ]
        if let payload { message["payload"] = payload }
        return .object(message)
    }
}

/// A message from the TV, parsed just enough to route it.
public struct SSAPIncoming: Sendable, Equatable {
    public let id: String?
    public let type: String?
    public let payload: JSONValue
    public let error: String?

    public init(_ json: JSONValue) {
        id = json["id"]?.stringValue
        type = json["type"]?.stringValue
        payload = json["payload"] ?? .object([:])
        error = json["error"]?.displayText
    }

    /// Why the TV refused, or nil when it didn't (`type: error`, or `returnValue: false` in the payload).
    public var failure: String? {
        if type == "error" { return error ?? "TV returned an error" }
        if payload["returnValue"]?.boolValue == false {
            return payload["errorText"]?.displayText ?? "TV returned an error"
        }
        return nil
    }
}
