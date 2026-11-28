package org.prashisalive.smartremote.sheets

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.AppSettings
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme
import org.prashisalive.tvkit.DiscoveredTV
import org.prashisalive.tvkit.TVDiscovery
import org.prashisalive.tvkit.TVError
import org.prashisalive.tvkit.WakeOnLAN
import kotlin.math.roundToInt

/** Port of `SettingsView`: connection, TV address, remote preferences, pairing, Wake-on-LAN, demo, diagnosis. */
@Composable
internal fun SettingsPage(model: RemoteModel, modifier: Modifier = Modifier) {
    val settings = model.settings
    val context = LocalContext.current

    // Share the diagnosis report as soon as it's written.
    LaunchedEffect(model.diagnosisFile) {
        val file = model.diagnosisFile ?: return@LaunchedEffect
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Smart Remote diagnosis")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("diagnostics.txt", uri)
        context.startActivity(Intent.createChooser(send, "Share diagnosis"))
        model.diagnosisFile = null
    }

    Box(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            ConnectionSection(model)
            TVSection(model)
            SectionCard(title = "Remote") {
                SliderRow("Pointer speed", settings.pointerSpeed, 0.5f..4f) { settings.pointerSpeed = it }
                CardDivider()
                SliderRow("Scroll speed", settings.scrollSpeed, 0.25f..3f) { settings.scrollSpeed = it }
                CardDivider()
                SwitchRow("Left-handed layout", "Scroll bar and ◀ ▶ on the left of the touchpad", settings.leftHanded) {
                    settings.leftHanded = it
                }
                CardDivider()
                SwitchRow("Natural scrolling", "Content follows your finger", settings.naturalScrolling) {
                    settings.naturalScrolling = it
                }
                CardDivider()
                SwitchRow("Haptics", null, settings.haptics) { settings.haptics = it }
                CardDivider()
                SwitchRow("Phone volume buttons", "Change the TV's volume while Remote is open", settings.volumeKeys) {
                    settings.volumeKeys = it
                }
            }
            PairingSection(model)
            if (Build.VERSION.SDK_INT >= 37) LocalNetworkSection(model)
            SectionCard(title = "Wake-on-LAN") {
                CardRow {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Hint(
                            "Power on needs \"Turn on via Wi-Fi\" (or \"Mobile TV On\") enabled on the TV. Remote sends the " +
                                "wake packet as a network broadcast and straight to the TV's address, for every MAC address " +
                                "the TV reported.",
                        )
                        model.lastWake?.let { wake ->
                            Hint(
                                when {
                                    wake.broadcastSent && wake.unicastSent -> "Last wake: sent (broadcast and direct)."
                                    wake.broadcastSent -> "Last wake: sent by broadcast; the direct packet failed."
                                    else -> "Last wake: sent directly; the broadcast failed."
                                },
                            )
                        }
                    }
                }
            }
            SectionCard {
                SwitchRow("Demo TV", "A pretend TV inside the app, to try Remote without one", settings.demoMode) {
                    model.setDemoMode(it)
                }
            }
            SectionCard(footer = "Checks the app and its connection to the TV, then lets you share the report.") {
                CardRow(onClick = if (model.diagnosing) null else model::runDiagnosis) {
                    Text(
                        if (model.diagnosing) "Running diagnosis…" else "Run diagnosis",
                        color = if (model.diagnosing) Theme.muted else Theme.accent,
                        fontSize = 17.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (model.diagnosing) LoadingRow("")
                }
            }
            SectionCard {
                CardRow {
                    Text("Version", color = Theme.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Text(versionName(context), color = Theme.muted, fontSize = 17.sp)
                }
            }
        }
    }
}

private fun versionName(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "1.0"

@Composable
private fun ConnectionSection(model: RemoteModel) {
    val status = model.status
    SectionCard(title = "Connection") {
        CardRow {
            Box(Modifier.size(9.dp).background(if (status.connected) Theme.ok else Theme.faint, CircleShape))
            val error = status.lastError
            TitleSubtitle(
                title = when {
                    status.connected -> "Connected"
                    status.tvIsOff -> "TV is off"
                    else -> "Not connected"
                },
                subtitle = error?.takeIf { !status.connected && !it.meansTVIsOff }?.message,
                modifier = Modifier.weight(1f),
            )
            PressButton("Reconnect", {
                Haptics.tap()
                model.retry()
            }, minHeight = 34.dp)
        }
        if (model.localNetworkBlocked && !model.settings.demoMode || status.lastError == TVError.LocalNetworkDenied) {
            CardDivider()
            CardRow {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Local network access is off", color = Theme.danger, fontSize = 17.sp)
                    Hint("Remote needs it to reach the TV. Android lists it under Nearby devices.")
                    AccentButton("Allow", onClick = model.requestLocalNetwork)
                }
            }
        }
        if (status.lastError == TVError.CertificateChanged) {
            CardDivider()
            CardRow {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The TV's security certificate changed", color = Theme.danger, fontSize = 17.sp)
                    Hint(
                        "This happens after some firmware updates, or if a different device now uses the TV's address. " +
                            "Only trust it if this is your TV and you just updated it.",
                    )
                    PressButton("Trust the TV's new certificate", model::trustNewCertificate, minHeight = 36.dp)
                }
            }
        }
    }
}

@Composable
private fun TVSection(model: RemoteModel) {
    val settings = model.settings
    val scope = rememberCoroutineScope()
    var host by rememberSaveable { mutableStateOf(settings.tvHost) }
    var mac by rememberSaveable { mutableStateOf(settings.tvMAC) }
    var finding by rememberSaveable { mutableStateOf(false) }
    var probe by remember { mutableStateOf<String?>(null) }

    // The model fills in the MAC after pairing; show it unless the user is editing the field.
    var lastSavedMAC by remember { mutableStateOf(settings.tvMAC) }
    LaunchedEffect(settings.tvMAC) {
        if (mac == lastSavedMAC) mac = settings.tvMAC
        lastSavedMAC = settings.tvMAC
    }

    fun save(newHostRaw: String = host) {
        val newHost = newHostRaw.trim()
        if (!AppSettings.isValidIPv4(newHost)) {
            model.show("That isn't an IP address like 192.168.1.50")
            return
        }
        val normalizedMAC = if (mac.isBlank()) "" else WakeOnLAN.normalizedMAC(mac) ?: mac
        host = newHost
        mac = normalizedMAC
        lastSavedMAC = normalizedMAC
        model.setTV(newHost, normalizedMAC)
        probe = null
        scope.launch {
            if (!model.localNetworkBlocked && !TVDiscovery.isReachable(newHost, 3001, 3_000)) {
                probe = "Nothing answered at $newHost. Check the address and that the TV is on."
            }
        }
    }

    SectionCard(
        title = "TV",
        footer = if (settings.demoMode) null else "The MAC address is only needed to turn the TV on. Remote reads it from the TV once paired.",
    ) {
        if (settings.demoMode) {
            CardRow { Hint("Using the demo TV. Turn off Demo TV below to use your own.") }
            return@SectionCard
        }
        AddressRow("IP address", host, { host = it }, "192.168.1.50", KeyboardType.Decimal) { save() }
        CardDivider()
        AddressRow("MAC address", mac, { mac = it }, "Filled in after pairing", KeyboardType.Ascii) { save() }
        val changed = host.trim() != settings.tvHost || mac.trim() != settings.tvMAC
        if (changed) {
            CardDivider()
            val valid = AppSettings.isValidIPv4(host.trim()) && (mac.isBlank() || WakeOnLAN.normalizedMAC(mac) != null)
            CardRow(onClick = if (valid) ({ save() }) else null) {
                Text("Save address", color = if (valid) Theme.accent else Theme.faint, fontSize = 17.sp)
            }
        }
        probe?.let {
            CardDivider()
            CardRow { Hint(it, color = Theme.danger) }
        }
        CardDivider()
        CardRow(onClick = {
            finding = true
            model.discover()
        }) {
            Text("Find TVs on this network", color = Theme.accent, fontSize = 17.sp, modifier = Modifier.weight(1f))
        }
        if (finding) {
            DiscoveryResults(model) { tv ->
                host = tv.host
                finding = false
                model.stopDiscovery()
                save(tv.host)
            }
        }
    }
}

/** The discovered TVs, inline under "Find TVs on this network" (the iOS `DiscoverySheet`). */
@Composable
private fun DiscoveryResults(model: RemoteModel, onPick: (DiscoveredTV) -> Unit) {
    model.discovered.forEach { tv ->
        CardDivider()
        CardRow(onClick = { onPick(tv) }) {
            TitleSubtitle(tv.name, listOfNotNull(tv.host, tv.model).joinToString(" · "), Modifier.weight(1f))
        }
    }
    CardDivider()
    CardRow {
        when {
            model.localNetworkBlocked -> Hint("Allow local network access first (Connection, above).", color = Theme.danger)
            model.discovering -> LoadingRow("Looking for TVs…")
            model.discovered.isEmpty() -> Hint(
                "No TVs found. Type the IP address instead (on the TV: Settings → Network → Wi-Fi Connection or " +
                    "Wired → Advanced).",
            )
            else -> Hint("Tap your TV to use it.")
        }
    }
}

@Composable
private fun AddressRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType,
    onDone: () -> Unit,
) {
    CardRow {
        Text(label, color = Theme.text, fontSize = 17.sp)
        PillField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder,
            modifier = Modifier.weight(1f),
            background = Color.Transparent,
            textAlign = TextAlign.End,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
        )
    }
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    // Steps of 0.25, like the iOS sliders.
    val steps = ((range.endInclusive - range.start) / 0.25f).roundToInt() - 1
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Theme.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text("${"%.2f".format(value).trimEnd('0').trimEnd('.')}×", color = Theme.muted, fontSize = 15.sp)
        }
        Slider(
            value = value,
            onValueChange = { onChange((it * 4).roundToInt() / 4f) },
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Theme.accent,
                inactiveTrackColor = Theme.surface,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun PairingSection(model: RemoteModel) {
    val status = model.status
    SectionCard(title = "TV pairing") {
        if (status.paired) {
            // A second tap within 4 s unpairs (the web app's confirm).
            var confirming by remember { mutableStateOf(false) }
            LaunchedEffect(confirming) {
                if (confirming) {
                    delay(4_000)
                    confirming = false
                }
            }
            CardRow {
                TitleSubtitle(
                    "Paired with this TV",
                    if (confirming) {
                        "Tap again to unpair. To use this remote again you'll pair once more and press Allow on the TV."
                    } else {
                        "Unpairing removes this remote's key."
                    },
                    Modifier.weight(1f),
                )
                PressButton(
                    if (confirming) "Tap again" else "Unpair",
                    {
                        if (confirming) {
                            confirming = false
                            Haptics.warning()
                            model.unpair()
                        } else {
                            Haptics.tap()
                            confirming = true
                        }
                    },
                    color = Theme.danger,
                    background = if (confirming) Theme.mutedBackground else Theme.surface,
                    minHeight = 34.dp,
                )
            }
        } else {
            val failed = model.pairingMessage != null && !model.pairing
            CardRow {
                TitleSubtitle(
                    "Not paired",
                    model.pairingMessage ?: "Pair once so this remote can control the TV.",
                    Modifier.weight(1f),
                    subtitleColor = if (failed) Theme.danger else Theme.muted,
                )
                AccentButton(
                    if (model.pairing) "Waiting…" else "Pair",
                    enabled = !model.pairing && model.settings.isConfigured,
                    onClick = model::pair,
                )
            }
            CardDivider()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Step(1, "Turn the TV on. It must be on the same Wi-Fi as this phone.")
                Step(2, "Tap Pair.")
                Step(3, "A prompt appears on the TV. Choose Allow (or Accept) with the TV's own remote within 60 seconds.")
                Step(4, "That's it: Remote connects, and remembers the TV from then on.")
            }
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$n.", color = Theme.muted, fontSize = 13.sp)
        Text(text, color = Theme.muted, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

/** Android 17+: the Nearby devices permission that gates the local network. */
@Composable
private fun LocalNetworkSection(model: RemoteModel) {
    SectionCard(
        title = "Local network access",
        footer = "Android 17 asks before an app may reach devices on your Wi-Fi. Remote only talks to your TV.",
    ) {
        CardRow {
            TitleSubtitle(
                if (model.localNetworkBlocked) "Off" else "Allowed",
                if (model.localNetworkBlocked) "Remote can't reach the TV until you allow it." else null,
                Modifier.weight(1f),
                titleColor = if (model.localNetworkBlocked) Theme.danger else Theme.text,
            )
            if (model.localNetworkBlocked) {
                AccentButton("Allow", onClick = model.requestLocalNetwork)
            } else {
                PressButton("Settings", model::openSystemSettings, minHeight = 34.dp)
            }
        }
    }
}

/** The prominent (filled, accent) button (`.borderedProminent`). */
@Composable
internal fun AccentButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    PressButton(
        text, onClick, modifier,
        background = if (enabled) Theme.accent else Theme.surface,
        pressed = Theme.accent.copy(alpha = 0.8f),
        color = if (enabled) Color(0xFF10132E) else Theme.muted,
        minHeight = 34.dp,
        fontWeight = FontWeight.SemiBold,
        enabled = enabled,
    )
