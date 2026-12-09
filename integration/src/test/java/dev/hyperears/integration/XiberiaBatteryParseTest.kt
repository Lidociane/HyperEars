package dev.hyperears.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Field-level expectations of the MC20 battery, volume, firmware and sound-effect codec.
 *
 * The battery and volume cases start from frames captured on a real MC20
 * (`docs/xiberia-mc20-protocol.md` §4.1 and §5) and run them through the session's own
 * [XiberiaWireCodec.Decoder], so the framing is covered together with the field offsets:
 *
 * ```text
 * 0x0A11 → FF 03 00 08 01 08 0A 11 02 06 00 39 00 00 FF 57   左 57 %，仓 87 %，右耳缺席
 * 0x0A11 → FF 03 00 08 01 08 0A 11 02 06 00 00 00 5F FF 64   右 95 %，仓 100 %，左耳缺席
 * 0x0A11 → FF 03 00 08 01 08 0A 11 02 06 00 00 00 4F FF 64   右 79 %，仓 100 %，左耳缺席
 * 0x0602 → FF 03 00 05 01 08 06 02 02 03 01 00 00            档位 1
 * 0x0C02 → FF 03 00 03 01 08 0C 02 02 01 00                  游戏模式关
 * 0x0804 → FF 03 00 03 01 08 08 04 02 01 0D                  音效 = 13（降低漏音）
 * 0x0D01 → FF 03 00 08 01 08 0D 01 02 06 56 30 2E 36 2E 39   版本 "V0.6.9"
 * ```
 *
 * The `0xFF` charging flag the captured case slot carries never suppresses its level byte: it is
 * a **charging marker** (`0xFF` = unknown, published as not charging), see
 * `XiberiaWireCodec.CHARGING_UNKNOWN`.
 *
 * The sound-effect cases pin the measured command pair (§6、§7.4.1): `0x0803` writes one payload
 * byte (`13` = 降低漏音 / `14` = 空间音效) and `0x0804` reports the current one back as its first
 * payload byte. Three answers therefore publish the state: `13`, `14`, and the device's own `00`
 * （无选中）, which publishes the state with `mode = null` so the card slot stays unlocked. Any other
 * payload is "no reading" rather than a position.
 *
 * The multipoint cases pin the third card slot (§7.4): `0x0E0B` writes one byte (`1` = a second
 * host may join, `0` = drop it) and `0x0E0C` reports the position back with the same `0`／`1` domain.
 */
class XiberiaBatteryParseTest {
    @Test
    fun capturedLeftAndCaseFramePublishesBothLevels() {
        val captured = capturedFrame("FF 03 00 08 01 08 0A 11 02 06 00 39 00 00 FF 57")
        assertEquals(XiberiaWireCodec.BATTERY_INFO_GET, captured.command)
        val state = XiberiaWireCodec.parseBattery(captured)
            ?: error("the captured response must decode")
        assertEquals(57, state.left?.percent)
        assertFalse("a 0x00 charging flag is not charging", state.left?.charging == true)
        assertNull("a 0 % level is 'not measured', not 0 %", state.right)
        assertEquals(
            "0xFF is only the 'charging unknown' marker, so the case level survives",
            87,
            state.case?.percent,
        )
        assertFalse("an unknown charging flag never claims charging", state.case?.charging == true)

        val battery = state.toEarbudBattery()
        assertEquals(57, battery.left.percent)
        assertNull(battery.right.percent)
        assertEquals(87, battery.case.percent)
        assertNull("a filled aggregate would collapse the TWS rows", battery.overall.percent)
    }

    @Test
    fun capturedRightAndCaseFramePublishesBothLevels() {
        val captured = capturedFrame("FF 03 00 08 01 08 0A 11 02 06 00 00 00 5F FF 64")
        val state = XiberiaWireCodec.parseBattery(captured)
            ?: error("the captured response must decode")
        assertTrue(state.anyComponent)
        assertNull("the left percentage byte is 0 = not measured", state.left)
        assertEquals(95, state.right?.percent)
        assertFalse(state.right?.charging == true)
        assertEquals(
            "the case flag is 0xFF = charging unknown; its 100 % level is still published",
            100,
            state.case?.percent,
        )

        val battery = state.toEarbudBattery()
        assertNull(battery.left.percent)
        assertEquals(95, battery.right.percent)
        assertEquals(100, battery.case.percent)
    }

    @Test
    fun anUnknownChargingFlagOnABudKeepsItsLevel() {
        // Regression for the field bug: the module showed the two buds but no case level, because
        // the case slot always arrives with `0xFF` next to a real percentage.
        val payload = byteArrayOf(0x00, 0x4B, 0xFF, 0x4F, 0xFF, 0x64)
        val state = XiberiaWireCodec.parseBattery(frame(XiberiaWireCodec.BATTERY_INFO_GET, payload))
            ?: error("the documented layout must decode")
        assertEquals(75, state.left?.percent)
        assertEquals(79, state.right?.percent)
        assertEquals(100, state.case?.percent)
        assertFalse("no component may claim charging from 0xFF", state.left?.charging == true)
        assertFalse(state.right?.charging == true)
        assertFalse(state.case?.charging == true)
    }

    @Test
    fun anUndocumentedChargingFlagStillDropsThePair() {
        // Only `0`, `1` and `0xFF` are documented flags; `0x02` cannot be read as a level.
        assertNull(
            XiberiaWireCodec.parseBattery(
                frame(XiberiaWireCodec.BATTERY_INFO_GET, byteArrayOf(0x02, 0x64, 0x00, 0x00)),
            ),
        )
    }

    @Test
    fun everyLegalPairIsPublished() {
        val payload = byteArrayOf(0x01, 0x64, 0x00, 0x5A, 0x01, 0x50)
        val state = XiberiaWireCodec.parseBattery(frame(XiberiaWireCodec.BATTERY_INFO_GET, payload))
            ?: error("three legal pairs must decode")
        assertEquals(100, state.left?.percent)
        assertEquals(true, state.left?.charging)
        assertEquals(90, state.right?.percent)
        assertEquals(false, state.right?.charging)
        assertEquals(80, state.case?.percent)
        assertEquals(true, state.case?.charging)
    }

    @Test
    fun trailingComponentsMayBeMissing() {
        val payload = byteArrayOf(0x00, 0x2A)
        val state = XiberiaWireCodec.parseBattery(frame(XiberiaWireCodec.BATTERY_INFO_GET, payload))
            ?: error("a single pair is still a valid report")
        assertEquals(42, state.left?.percent)
        assertNull(state.right)
        assertNull(state.case)
    }

    @Test
    fun anEmptyReadingIsNotABatteryReport() {
        assertNull(
            XiberiaWireCodec.parseBattery(
                frame(XiberiaWireCodec.BATTERY_INFO_GET, byteArrayOf(0x00, 0x00, 0x00, 0x00)),
            ),
        )
        assertNull(
            XiberiaWireCodec.parseBattery(
                frame(XiberiaWireCodec.BATTERY_INFO_GET, byteArrayOf(0x00)),
            ),
        )
    }

    @Test
    fun aSixBytePayloadIsNeverReReadAsTheShiftedLayout() {
        // `[0] = 0` and a legal-looking flag at `[1]` would let the shifted layout invent a 1 %
        // left bud out of the right bud's percentage byte; the documented layout owns this length.
        assertNull(
            XiberiaWireCodec.parseBattery(
                frame(
                    XiberiaWireCodec.BATTERY_INFO_GET,
                    byteArrayOf(0x00, 0x00, 0x01, 0x00, 0x00, 0x00),
                ),
            ),
        )
    }

    @Test
    fun shiftedLayoutIsOnlyASecondChance() {
        // [0] is the result byte, [1] the left charging flag and [2] the left level. The documented
        // layout reads [1] as a percentage, so only the shifted layout can decode this frame.
        val payload = byteArrayOf(0x00, 0x00, 0x37, 0x00, 0x00, 0x00, 0x00)
        val state = XiberiaWireCodec.parseBattery(frame(XiberiaWireCodec.BATTERY_INFO_GET, payload))
            ?: error("the shifted layout must be retried")
        assertEquals(55, state.left?.percent)
        assertEquals(false, state.left?.charging)
    }

    @Test
    fun capturedVolumeFrameReadsTheGearFromTheFirstPayloadByte() {
        val captured = capturedFrame("FF 03 00 05 01 08 06 02 02 03 01 00 00")
        assertEquals(XiberiaWireCodec.VOLUME_GET, captured.command)
        assertEquals("PLEN = 3, payload 01 00 00", 3, captured.payload.size)
        assertEquals(1, XiberiaWireCodec.parseVolume(captured))

        val command = XiberiaWireCodec.VOLUME_GET
        assertEquals("0 is a legal gear", 0, XiberiaWireCodec.parseVolume(frame(command, byteArrayOf(0x00))))
        assertEquals(
            "the vendor scale ends at 16",
            16,
            XiberiaWireCodec.parseVolume(frame(command, byteArrayOf(0x10))),
        )
        assertNull(
            "17 is outside the 0..16 scale",
            XiberiaWireCodec.parseVolume(frame(command, byteArrayOf(0x11))),
        )
        assertNull(
            "an empty payload carries no gear",
            XiberiaWireCodec.parseVolume(frame(command, ByteArray(0))),
        )
        assertEquals(
            "the 0x0603 report keeps the same first-byte rule",
            7,
            XiberiaWireCodec.parseVolume(frame(XiberiaWireCodec.VOLUME_REPORT, byteArrayOf(0x07))),
        )
    }

    @Test
    fun firmwarePayloadIsTheVendorAsciiString() {
        val payload = "V0.6.9".toByteArray(Charsets.US_ASCII)
        assertEquals(
            "0.6.9",
            XiberiaWireCodec.parseFirmwareVersion(frame(XiberiaWireCodec.VERSION_GET, payload)),
        )
    }

    @Test
    fun capturedGameModeAndVersionFramesDecode() {
        val gameMode = capturedFrame("FF 03 00 03 01 08 0C 02 02 01 00")
        assertEquals(XiberiaWireCodec.LOW_DELAY_GET, gameMode.command)
        assertEquals("payload 00 = game mode off", false, XiberiaWireCodec.parseGameMode(gameMode))

        val version = capturedFrame("FF 03 00 08 01 08 0D 01 02 06 56 30 2E 36 2E 39")
        assertEquals(XiberiaWireCodec.VERSION_GET, version.command)
        assertEquals("0.6.9", XiberiaWireCodec.parseFirmwareVersion(version))
    }

    @Test
    fun capturedSoundEffectReadReportsTheCurrentValue() {
        // Captured answer of the vendor app's read while the device sat in 降低漏音.
        val captured = capturedFrame("FF 03 00 03 01 08 08 04 02 01 0D")
        assertEquals(XiberiaWireCodec.SOUND_EFFECT_GET, captured.command)
        assertEquals(
            "payload 0D = 13 = reduce sound leakage",
            XiberiaSoundEffectFeatureState(XiberiaSoundEffectMode.LEAK_SUPPRESSION),
            XiberiaWireCodec.parseSoundEffect(captured),
        )

        val read = XiberiaWireCodec.SOUND_EFFECT_GET
        assertEquals(
            "payload 0E = 14 = spatial audio",
            XiberiaSoundEffectFeatureState(XiberiaSoundEffectMode.SPATIAL_AUDIO),
            XiberiaWireCodec.parseSoundEffect(frame(read, byteArrayOf(0x0E))),
        )
    }

    @Test
    fun soundEffectReadOutsideTheVendorDomainIsNoReading() {
        // 13/14 are the two modes; 00 is the device's own "nothing selected"; nothing else may
        // become a position.
        val read = XiberiaWireCodec.SOUND_EFFECT_GET
        listOf(1, 2, 12, 15, 0xFF).forEach { value ->
            assertNull(
                "value $value is not a sound-effect answer",
                XiberiaWireCodec.parseSoundEffect(frame(read, byteArrayOf(value.toByte())))?.mode,
            )
            assertNull(
                "value $value does not publish a state at all",
                XiberiaWireCodec.parseSoundEffect(frame(read, byteArrayOf(value.toByte()))),
            )
        }
        assertEquals(
            "payload 00 = 无选中: a state without a mode, not a missing reading",
            XiberiaSoundEffectFeatureState(mode = null),
            XiberiaWireCodec.parseSoundEffect(frame(read, byteArrayOf(0x00))),
        )
        assertNull(
            "an empty payload carries no value",
            XiberiaWireCodec.parseSoundEffect(frame(read, ByteArray(0))),
        )
        assertNull(
            "0x0803 is the write and never carries a position",
            XiberiaWireCodec.parseSoundEffect(
                frame(XiberiaWireCodec.SOUND_EFFECT_SET, byteArrayOf(0x0E)),
            ),
        )
        assertNull(
            "another command number is never a sound-effect answer",
            XiberiaWireCodec.parseSoundEffect(
                frame(XiberiaWireCodec.LOW_DELAY_GET, byteArrayOf(0x0D)),
            ),
        )
    }

    /** The `00` answer must still publish the state, because that is what unlocks the card slot. */
    @Test
    fun soundEffectReadOfZeroPublishesAStateWithoutAMode() {
        val session = XiberiaProtocolSession()
        assertEquals(
            listOf(XiberiaSoundEffectFeatureState(mode = null)),
            session.offer(
                XiberiaWireCodec.frame(XiberiaWireCodec.SOUND_EFFECT_GET, byteArrayOf(0x00)),
            ).soundEffectStates(),
        )
    }

    @Test
    fun soundEffectWriteCarriesTheVendorKeys() {
        assertEquals(13, XiberiaSoundEffectMode.LEAK_SUPPRESSION.vendorValue)
        assertEquals(14, XiberiaSoundEffectMode.SPATIAL_AUDIO.vendorValue)
        assertEquals(XiberiaSoundEffectMode.SPATIAL_AUDIO, XiberiaSoundEffectMode.ofVendorValue(14))
        assertNull("1 is not a mode of this domain", XiberiaSoundEffectMode.ofVendorValue(1))

        // Byte-for-byte the frame the vendor app emits for "降低漏音".
        assertEquals(
            "FF 03 00 07 01 08 08 03 00 01 0D 00 00 00 00",
            XiberiaWireCodec.setSoundEffect(XiberiaSoundEffectMode.LEAK_SUPPRESSION).toXiberiaHex(),
        )
        // …and the one for "空间音效".
        assertEquals(
            "FF 03 00 07 01 08 08 03 00 01 0E 00 00 00 00",
            XiberiaWireCodec.setSoundEffect(XiberiaSoundEffectMode.SPATIAL_AUDIO).toXiberiaHex(),
        )

        val leak = XiberiaWireCodec.setSoundEffect(XiberiaSoundEffectMode.LEAK_SUPPRESSION)
        assertEquals("command 0x0803", 0x08, leak[6].toInt() and 0xFF)
        assertEquals(0x03, leak[7].toInt() and 0xFF)
        assertEquals("one payload byte", 1, leak[9].toInt() and 0xFF)
        assertEquals("13 = 降低漏音", 13, leak[10].toInt() and 0xFF)
    }

    @Test
    fun soundEffectQueryIsTheVendorReadFrame() {
        assertEquals(
            "FF 03 00 07 01 08 08 04 00 00 00 00 00 00 00",
            XiberiaWireCodec.querySoundEffect.toXiberiaHex(),
        )
        assertEquals(XiberiaWireCodec.SOUND_EFFECT_GET, 0x0804)
        assertEquals(XiberiaWireCodec.SOUND_EFFECT_SET, 0x0803)
    }

    @Test
    fun soundEffectReadPublishesTheReportedMode() {
        val session = XiberiaProtocolSession()
        assertEquals(
            listOf(XiberiaSoundEffectFeatureState(XiberiaSoundEffectMode.LEAK_SUPPRESSION)),
            session.offer(
                XiberiaWireCodec.frame(XiberiaWireCodec.SOUND_EFFECT_GET, byteArrayOf(0x0D)),
            ).soundEffectStates(),
        )
        assertEquals(
            "a later read overwrites the position, exactly like the other read-driven features",
            listOf(XiberiaSoundEffectFeatureState(XiberiaSoundEffectMode.SPATIAL_AUDIO)),
            session.offer(
                XiberiaWireCodec.frame(XiberiaWireCodec.SOUND_EFFECT_GET, byteArrayOf(0x0E)),
            ).soundEffectStates(),
        )
    }

    @Test
    fun soundEffectWritePublishesNothingUntilTheReadbackArrives() {
        val session = XiberiaProtocolSession()
        val frames = session.encode(
            XiberiaControlRequest.SetSoundEffectMode(XiberiaSoundEffectMode.SPATIAL_AUDIO),
        )
        assertEquals(
            listOf(
                "FF 03 00 07 01 08 08 03 00 01 0E 00 00 00 00",
            ),
            frames.map(ByteArray::toXiberiaHex),
        )
        assertEquals(
            "the readback is what publishes the position",
            listOf(XiberiaWireCodec.SOUND_EFFECT_GET),
            session.readback(
                XiberiaControlRequest.SetSoundEffectMode(XiberiaSoundEffectMode.SPATIAL_AUDIO),
            ).map { bytes -> ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF) },
        )
        assertEquals(
            listOf(XiberiaSoundEffectFeatureState(XiberiaSoundEffectMode.SPATIAL_AUDIO)),
            session.offer(
                XiberiaWireCodec.frame(XiberiaWireCodec.SOUND_EFFECT_GET, byteArrayOf(0x0E)),
            ).soundEffectStates(),
        )
    }

    @Test
    fun soundEffectReadWithoutTheVendorValuePublishesNothing() {
        val session = XiberiaProtocolSession()
        assertTrue(
            "01 is not a mode of this domain, so the slots stay closed",
            session.offer(
                XiberiaWireCodec.frame(XiberiaWireCodec.SOUND_EFFECT_GET, byteArrayOf(0x01)),
            ).soundEffectStates().isEmpty(),
        )
        assertTrue(
            "an empty payload carries no mode either",
            session.offer(
                XiberiaWireCodec.frame(XiberiaWireCodec.SOUND_EFFECT_GET, ByteArray(0)),
            ).soundEffectStates().isEmpty(),
        )
    }

    @Test
    fun gameModeTreatsOneAndTwoAsEnabled() {
        val command = XiberiaWireCodec.LOW_DELAY_GET
        assertEquals(false, XiberiaWireCodec.parseGameMode(frame(command, byteArrayOf(0x00))))
        assertEquals(true, XiberiaWireCodec.parseGameMode(frame(command, byteArrayOf(0x01))))
        assertEquals(
            "the vendor rewrites a reported 2 into 1",
            true,
            XiberiaWireCodec.parseGameMode(frame(command, byteArrayOf(0x02))),
        )
        assertNull(XiberiaWireCodec.parseGameMode(frame(command, byteArrayOf(0x03))))
    }

    @Test
    fun multipointWriteIsTheVendorBooleanFrame() {
        assertEquals(
            "FF 03 00 07 01 08 0E 0B 00 01 01 00 00 00 00",
            XiberiaWireCodec.setMultipoint(true).toXiberiaHex(),
        )
        assertEquals(
            "FF 03 00 07 01 08 0E 0B 00 01 00 00 00 00 00",
            XiberiaWireCodec.setMultipoint(false).toXiberiaHex(),
        )
        assertEquals(
            "FF 03 00 07 01 08 0E 0C 00 00 00 00 00 00 00",
            XiberiaWireCodec.queryMultipoint.toXiberiaHex(),
        )
        assertEquals(XiberiaWireCodec.MULTIPOINT_SET, 0x0E0B)
        assertEquals(XiberiaWireCodec.MULTIPOINT_GET, 0x0E0C)
    }

    @Test
    fun multipointReadPublishesTheReportedPosition() {
        val read = XiberiaWireCodec.MULTIPOINT_GET
        assertEquals(true, XiberiaWireCodec.parseMultipoint(frame(read, byteArrayOf(0x01))))
        assertEquals(false, XiberiaWireCodec.parseMultipoint(frame(read, byteArrayOf(0x00))))
        listOf(0x02, 0x03, 0xFF).forEach { value ->
            assertNull(
                "value $value is not the vendor boolean",
                XiberiaWireCodec.parseMultipoint(frame(read, byteArrayOf(value.toByte()))),
            )
        }
        assertNull(
            "an empty payload carries no position",
            XiberiaWireCodec.parseMultipoint(frame(read, ByteArray(0))),
        )
        assertNull(
            "0x0E0B is the write and never carries a position",
            XiberiaWireCodec.parseMultipoint(
                frame(XiberiaWireCodec.MULTIPOINT_SET, byteArrayOf(0x01)),
            ),
        )

        val session = XiberiaProtocolSession()
        assertEquals(
            "the read publishes the switch position, exactly like the game mode",
            listOf(true),
            session.offer(
                XiberiaWireCodec.frame(XiberiaWireCodec.MULTIPOINT_GET, byteArrayOf(0x01)),
            ).multipointStates(),
        )
    }

    private fun frame(command: Int, payload: ByteArray): XiberiaWireCodec.Frame =
        XiberiaWireCodec.Frame(command = command, payload = payload)

    /** Multipoint values one inbound frame published, in order. */
    private fun List<ProtocolEvent>.multipointStates(): List<Boolean> =
        filterIsInstance<ProtocolEvent.FeatureStateChanged>()
            .mapNotNull { event -> (event.state as? XiberiaMultipointFeatureState)?.enabled }

    /**
     * Sound-effect values one inbound frame published, in order.
     *
     * A frame that publishes nothing — an undocumented payload, or a frame of another command —
     * yields an empty list, which is what the "no reading" expectations assert.
     */
    private fun List<ProtocolEvent>.soundEffectStates(): List<XiberiaSoundEffectFeatureState> =
        filterIsInstance<ProtocolEvent.FeatureStateChanged>()
            .mapNotNull { event -> event.state as? XiberiaSoundEffectFeatureState }

    /**
     * Decodes one captured `FF 03 …` frame exactly as the session does.
     *
     * The hex is split on spaces, so a captured line can be pasted unchanged.
     */
    private fun capturedFrame(hex: String): XiberiaWireCodec.Frame {
        val bytes = hex.trim().split(' ').map { pair -> pair.toInt(radix = 16).toByte() }
        val frames = XiberiaWireCodec.Decoder().offer(bytes.toByteArray())
        assertEquals("exactly one captured frame must decode", 1, frames.size)
        return frames.single()
    }
}
