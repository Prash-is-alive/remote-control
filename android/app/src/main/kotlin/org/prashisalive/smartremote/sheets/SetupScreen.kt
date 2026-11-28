package org.prashisalive.smartremote.sheets

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.prashisalive.smartremote.app.MenuDestination
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.AppSettings
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme

/**
 * First run: pick a TV (or the demo), then pair (port of `SetupView`). On Android 17 it first explains and asks
 * for local network access, without which neither discovery nor the TV connection can work.
 */
@Composable
fun SetupScreen(model: RemoteModel) {
    val settings = model.settings
    var host by rememberSaveable { mutableStateOf("") }

    BackHandler(enabled = settings.isConfigured) { model.showSetup = false }

    // Look for TVs as soon as the network is reachable (after the permission on Android 17).
    LaunchedEffect(model.localNetworkBlocked) {
        if (!model.localNetworkBlocked) model.discover()
    }
    DisposableEffect(Unit) { onDispose { model.stopDiscovery() } }

    fun finish() {
        Haptics.success()
        model.stopDiscovery()
        model.showSetup = false
        model.openMenu(MenuDestination.Settings) // pairing is right there
    }

    fun use(address: String) {
        val trimmed = address.trim()
        if (!AppSettings.isValidIPv4(trimmed)) return
        model.setTV(trimmed)
        finish()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Theme.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 48.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.SettingsRemote, contentDescription = null, tint = Theme.accent, modifier = Modifier.size(44.dp))
                    Text("Set up your TV", color = Theme.text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Remote controls an LG webOS TV directly over your Wi-Fi. Pick your TV, then press Allow on the TV when it asks.",
                        color = Theme.muted,
                        fontSize = 17.sp,
                        lineHeight = 23.sp,
                    )
                }

                if (Build.VERSION.SDK_INT >= 37 && model.localNetworkBlocked) {
                    SectionCard(title = "Local network access") {
                        CardRow {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Allow Remote to reach your TV", color = Theme.text, fontSize = 17.sp)
                                Hint(
                                    "Remote talks to the TV directly over your Wi-Fi, so Android asks first. Choose Allow " +
                                        "when it asks about nearby devices. Remote only ever talks to your TV.",
                                )
                                AccentButton("Allow", onClick = model.requestLocalNetwork)
                            }
                        }
                    }
                }

                SectionCard(title = "TVs on this network") {
                    model.discovered.forEachIndexed { index, tv ->
                        if (index > 0) CardDivider()
                        CardRow(onClick = { use(tv.host) }) {
                            TitleSubtitle(tv.name, listOfNotNull(tv.host, tv.model).joinToString(" · "), Modifier.weight(1f))
                        }
                    }
                    if (model.discovered.isNotEmpty()) CardDivider()
                    when {
                        model.localNetworkBlocked -> CardRow {
                            Hint("Allow local network access above to look for TVs.")
                        }
                        model.discovering -> CardRow { LoadingRow("Looking for TVs…") }
                        else -> CardRow(onClick = model::discover) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (model.discovered.isEmpty()) {
                                    Text("None found. Type the TV's IP address below.", color = Theme.muted, fontSize = 15.sp)
                                }
                                Text("Search again", color = Theme.accent, fontSize = 17.sp)
                            }
                        }
                    }
                }

                SectionCard(
                    title = "Or enter it",
                    footer = "On the TV: Settings → Network → Wi-Fi Connection (or Wired) → Advanced Wi-Fi Settings.",
                ) {
                    CardRow {
                        PillField(
                            value = host,
                            onValueChange = { host = it },
                            placeholder = "TV IP address, e.g. 192.168.1.50",
                            modifier = Modifier.weight(1f),
                            background = Theme.pill,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { use(host) }),
                        )
                    }
                    CardDivider()
                    val valid = AppSettings.isValidIPv4(host.trim())
                    CardRow(onClick = if (valid) ({ use(host) }) else null) {
                        Text("Use this address", color = if (valid) Theme.accent else Theme.faint, fontSize = 17.sp)
                    }
                }

                SectionCard {
                    CardRow(onClick = {
                        model.setDemoMode(true)
                        finish()
                    }) {
                        Text("Try the demo TV (no TV needed)", color = Theme.accent, fontSize = 17.sp)
                    }
                }
            }
        }

        if (settings.isConfigured) {
            Row(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                TextButton(onClick = { model.showSetup = false }) {
                    Text("Close", color = Theme.accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
