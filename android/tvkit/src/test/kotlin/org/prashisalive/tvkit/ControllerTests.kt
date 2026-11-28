@file:OptIn(ExperimentalCoroutinesApi::class)

package org.prashisalive.tvkit

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.prashisalive.tvkit.fake.FakeTV
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StubWaker : WakeOnLANSending {
    val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun wake(mac: String, tvIP: String): WakeReport {
        calls += mac
        return WakeReport(listOf(WakeReport.Attempt(tvIP, 9, isBroadcast = false, error = null)))
    }
}

fun fastTiming() = TVTiming(
    reconnectMinMillis = 100,
    reconnectMaxMillis = 400,
    wakingIntervalMillis = 100,
    powerProbeTimeoutMillis = 300,
    ssap = { it.copy(requestTimeoutMillis = 2_000, pairingTimeoutMillis = 2_000, idlePingMillis = 150, deadAfterMillis = 600) },
)

/**
 * Port of `LoopbackTests.swift`'s controller tests (and tests/test_power.py), against the in-process [FakeTV] on
 * virtual time. The Swift fake was a real socket server; the real-socket checks (no Origin header, register,
 * pointer socket) moved to [OkHttpLoopbackTests].
 */
class ControllerTests {
    private val paired = InMemoryPairingStore(mapOf("demo.tv" to "fake-client-key"))

    private suspend fun TestScope.withController(
        tv: FakeTV,
        store: PairingStore = paired,
        waker: StubWaker = StubWaker(),
        mac: String? = "aa:bb:cc:dd:ee:ff",
        block: suspend (TVController) -> Unit,
    ) {
        val controller = TVController(store, tv, waker, fastTiming(), testDispatcher(), testClock())
        controller.configure(TVConfiguration("demo.tv", mac, port = 3001, secure = false))
        try {
            block(controller)
        } finally {
            controller.stopMaintaining()
            controller.configure(null)
        }
    }

    private fun TestScope.fake(options: FakeTV.Options = FakeTV.Options(pairing = FakeTV.Pairing.Accept(50))) =
        FakeTV(options, testDispatcher())

    @Test fun `pairs and saves the key`() = runTest {
        val tv = fake()
        val store = InMemoryPairingStore()
        withController(tv, store) { c ->
            c.pair()
            assertEquals("fake-client-key", store.clientKey("demo.tv"))
            assertTrue(c.status.value.paired)
            assertEquals(1, tv.state.registrations.size)
        }
    }

    @Test fun `the demo pairing shows the prompt for a moment`() = runTest {
        val tv = FakeTV(dispatcher = testDispatcher()) // default: Allow after 1.5 s
        withController(tv, InMemoryPairingStore()) { c ->
            val start = testScheduler.currentTime
            c.pair()
            assertTrue(testScheduler.currentTime - start >= 1_500)
        }
    }

    @Test fun `a declined prompt fails pairing`() = runTest {
        withController(fake(FakeTV.Options(pairing = FakeTV.Pairing.Decline)), InMemoryPairingStore()) { c ->
            expectError(TVError.PairingDeclined) { c.pair() }
        }
    }

    @Test fun `signed manifest rejected, unsigned accepted`() = runTest {
        val tv = fake(FakeTV.Options(pairing = FakeTV.Pairing.Accept(50), rejectSignedManifest = true))
        withController(tv, InMemoryPairingStore()) { c ->
            c.pair()
            assertEquals(2, tv.state.registrations.size)
        }
    }

    @Test fun `live status flows from subscriptions`() = runTest {
        val tv = fake()
        withController(tv) { c ->
            c.startMaintaining()
            assertTrue(eventually {
                val s = c.status.value
                s.connected && s.volume == 12 && s.power == TVPower.On && s.appTitle == "Netflix"
            })
            tv.update {
                it.homeShowing = true
                it.volume = 40
                it.muted = true
            }
            assertTrue(eventually {
                val s = c.status.value
                s.appTitle == "Home screen" && s.volume == 40 && s.muted == true
            })
            assertTrue(eventually { c.status.value.reportedMAC == "aa:bb:cc:00:11:23" }) // Wi-Fi is the connected one
            assertEquals(listOf("aa:bb:cc:00:11:23", "aa:bb:cc:00:11:22"), c.status.value.reportedMACs)
            c.stopMaintaining()
            assertFalse(c.status.value.connected)
        }
    }

    @Test fun `buttons, pointer and typing reach the TV`() = runTest {
        val tv = fake()
        withController(tv) { c ->
            c.press(RemoteButton.VolumeUp)
            c.send(PointerMessage.Move(10, -4))
            c.send(PointerMessage.Click)
            c.apply(KeyboardEdit.between("", "hello"))
            c.apply(KeyboardEdit.between("hello", "help"))
            c.showToast("  Dinner's ready  ")
            c.setVolume(150)
            assertTrue(eventually { tv.state.pointerMessages.size == 3 })
            assertEquals(listOf("type:button\nname:VOLUMEUP\n\n", "type:move\ndx:10\ndy:-4\ndown:0\n\n", "type:click\n\n"), tv.state.pointerMessages)
            assertEquals("help", tv.state.text)
            assertEquals(listOf("Dinner's ready"), tv.state.toasts)
            assertEquals(100, tv.state.volume)
            expectError(TVError.InvalidInput("Type a message first")) { c.showToast("   ") }
        }
    }

    @Test fun `apps, inputs, launching and YouTube`() = runTest {
        val tv = fake()
        withController(tv) { c ->
            assertEquals("Netflix", c.listApps().first().title)
            assertTrue(c.listInputs().map { it.label }.contains("PlayStation"))
            c.switchInput("HDMI_3")
            assertEquals("com.webos.app.hdmi3", c.foregroundAppID())
            assertEquals("PlayStation", c.appName("com.webos.app.hdmi3"))
            assertEquals("dQw4w9WgXcQ", c.playYouTube("Check this https://youtu.be/dQw4w9WgXcQ"))
            assertEquals(YouTubeLink.APP_ID, tv.state.foreground)
            expectError(TVError.InvalidInput("That doesn't look like a YouTube video link")) { c.playYouTube("https://vimeo.com/1") }
        }
    }

    @Test fun `screen off only sends what changes something`() = runTest {
        val tv = fake()
        withController(tv) { c ->
            c.setScreen(on = false)
            c.setScreen(on = false) // already off: no request, so no "500 Application error"
            assertEquals("Screen Off", tv.state.power)
            assertEquals(1, tv.state.requests.count { it.endsWith("turnOffScreen") })
            c.setScreen(on = true)
            assertEquals("Active", tv.state.power)
        }
    }

    @Test fun `About TV from the fake TV`() = runTest {
        withController(fake()) { c ->
            val info = c.info()
            assertEquals("55\" OLED", info["Device"]?.get("Screen"))
            assertEquals("Supported", info["Network"]?.get("Quick Start+"))
            assertTrue(info.errors.isEmpty(), "${info.errors}")
        }
    }

    @Test fun `a TV that goes silent is detected and reported off`() = runTest {
        val tv = fake()
        withController(tv) { c ->
            c.reconnect()
            tv.goSilent()
            assertTrue(eventually(3_000) {
                val s = c.status.value
                !s.connected && s.lastError == TVError.Unreachable && s.tvIsOff
            })
        }
    }

    @Test fun `the reconnect loop comes back when the TV does`() = runTest {
        val tv = fake()
        withController(tv) { c ->
            c.startMaintaining()
            assertTrue(eventually { c.status.value.connected })
            val registrations = tv.state.registrations.size
            tv.closeAllConnections()
            assertTrue(eventually { tv.state.registrations.size > registrations })
            assertTrue(eventually { c.status.value.connected })
        }
    }

    @Test fun `unpair forgets the key`() = runTest {
        val store = InMemoryPairingStore(mapOf("demo.tv" to "fake-client-key"))
        withController(fake(), store) { c ->
            c.reconnect()
            c.unpair()
            assertFalse(c.status.value.paired)
            assertFalse(c.status.value.connected)
            assertEquals(null, store.clientKey("demo.tv"))
        }
    }

    // Ports of tests/test_power.py

    @Test fun `power - on turns off and holds reconnects`() = runTest {
        val tv = fake()
        val waker = StubWaker()
        withController(tv, waker = waker) { c ->
            assertFalse(c.togglePower().turningOn)
            assertTrue("system/turnOff" in tv.state.requests)
            assertTrue(waker.calls.isEmpty())
            assertFalse(c.status.value.connected) // dropped right away, not left to go stale
            expectError(TVError.TurningOff) { c.reconnect() }
        }
    }

    @Test fun `power - screen off still counts as on`() = runTest {
        val tv = fake()
        tv.update { it.power = "Screen Off" }
        withController(tv) { c ->
            assertFalse(c.togglePower().turningOn)
            assertTrue("system/turnOff" in tv.state.requests)
        }
    }

    @Test fun `power - unreachable wakes`() = runTest {
        val tv = fake()
        tv.stop() // nothing listening
        val waker = StubWaker()
        withController(tv, waker = waker) { c ->
            assertTrue(c.togglePower().turningOn)
            assertEquals(listOf("aa:bb:cc:dd:ee:ff"), waker.calls)
        }
    }

    @Test fun `power - a stale connection that doesn't answer wakes instead of turning off`() = runTest {
        val tv = fake(FakeTV.Options(pairing = FakeTV.Pairing.Accept(50), ignoredURIs = setOf(SSAPConnection.POWER_STATE_URI)))
        val waker = StubWaker()
        withController(tv, waker = waker) { c ->
            c.reconnect()
            val started = testScheduler.currentTime
            assertTrue(c.togglePower().turningOn)
            assertTrue(testScheduler.currentTime - started < 1_500) // the short probe, not the 6 s default
            // One wake round: no MAC twice, the configured one first (the TV's own MACs may not be learned yet).
            assertEquals(waker.calls.toSet().size, waker.calls.size)
            assertEquals("aa:bb:cc:dd:ee:ff", waker.calls.first())
            assertFalse("system/turnOff" in tv.state.requests)
        }
    }

    @Test fun `power - standby wakes`() = runTest {
        val tv = fake()
        tv.update { it.power = "Active Standby" }
        val waker = StubWaker()
        withController(tv, waker = waker) { c ->
            assertTrue(c.togglePower().turningOn)
            assertEquals(1, waker.calls.size)
        }
    }

    @Test fun `power - pressed again while turning off wakes without asking the TV`() = runTest {
        val tv = fake()
        val waker = StubWaker()
        withController(tv, waker = waker) { c ->
            c.togglePower() // off
            val requestsBefore = tv.state.requests.size
            assertTrue(c.togglePower().turningOn) // pressed again a moment later
            assertEquals(waker.calls.toSet().size, waker.calls.size) // one wake round: no MAC twice
            assertEquals("aa:bb:cc:dd:ee:ff", waker.calls.first())
            assertEquals(requestsBefore, tv.state.requests.size)
        }
    }

    @Test fun `power - wakes every MAC the TV reported, plus the configured one`() = runTest {
        val tv = fake()
        val waker = StubWaker()
        withController(tv, waker = waker, mac = "11:22:33:44:55:66") { c ->
            c.startMaintaining()
            assertTrue(eventually { c.status.value.reportedMACs.size == 2 })
            c.wake()
            assertEquals(listOf("11:22:33:44:55:66", "aa:bb:cc:00:11:23", "aa:bb:cc:00:11:22"), waker.calls)
        }
    }

    @Test fun `power - no MAC address means no wake, with a clear error`() = runTest {
        val tv = fake()
        tv.stop()
        withController(tv, InMemoryPairingStore(), mac = null) { c ->
            expectError(TVError.NoMACAddress) { c.togglePower() }
        }
    }

    @Test fun `the demo TV wakes when woken`() = runTest {
        val tv = fake()
        withController(tv) { c ->
            c.powerOff()
            assertEquals("Power Off", tv.state.power)
            tv.wake()
            assertEquals("Active", tv.state.power)
            delay(20_001) // the turn-off grace, on virtual time
            c.reconnect()
            assertTrue(c.status.value.connected)
        }
    }
}
