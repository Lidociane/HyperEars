package dev.hyperears.hook

import dev.hyperears.integration.DeviceFeatureSnapshot
import dev.hyperears.integration.DeviceLifecycle
import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.PrivateTransportState
import dev.hyperears.integration.ProtocolHandshakeState
import dev.hyperears.integration.SystemProfileState
import dev.hyperears.integration.XiberiaControlRequest
import dev.hyperears.integration.XiberiaGameModeFeatureState
import dev.hyperears.integration.XiberiaMultipointFeatureState
import dev.hyperears.integration.XiberiaSoundEffectFeatureState
import dev.hyperears.integration.XiberiaSoundEffectMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proves the three MC20 slots keep their separate evidence rules after the slot rewrite. */
class XiberiaSlotCardPolicyTest {
    @Test
    fun switchesFollowTheirOwnReadback() {
        val leak = XiberiaSlotCardPolicy.render(state(effect = XiberiaSoundEffectMode.LEAK_SUPPRESSION))
        assertFalse(leak.soundEffect.selected)
        assertTrue(leak.soundEffect.enabled)
        assertFalse(leak.gameMode.enabled)

        val spatial = XiberiaSlotCardPolicy.render(
            state(effect = XiberiaSoundEffectMode.SPATIAL_AUDIO, game = true),
        )
        assertTrue(spatial.soundEffect.selected)
        assertTrue(spatial.gameMode.selected)

        // No `0x0804` answer at all: our label, no guessed position, and no write is possible.
        val unanswered = XiberiaSlotCardPolicy.render(state())
        assertFalse(unanswered.soundEffect.selected)
        assertFalse(unanswered.soundEffect.enabled)
        assertNull(XiberiaSlotCardPolicy.request(state(), XiberiaSlotKind.SOUND_EFFECT))
    }

    /**
     * The device sometimes answers `0x0804` with `00`, which publishes the sound-effect state with
     * no mode. That is a real answer, so the slot must stay clickable instead of greying out.
     */
    @Test
    fun soundEffectSlotStaysClickableWhenTheDeviceReportsNoSelection() {
        val noSelection = state(effectAnswered = true)
        val projected = XiberiaSlotCardPolicy.render(noSelection)
        assertTrue(projected.soundEffect.enabled)
        assertFalse(projected.soundEffect.selected)

        // A click on "nothing selected" turns spatial audio on: it writes `14`.
        assertEquals(
            XiberiaControlRequest.SetSoundEffectMode(XiberiaSoundEffectMode.SPATIAL_AUDIO),
            XiberiaSlotCardPolicy.request(noSelection, XiberiaSlotKind.SOUND_EFFECT),
        )
    }

    @Test
    fun soundEffectSlotWritesTheOtherValueOfThePair() {
        assertEquals(
            XiberiaControlRequest.SetSoundEffectMode(XiberiaSoundEffectMode.LEAK_SUPPRESSION),
            XiberiaSlotCardPolicy.request(
                state(effect = XiberiaSoundEffectMode.SPATIAL_AUDIO),
                XiberiaSlotKind.SOUND_EFFECT,
            ),
        )
        assertEquals(
            XiberiaControlRequest.SetSoundEffectMode(XiberiaSoundEffectMode.SPATIAL_AUDIO),
            XiberiaSlotCardPolicy.request(
                state(effect = XiberiaSoundEffectMode.LEAK_SUPPRESSION),
                XiberiaSlotKind.SOUND_EFFECT,
            ),
        )
    }

    @Test
    fun multipointSlotWritesTheOppositeOfTheDeviceValue() {
        val on = state(multipoint = false)
        val onProjected = XiberiaSlotCardPolicy.render(on)
        assertTrue(onProjected.multipoint.enabled)
        assertFalse(onProjected.multipoint.selected)
        assertEquals(
            XiberiaControlRequest.SetMultipoint(true),
            XiberiaSlotCardPolicy.request(on, XiberiaSlotKind.MULTIPOINT),
        )

        val joined = state(multipoint = true)
        val joinedProjected = XiberiaSlotCardPolicy.render(joined)
        assertTrue(joinedProjected.multipoint.enabled)
        assertTrue(joinedProjected.multipoint.selected)
        assertEquals(
            XiberiaControlRequest.SetMultipoint(false),
            XiberiaSlotCardPolicy.request(joined, XiberiaSlotKind.MULTIPOINT),
        )
    }

    /** No `0x0E0C` answer: the third slot is greyed out and never sends a frame. */
    @Test
    fun multipointSlotNeedsItsOwnReadback() {
        val unanswered = state(effect = XiberiaSoundEffectMode.SPATIAL_AUDIO)
        val projected = XiberiaSlotCardPolicy.render(unanswered)
        assertFalse(projected.multipoint.enabled)
        assertFalse(projected.multipoint.selected)
        assertNull(XiberiaSlotCardPolicy.request(unanswered, XiberiaSlotKind.MULTIPOINT))
    }

    /** A dormant session or a closed private channel greys out all three switches. */
    @Test
    fun everySwitchNeedsALiveSession() {
        val dormant = XiberiaSlotCardPolicy.render(
            state(
                effect = XiberiaSoundEffectMode.SPATIAL_AUDIO,
                multipoint = true,
                game = true,
                active = false,
            ),
        )
        assertFalse(dormant.gameMode.enabled)
        assertFalse(dormant.soundEffect.enabled)
        assertFalse(dormant.multipoint.enabled)
        assertNull(XiberiaSlotCardPolicy.request(state(active = false), XiberiaSlotKind.MULTIPOINT))

        // Session created, private channel not up yet: reading exists but nothing is clickable.
        val sessionOnly = XiberiaSlotCardPolicy.render(
            state(
                effect = XiberiaSoundEffectMode.SPATIAL_AUDIO,
                multipoint = true,
                connected = false,
            ),
        )
        assertFalse(sessionOnly.soundEffect.enabled)
        assertFalse(sessionOnly.multipoint.enabled)
    }

    /**
     * [effectAnswered] publishes the sound-effect state without a mode, i.e. the device's own `00`
     * answer; passing a [effect] publishes that value instead. Leaving both unset means "no reading
     * at all", which is the only state that greys the slot out.
     */
    private fun state(
        effect: XiberiaSoundEffectMode? = null,
        effectAnswered: Boolean = effect != null,
        multipoint: Boolean? = null,
        game: Boolean? = null,
        active: Boolean = true,
        connected: Boolean = true,
    ): EarbudState {
        var features = DeviceFeatureSnapshot()
        if (effectAnswered) {
            features = features.update(XiberiaSoundEffectFeatureState(effect))
        }
        multipoint?.let { enabled ->
            features = features.update(XiberiaMultipointFeatureState(enabled))
        }
        game?.let { enabled -> features = features.update(XiberiaGameModeFeatureState(enabled)) }
        return EarbudState(
            features = features,
            lifecycle = DeviceLifecycle(
                systemProfile = if (active) {
                    SystemProfileState.CONNECTED
                } else {
                    SystemProfileState.DISCONNECTED
                },
                privateTransport = if (connected) {
                    PrivateTransportState.CONNECTED
                } else {
                    PrivateTransportState.IDLE
                },
                protocolHandshake = if (connected) {
                    ProtocolHandshakeState.CONFIRMED
                } else {
                    ProtocolHandshakeState.PENDING
                },
            ),
        )
    }
}
