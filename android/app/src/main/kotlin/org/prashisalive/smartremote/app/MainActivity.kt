package org.prashisalive.smartremote.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.SmartRemoteTheme
import org.prashisalive.tvkit.RemoteButton

class MainActivity : ComponentActivity() {
    private val model: RemoteModel get() = (application as SmartRemoteApp).model

    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { model.onLocalNetworkPermissionResult() }

    /** Asked when the first sleep timer starts (Android 13+), so the "TV turned off" note can show. */
    val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Haptics.attach(window.decorView)
        model.requestLocalNetwork = {
            if (Build.VERSION.SDK_INT >= 37 &&
                shouldShowRequestPermissionRationale(RemoteModel.ACCESS_LOCAL_NETWORK).not() &&
                model.localNetworkPermissionAsked
            ) {
                model.openSystemSettings() // denied for good: only Settings can change it
            } else {
                model.localNetworkPermissionAsked = true
                localNetworkPermission.launch(RemoteModel.ACCESS_LOCAL_NETWORK)
            }
        }
        model.requestNotifications = {
            if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            SmartRemoteTheme {
                Root(model)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.onLocalNetworkPermissionResult() // the user may have changed it in Settings
    }

    /** Phone volume buttons → TV volume, and hardware-keyboard shortcuts, while the remote itself is showing. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val onRemote = model.sheet == null && !model.showSetup
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (model.settings.volumeKeys && model.status.connected && !model.tvIsOff) {
                    model.volumeKey(up = keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                    return true
                }
            }
        }
        if (onRemote && event.isFromHardwareKeyboard()) {
            shortcut(keyCode, event)?.let {
                model.press(it)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            model.settings.volumeKeys && model.status.connected && !model.tvIsOff
        ) {
            return true // swallow, so the phone's own volume panel doesn't appear
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun KeyEvent.isFromHardwareKeyboard() = device?.isVirtual == false && keyCode !in volumeKeys

    private fun shortcut(keyCode: Int, event: KeyEvent): RemoteButton? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> RemoteButton.Up
        KeyEvent.KEYCODE_DPAD_DOWN -> RemoteButton.Down
        KeyEvent.KEYCODE_DPAD_LEFT -> RemoteButton.Left
        KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteButton.Right
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> RemoteButton.Enter
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ESCAPE -> RemoteButton.Back
        KeyEvent.KEYCODE_H -> RemoteButton.Home
        KeyEvent.KEYCODE_M -> RemoteButton.Mute
        KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> RemoteButton.VolumeUp
        KeyEvent.KEYCODE_EQUALS -> if (event.isShiftPressed) RemoteButton.VolumeUp else null
        KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> RemoteButton.VolumeDown
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> RemoteButton.digit(keyCode - KeyEvent.KEYCODE_0)
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> RemoteButton.digit(keyCode - KeyEvent.KEYCODE_NUMPAD_0)
        else -> null
    }

    private companion object {
        val volumeKeys = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)
    }
}
