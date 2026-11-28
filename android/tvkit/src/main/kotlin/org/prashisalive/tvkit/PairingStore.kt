package org.prashisalive.tvkit

import java.util.concurrent.ConcurrentHashMap

/**
 * Where the pairing key and the pinned certificate fingerprint live, per TV host (port of `PairingStore.swift`).
 * The app's implementation encrypts both with an Android Keystore key.
 */
interface PairingStore {
    fun clientKey(host: String): String?
    fun setClientKey(key: String?, host: String)
    fun certificatePin(host: String): String?
    fun setCertificatePin(pin: String?, host: String)
}

/** In-memory storage for tests and the demo TV. */
class InMemoryPairingStore(clientKeys: Map<String, String> = emptyMap()) : PairingStore {
    private val values = ConcurrentHashMap<String, String>()

    init {
        clientKeys.forEach { (host, key) -> values["key:$host"] = key }
    }

    override fun clientKey(host: String) = values["key:$host"]
    override fun setClientKey(key: String?, host: String) = put("key:$host", key)
    override fun certificatePin(host: String) = values["pin:$host"]
    override fun setCertificatePin(pin: String?, host: String) = put("pin:$host", pin)

    private fun put(k: String, v: String?) {
        if (v == null) values.remove(k) else values[k] = v
    }
}
