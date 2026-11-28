package org.prashisalive.tvkit

import kotlinx.coroutines.CancellationException

/** Why a TV command failed. [message] is written for people: the app shows it as is. Port of `TVError.swift`. */
sealed class TVError(override val message: String) : Exception(message) {
    /** The TV is off, asleep, or not on this network (backend: `TV_UNREACHABLE`). */
    data object Unreachable : TVError("The TV is off or not reachable")

    /** Android 17+: the user hasn't allowed local network access (Nearby devices). */
    data object LocalNetworkDenied : TVError("Local network access is off for Smart Remote")

    /** The TV didn't answer this request in time. The connection itself is still usable. */
    data class Timeout(val uri: String) : TVError("The TV didn't respond to $uri")

    /** The connection dropped while a request was waiting. */
    data object ConnectionLost : TVError("Connection to the TV was lost")

    data object NotConfigured : TVError("Set the TV's IP address in Settings")

    /** The app has no pairing key for this TV (or the TV no longer accepts it). */
    data object NotPaired : TVError("Not paired with the TV")

    data object PairingDeclined : TVError("Pairing was declined on the TV")

    data class PairingTimedOut(val seconds: Int) :
        TVError("Nobody pressed Allow on the TV within $seconds seconds")

    data class PairingFailed(val detail: String) : TVError("Pairing failed: $detail")

    /** The TV presented a different TLS certificate from the one pinned at pairing. */
    data object CertificateChanged : TVError("The TV's security certificate changed")

    /** Refusing to reconnect for a few seconds after turning the TV off. */
    data object TurningOff : TVError("The TV is turning off")

    data object NoMACAddress : TVError("The TV's MAC address isn't set (needed to turn it on)")

    data class InvalidMACAddress(val mac: String) : TVError("\"$mac\" isn't a valid MAC address")

    /** The TV answered with an error (`type: error` or `returnValue: false`). */
    data class TV(val text: String) : TVError(text)

    data class WakeFailed(val detail: String) : TVError("Couldn't send the wake signal: $detail")

    data class InvalidInput(val text: String) : TVError(text)

    /** The TV's pointer/button socket failed; the text says how. */
    data class Pointer(val detail: String) : TVError("Remote buttons failed: $detail")

    /** Errors that mean "the TV is not there", which the UI treats as the TV being off rather than a failure. */
    val meansTVIsOff: Boolean get() = this == Unreachable || this == TurningOff

    companion object {
        /** Maps any error to a [TVError], like the backend's `friendly_error`. */
        fun from(error: Throwable): TVError = when (error) {
            is TVError -> error
            is SocketFailure -> error.error
            is CancellationException -> ConnectionLost
            else -> Unreachable
        }
    }
}

/** A WebSocket that couldn't be opened, with the low-level reason kept for diagnosis. */
class SocketFailure(val error: TVError, val detail: String) : Exception(detail)
