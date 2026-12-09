package dev.hyperears.integration

/**
 * Frame layout and command numbers of the CCHIP private protocol used by the XIBERIA MC20.
 *
 * The description of every field comes from `com.cchip.desheng` 1.9.29
 * (`Protocol.packData`/`parseReceiveData`) and is written up in `docs/xiberia-mc20-protocol.md`.
 * The frame carries no checksum and no sequence number. Byte `[8]` is a direction byte: every
 * captured device → phone frame carries `0x02`, while this codec writes `0x00`. The vendor parser
 * ignores that byte and so does the decoder, so the codec only validates what the vendor parser
 * validates: the three header bytes, the length relationship and the payload length. Bytes the
 * vendor parser ignores are never treated as evidence.
 */
internal object XiberiaWireCodec {
    const val HEAD_0 = 0xFF
    const val HEAD_1 = 0x03
    const val HEAD_2 = 0x00

    /** Constant `TAG0`/`TAG1` values every vendor-written frame carries; the parser ignores them. */
    const val TAG_0 = 0x01
    const val TAG_1 = 0x08

    /** Constant `FLAG` value of vendor-written frames; its meaning is unknown and unread. */
    const val FLAG = 0x00

    /** Bytes before the payload: `FF 03 00 LEN TAG0 TAG1 CMD_H CMD_L FLAG PLEN`. */
    const val HEADER_SIZE = 10

    /** `CommandConstant.BASE_SEND_PACKET_SIZE`: the vendor sender never emits a shorter frame. */
    const val MIN_FRAME_SIZE = 15

    /** `LEN` counts everything after the first eight bytes, so one frame holds at most 253 bytes. */
    const val MAX_PAYLOAD_SIZE = 253

    /** Reported as the `UnknownFrame.vendor` tag; it is the constant `TAG0`/`TAG1` pair. */
    val VENDOR_TAG = (TAG_0 shl 8) or TAG_1

    const val BATTERY_INFO_GET = 0x0A11
    const val BATTERY_INFO_REPORT = 0x0A12
    const val VOLUME_SET = 0x0601
    const val VOLUME_GET = 0x0602
    const val VOLUME_REPORT = 0x0603

    /*
     * The low-latency group of the card's first slot; the sound-effect pair and the multipoint
     * pair follow below. `REPORT` commands are only ever received; the session never writes them.
     */
    const val LOW_DELAY_SET = 0x0C01
    const val LOW_DELAY_GET = 0x0C02
    const val LOW_DELAY_REPORT = 0x0C03
    const val VERSION_GET = 0x0D01

    /*
     * The sound-effect pair is `0x0803` (write) / `0x0804` (read), taken from the frames the vendor
     * app itself emits — see `docs/xiberia-mc20-protocol.md` §6 and §7.4.1:
     *
     * ```text
     * write "空间音效": FF 03 00 07 01 08 08 03 00 01 0E 00 00 00 00
     * write "降低漏音": FF 03 00 07 01 08 08 03 00 01 0D 00 00 00 00
     * read current  : FF 03 00 07 01 08 08 04 00 00 00 00 00 00 00
     * read answer   : FF 03 00 03 01 08 08 04 02 01 0D
     * ```
     *
     * The write payload is a single vendor value (`13` = reduce sound leakage, `14` = spatial
     * audio) and the read answer carries that same value as its first payload byte, so one
     * constant pair describes both directions. The state is published from the read value exactly
     * like every other feature of this session.
     *
     * The `0x0E0D` / `0x0E0E` pair this file used to write belongs to a *different* family: it
     * acknowledges a write with one result byte and never reports a position (a captured `0x0E0D`
     * write of `02` was acknowledged with `01` while the device kept its mode). It does not control
     * these two modes on this device and is no longer used anywhere.
     *
     * No `REPORT` command of this family is known, so the session never listens for one and such a
     * frame stays an `UnknownFrame`.
     */
    const val SOUND_EFFECT_SET = 0x0803
    const val SOUND_EFFECT_GET = 0x0804

    /**
     * Reduce sound leakage — the *off* position of the card switch, i.e. the vendor key `LY`.
     *
     * `13` is the byte the vendor app writes for "降低漏音"
     * (`FF 03 00 07 01 08 08 03 00 01 0D 00 00 00 00`) and the byte a captured `0x0804` read
     * answers with while the device sits in that mode
     * (`FF 03 00 03 01 08 08 04 02 01 0D`, payload `0D`). Write and read share that domain, so one
     * constant describes both directions.
     */
    const val SOUND_EFFECT_LEAK_SUPPRESSION = 13

    /**
     * Spatial audio — the *on* position of the card switch, i.e. the vendor key `KJ`.
     *
     * `14` is the byte the vendor app writes for "空间音效"
     * (`FF 03 00 07 01 08 08 03 00 01 0E 00 00 00 00`); the `0x0804` read reports it the same
     * way.
     */
    const val SOUND_EFFECT_SPATIAL = 14

    /**
     * "Neither sound-effect entry is active", as the `0x0804` **read** reports it.
     *
     * The device does not answer that read consistently: alongside the two documented values it
     * sometimes reports `00`, which is not a third mode but the vendor's own "nothing selected"
     * state (the vendor page sends the user back to the equaliser page in that situation). It is
     * therefore accepted as a legal answer — the session publishes
     * [XiberiaSoundEffectFeatureState] with `mode = null` — while it never appears on the write
     * side: `0x0803` only ever carries `13`／`14`, so there is no write counterpart here.
     */
    const val SOUND_EFFECT_NONE = 0

    /*
     * The multipoint ("双设备") pair: `0x0E0B` writes one byte (`1` on ／ `0` off) and `0x0E0C`
     * reports the current position in its first payload byte. Turning the feature off is the
     * vendor app's former 「切换设备」 gesture (`0x0E0B 00` then `0x0E0B 01`): it drops the second
     * host and keeps only this phone. HyperEars exposes the switch itself, so the state is
     * readable in both directions instead of being an unobservable one-shot action.
     *
     * ```text
     * write 双设备开: FF 03 00 07 01 08 0E 0B 00 01 01 00 00 00 00
     * write 双设备关: FF 03 00 07 01 08 0E 0B 00 01 00 00 00 00 00
     * read current  : FF 03 00 07 01 08 0E 0C 00 00 00 00 00 00 00
     * read answer   : FF 03 00 03 01 08 0E 0C 02 01 01
     * ```
     *
     * The write/read payload is the vendor's own boolean domain `0`／`1`; any other answer byte is
     * rejected instead of being coerced into a switch position.
     */
    const val MULTIPOINT_SET = 0x0E0B
    const val MULTIPOINT_GET = 0x0E0C

    /*
     * Read-only commands of the diagnostic probe. Both are `GET`-only, so the probe can never
     * toggle a device setting.
     */
    const val INFO_GET = 0x0200
    const val MODE_GET = 0x0902

    /** Success value of the shared result byte (`0x0A01`-family layout, `0x0602` read). */
    const val RESULT_OK = 0

    /**
     * Battery pair layout, one `(flag, percentage)` pair per component.
     *
     * `flag` is a **charging marker only**: `0` = not charging, `1` = charging and `0xFF` =
     * "charging state not reported". It never decides whether the pair carries a level, because
     * the captured case slot is exactly `FF 64` — an absent charging state next to a real 100 %.
     * Every other flag value is still treated as an unreadable pair.
     *
     * A percentage is only published inside [MIN_PERCENT]..[MAX_PERCENT]; `0` is the vendor
     * default for "not measured", so a pair whose level byte is `0` (or whose level byte was not
     * received at all) still carries no reading.
     */
    const val CHARGING_OFF = 0
    const val CHARGING_ON = 1
    const val CHARGING_UNKNOWN = 0xFF
    const val MIN_PERCENT = 1
    const val MAX_PERCENT = 100

    /** Payload length of the documented `0x0A11` layout: three `(flag, percentage)` pairs. */
    const val DOCUMENTED_BATTERY_PAYLOAD_SIZE = 6

    val queryBattery: ByteArray get() = frame(BATTERY_INFO_GET)

    /** Read-only `0x0602`; the volume gear has no control any more (see `telemetryQueries`). */
    val queryVolume: ByteArray get() = frame(VOLUME_GET)
    val queryGameMode: ByteArray get() = frame(LOW_DELAY_GET)
    val querySoundEffect: ByteArray get() = frame(SOUND_EFFECT_GET)
    val queryMultipoint: ByteArray get() = frame(MULTIPOINT_GET)
    val queryFirmware: ByteArray get() = frame(VERSION_GET)

    fun setGameMode(enabled: Boolean): ByteArray =
        frame(LOW_DELAY_SET, byteArrayOf((if (enabled) 1 else 0).toByte()))

    /**
     * Encodes the multipoint switch on `0x0E0B`: one byte, `1` = allow a second host, `0` = drop
     * it and keep only this phone.
     */
    fun setMultipoint(enabled: Boolean): ByteArray =
        frame(MULTIPOINT_SET, byteArrayOf((if (enabled) 1 else 0).toByte()))

    /**
     * Encodes one sound-effect selection on `0x0803`: a single vendor byte, `13` = reduce sound
     * leakage and `14` = spatial audio.
     *
     * Captured frames of the vendor app itself carry exactly this shape, so the codec reproduces
     * them byte for byte:
     *
     * ```text
     * 降低漏音: FF 03 00 07 01 08 08 03 00 01 0D 00 00 00 00
     * 空间音效: FF 03 00 07 01 08 08 03 00 01 0E 00 00 00 00
     * ```
     *
     * The value is read straight from [XiberiaSoundEffectMode.vendorValue], so a caller can only
     * ever write the two values the sound-effect page offers.
     */
    fun setSoundEffect(mode: XiberiaSoundEffectMode): ByteArray =
        frame(SOUND_EFFECT_SET, byteArrayOf(mode.vendorValue.toByte()))

    /**
     * Builds one vendor frame: `total = max(15, payload + 10)`, `LEN = total - 8`.
     *
     * An empty payload still produces the full 15 bytes the vendor sender emits, with `LEN = 7`,
     * `PLEN = 0` and five zero pad bytes.
     */
    fun frame(command: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(command in 0..0xFFFF) { "Command numbers are 16 bit" }
        require(payload.size <= MAX_PAYLOAD_SIZE) { "Payload exceeds the frame length field" }
        val total = maxOf(MIN_FRAME_SIZE, HEADER_SIZE + payload.size)
        val bytes = ByteArray(total)
        bytes[0] = HEAD_0.toByte()
        bytes[1] = HEAD_1.toByte()
        bytes[2] = HEAD_2.toByte()
        bytes[3] = (total - 8).toByte()
        bytes[4] = TAG_0.toByte()
        bytes[5] = TAG_1.toByte()
        bytes[6] = (command shr 8).toByte()
        bytes[7] = command.toByte()
        bytes[8] = FLAG.toByte()
        bytes[9] = payload.size.toByte()
        payload.copyInto(bytes, destinationOffset = HEADER_SIZE)
        return bytes
    }

    /**
     * One validated inbound frame. The pad bytes after the payload are discarded; [raw] keeps the
     * complete frame exactly as received so diagnostics can print it without re-encoding.
     */
    class Frame(
        val command: Int,
        val payload: ByteArray,
        val raw: ByteArray = ByteArray(0),
    )

    /** One component the received payload really carries, never an invented placeholder. */
    class BatteryComponent(
        val percent: Int,
        val charging: Boolean,
    )

    /**
     * One decoded battery response.
     *
     * A TWS that ships with a charging case reports up to three components: the left bud, the
     * right bud and the case. A component the frame does not carry stays `null`, so the runtime
     * never publishes a level the device did not send. `overall` is deliberately left unavailable:
     * a filled aggregate would collapse the platform's left/right/case projection back into one
     * single-battery value.
     */
    class BatteryState(
        val left: BatteryComponent? = null,
        val right: BatteryComponent? = null,
        val case: BatteryComponent? = null,
    ) {
        /** True when at least one component was decoded, i.e. when the frame is worth publishing. */
        val anyComponent: Boolean get() = left != null || right != null || case != null

        fun toEarbudBattery(): EarbudBattery = EarbudBattery(
            left = left.toReading(),
            right = right.toReading(),
            case = case.toReading(),
        )

        /** A missing component keeps `percent = null`, which MiLink projects as "no reading". */
        private fun BatteryComponent?.toReading(): BatteryReading =
            BatteryReading(percent = this?.percent, charging = this?.charging == true)
    }

    /**
     * Battery response of `0x0A11` (read) and `0x0A12` (report).
     *
     * The layout repeats one `(charging flag, percentage)` pair per component, with the payload
     * starting at frame offset `[10]`:
     *
     * ```text
     * [0] left charging   [1] left %   [2] right charging   [3] right %   [4] case charging   [5] case %
     * ```
     *
     * Two captured MC20 answers to the `0x0A11` read (the device echoes the request's command
     * number and sets the direction byte `[8] = 02`), decoded by this parser:
     *
     * ```text
     * A: FF 03 00 08 01 08 0A 11 02 06 00 39 00 00 FF 57
     *                                     ^^ ^^ ^^ ^^ ^^ ^^
     *                                     |  |  |  |  |  +- [5] case level      0x57 = 87 %
     *                                     |  |  |  |  +---- [4] case flag       0xFF = charging unknown
     *                                     |  |  |  +------- [3] right level     0x00 = no reading
     *                                     |  |  +---------- [2] right flag      0x00
     *                                     |  +------------- [1] left level      0x39 = 57 %
     *                                     +---------------- [0] left flag       0x00 = not charging
     *
     * B: FF 03 00 08 01 08 0A 11 02 06 00 00 00 5F FF 64
     *                                     ^^ ^^ ^^ ^^ ^^ ^^
     *                                     |  |  |  |  |  +- [5] case level      0x64 = 100 %
     *                                     |  |  |  |  +---- [4] case flag       0xFF = charging unknown
     *                                     |  |  |  +------- [3] right level     0x5F = 95 %
     *                                     |  |  +---------- [2] right flag      0x00
     *                                     |  +------------- [1] left level      0x00 = no reading
     *                                     +---------------- [0] left flag       0x00 = not charging
     * ```
     *
     * Frame A therefore publishes the left bud at 57 % and the case at 87 %, frame B the right bud
     * at 95 % and the case at 100 %: a `0` percentage is the vendor default for "not measured" and
     * a `0xFF` flag is only the "charging state not reported" marker of the case slot, so it no
     * longer drops the level next to it. Both frames are the calibration cases in
     * `docs/xiberia-mc20-protocol.md` §4.1.
     *
     * The vendor parser also accepts the longer layout of the `0x0A01`/`0x0A02` family, whose
     * payload starts with a result byte and shifts every pair by one. A device may answer `0x0A11`
     * in that shape too, so the shifted layout is retried after the documented one — but only for a
     * payload longer than the six bytes of the documented layout, and only when the shift itself
     * looks plausible (`[0] == 0` result byte, legal flag in `[1]`). A six-byte payload is never
     * re-read shifted, because that would let a leading `0` flag invent a component out of the
     * neighbouring percentage byte.
     *
     * Fault tolerance: the payload may be exactly 6 bytes, longer, or too short for its trailing
     * components. A pair whose percentage byte is beyond the received length, whose charging flag
     * is neither `0`, `1` nor `0xFF`, or whose percentage is outside `1..100` is simply absent, so
     * a partial report publishes the components it really carries and never a fabricated `0`.
     */
    fun parseBattery(frame: Frame): BatteryState? {
        if (frame.command != BATTERY_INFO_GET && frame.command != BATTERY_INFO_REPORT) return null
        val payload = frame.payload
        batteryComponents(payload, base = 0)?.let { return it }
        val shiftable = payload.size > DOCUMENTED_BATTERY_PAYLOAD_SIZE &&
            payload[0].unsigned() == RESULT_OK
        if (shiftable) batteryComponents(payload, base = 1)?.let { return it }
        return null
    }

    /** Reads the three component slots of one payload; `null` when none of them is usable. */
    private fun batteryComponents(payload: ByteArray, base: Int): BatteryState? {
        val state = BatteryState(
            left = batteryComponent(payload, index = base),
            right = batteryComponent(payload, index = base + 2),
            case = batteryComponent(payload, index = base + 4),
        )
        return state.takeIf(BatteryState::anyComponent)
    }

    /**
     * One `(flag, percentage)` pair; `null` means the device did not report that component.
     *
     * The flag byte is read as a charging marker only. `0xFF` is the observed "charging state not
     * reported" value — the captured case slot `FF 64` pairs it with a real 100 % — so it is
     * published as *not charging* instead of dropping the level with it. A flag outside
     * `0`/`1`/`0xFF`, a missing level byte or a level outside [MIN_PERCENT]..[MAX_PERCENT] still
     * means "this component carries no reading", so no level is ever invented.
     */
    private fun batteryComponent(payload: ByteArray, index: Int): BatteryComponent? {
        if (payload.size <= index + 1) return null
        val charging = when (payload[index].unsigned()) {
            CHARGING_OFF -> false
            CHARGING_ON -> true
            // Unknown charging state: keep the level, never claim the component is charging.
            CHARGING_UNKNOWN -> false
            // Every other undocumented flag value still leaves the pair unreadable.
            else -> return null
        }
        val percent = payload[index + 1].unsigned()
            .takeIf { it in MIN_PERCENT..MAX_PERCENT }
            ?: return null
        return BatteryComponent(percent = percent, charging = charging)
    }


    /**
     * Volume gear of the `0x0602` read and the `0x0603` report: the **first** payload byte.
     *
     * Captured `0x0602` answer:
     *
     * ```text
     * FF 03 00 05 01 08 06 02 02 03 01 00 00   →   payload `01 00 00`, gear = 1
     * ```
     *
     * The gear therefore sits at payload `[0]`, not at the third byte of the `result, reserved,
     * gear` layout the vendor `parseVolumeGear` reading suggested; the two trailing bytes were
     * `00 00` in that frame and are ignored. Only `0..16` is accepted, so a frame that answers with
     * anything else leaves the control closed instead of being coerced into a gear.
     */
    fun parseVolume(frame: Frame): Int? = when (frame.command) {
        VOLUME_GET, VOLUME_REPORT -> frame.payload.firstOrNull()
            ?.unsigned()
            ?.takeIf { it in XiberiaVolumeFeatureState.MIN_GEAR..XiberiaVolumeFeatureState.MAX_GEAR }

        else -> null
    }

    /**
     * Low-latency switch of `0x0C02` (read) and `0x0C03` (report).
     *
     * The vendor rewrites a reported `2` into `1`, so both values mean "enabled"; any other value
     * is rejected instead of being coerced into a switch position.
     */
    fun parseGameMode(frame: Frame): Boolean? = when (frame.command) {
        LOW_DELAY_GET, LOW_DELAY_REPORT -> frame.payload.firstOrNull()?.unsigned()?.toGameMode()
        else -> null
    }

    /**
     * Multipoint switch reported by the `0x0E0C` read.
     *
     * The first payload byte is the vendor boolean: `1` = a second host may join, `0` = only this
     * phone. Any other byte (or an empty payload) means "no reading" and publishes nothing, so the
     * card slot stays greyed out instead of guessing a position. `0x0E0B` is the write half and its
     * answer is never read as a position — the `0x0E0C` readback confirms a write, exactly like the
     * game-mode pair.
     */
    fun parseMultipoint(frame: Frame): Boolean? = when (frame.command) {
        MULTIPOINT_GET -> when (frame.payload.firstOrNull()?.unsigned()) {
            0 -> false
            1 -> true
            else -> null
        }

        else -> null
    }

    /**
     * Sound-effect reading reported by the `0x0804` read.
     *
     * Captured answer of the vendor app's own read while the device sat in "降低漏音":
     *
     * ```text
     * FF 03 00 03 01 08 08 04 02 01 0D   →   payload `0D` = 13 = reduce sound leakage
     * ```
     *
     * The first payload byte is the *current value*, in the same `13`/`14` domain the `0x0803`
     * write uses, so the published position is the device's own statement instead of an optimistic
     * guess.
     *
     * A real device also answers this read with `00` between mode changes. That is the vendor's own
     * "neither entry is active" state, so it is accepted as evidence: the returned state carries
     * `mode = null`, which keeps the card slot unlocked (the device did answer) while highlighting
     * nothing. The distinction matters — an empty payload or any other byte is "no reading" and
     * returns `null` here, so nothing is published and the slot stays closed and greyed out.
     *
     * `0x0803` is a write and its answer is never read as a position — the read is what confirms a
     * write, exactly like the game-mode pair.
     */
    fun parseSoundEffect(frame: Frame): XiberiaSoundEffectFeatureState? = when (frame.command) {
        SOUND_EFFECT_GET -> frame.payload.firstOrNull()
            ?.unsigned()
            ?.let { value -> soundEffectState(value) }

        else -> null
    }

    /** One `0x0804` payload byte as a state, or `null` when it is not a documented answer. */
    private fun soundEffectState(value: Int): XiberiaSoundEffectFeatureState? = when (value) {
        SOUND_EFFECT_NONE -> XiberiaSoundEffectFeatureState(mode = null)
        else -> XiberiaSoundEffectMode.ofVendorValue(value)
            ?.let { mode -> XiberiaSoundEffectFeatureState(mode) }
    }

    /**
     * Firmware version of `0x0D01`.
     *
     * Real MC20 response, payload `56 30 2E 36 2E 39`, is the ASCII text `V0.6.9`: the vendor sends
     * the version as a printable string, not as three binary segments. A payload that reads as
     * `V`-prefixed digits and dots is therefore returned as text.
     *
     * Frames that do not match that shape keep the vendor's segment read of payload bytes `[1]`,
     * `[3]` and `[5]`. That branch stays an inference — a multi-digit segment cannot be expressed
     * by it — but it is what the decompiled vendor code does.
     */
    fun parseFirmwareVersion(frame: Frame): String? {
        if (frame.command != VERSION_GET) return null
        val payload = frame.payload
        asciiVersion(payload)?.let { version -> return version }
        if (payload.size < 6) return null
        val segments = listOf(payload[1], payload[3], payload[5])
            .map { segment -> segment.unsigned().versionSegment() }
        if (segments.any { segment -> segment == null }) return null
        return segments.filterNotNull().joinToString(separator = ".")
    }

    /**
     * `V0.6.9` / `0.6.9` style payload, or `null` when the bytes are not that shape.
     *
     * Only digits, dots and the optional leading `V` are accepted, so a binary payload can never
     * be turned into a version string.
     */
    private fun asciiVersion(payload: ByteArray): String? {
        val end = payload.indexOfLast { byte -> byte.unsigned() != 0 } + 1
        if (end <= 0) return null
        val text = String(payload, 0, end, Charsets.US_ASCII).removePrefix("V")
        if (text.isEmpty() || text.first() !in '0'..'9') return null
        if (text.any { character -> character != '.' && character !in '0'..'9' }) return null
        return text.takeIf { version -> version.last() in '0'..'9' }
    }

    private fun Int.toGameMode(): Boolean? = when (this) {
        0 -> false
        1, 2 -> true
        else -> null
    }

    private fun Int.versionSegment(): String? = when (this) {
        in '0'.code..'9'.code -> (this - '0'.code).toString()
        in 0..99 -> toString()
        else -> null
    }

    /**
     * Stream decoder for the RFCOMM byte stream.
     *
     * The vendor parser cuts one frame with `LEN + 8` and recursively parses the remainder, so a
     * read may contain several frames, a partial frame, or both. Leading bytes that cannot start a
     * valid header are skipped one at a time instead of discarding the whole buffer.
     */
    class Decoder {
        private var buffer = ByteArray(0)

        fun offer(bytes: ByteArray): List<Frame> {
            if (bytes.isEmpty()) return emptyList()
            buffer += bytes
            val frames = mutableListOf<Frame>()
            var offset = 0
            while (buffer.size - offset >= HEADER_SIZE) {
                if (!hasHeader(offset)) {
                    offset++
                    continue
                }
                val total = unsignedAt(offset + 3) + 8
                if (total < HEADER_SIZE || total > HEADER_SIZE + MAX_PAYLOAD_SIZE) {
                    offset++
                    continue
                }
                if (buffer.size - offset < total) break
                val payloadSize = unsignedAt(offset + 9)
                if (HEADER_SIZE + payloadSize > total) {
                    offset++
                    continue
                }
                frames += Frame(
                    command = (unsignedAt(offset + 6) shl 8) or unsignedAt(offset + 7),
                    payload = buffer.copyOfRange(offset + HEADER_SIZE, offset + HEADER_SIZE + payloadSize),
                    raw = buffer.copyOfRange(offset, offset + total),
                )
                offset += total
            }
            buffer = if (offset >= buffer.size) ByteArray(0) else buffer.copyOfRange(offset, buffer.size)
            return frames
        }

        fun reset() {
            buffer = ByteArray(0)
        }

        private fun hasHeader(offset: Int): Boolean =
            buffer[offset] == HEAD_0.toByte() &&
                buffer[offset + 1] == HEAD_1.toByte() &&
                buffer[offset + 2] == HEAD_2.toByte()

        private fun unsignedAt(index: Int): Int = buffer[index].toInt() and 0xFF
    }

    private fun Byte.unsigned(): Int = toInt() and 0xFF
}

/**
 * Receives one protocol-diagnostic line and forwards it to the host's existing debug log.
 *
 * The integration module owns no logger. The hosting module passes in a reference to the log it
 * already uses (`ModuleLog.debug`), so probe output keeps that log's tag, gate and export path
 * instead of opening a second logging mechanism.
 */
fun interface ProtocolDiagnosticsSink {
    fun debug(component: String, message: String)
}

/** One read-only request of the XIBERIA probe plan. */
internal class XiberiaProbeStep(
    val command: Int,
    val label: String,
) {
    init {
        require(command in 0..0xFFFF) { "Command numbers are 16 bit" }
        require(label.isNotBlank()) { "Probe steps need a label" }
    }

    /** `cmd=0x0A11` column every probe line starts with. */
    fun header(): String = "cmd=0x%04X".format(command)
}

/**
 * Read-only probe of the remaining CCHIP command surface of one MC20.
 *
 * The list holds `GET` commands only. Every vendor `SET` command — low latency (`0x0C01`),
 * sound effect (`0x0803`), volume (`0x0601`), EQ enable (`0x0801`), EQ mode (`0x0802`), custom EQ
 * gains (`0x0806`), noise mode (`0x0B01`), noise style (`0x0E1F`), multipoint (`0x0E0B`), reset
 * (`0x0100`), rename (`0x0500`), find-my-buds (`0x0401`/`0x0402`) and the whole OTA path — is
 * intentionally absent: probing must never change device state.
 *
 * The plan also carries no read of a control the card no longer renders (the former EQ and
 * call-noise reads are gone with those options). `0x0804` stays in the list: it is
 * the read half of the sound-effect pair behind the `空间音效` slot and the only source of the
 * `xiberia.sound_effect` value (see `docs/xiberia-mc20-protocol.md` §6 and §7.4.1). The
 * multipoint read `0x0E0C` is deliberately not repeated here: it is already part of the regular
 * telemetry batch that every session sends, so probing it would only duplicate that line.
 *
 * The plan is diagnostic-only and runs at most once per session, and only when the host supplies
 * a [ProtocolDiagnosticsSink] (itself gated by the module's detailed-logging setting).
 */
internal object XiberiaProbePlan {
    /** Log component of every probe line; it stays greppable in the module log. */
    const val COMPONENT = "XiberiaProbe"

    /** Ordered read-only requests; `0x0804` reads the current sound-effect value. */
    val steps: List<XiberiaProbeStep> = listOf(
        XiberiaProbeStep(XiberiaWireCodec.INFO_GET, "info"),
        XiberiaProbeStep(XiberiaWireCodec.BATTERY_INFO_GET, "battery"),
        XiberiaProbeStep(XiberiaWireCodec.BATTERY_INFO_REPORT, "battery.report"),
        XiberiaProbeStep(XiberiaWireCodec.VERSION_GET, "version"),
        XiberiaProbeStep(XiberiaWireCodec.MODE_GET, "mode"),
        XiberiaProbeStep(XiberiaWireCodec.LOW_DELAY_GET, "low_latency"),
        XiberiaProbeStep(XiberiaWireCodec.SOUND_EFFECT_GET, "sound_effect"),
        XiberiaProbeStep(XiberiaWireCodec.VOLUME_GET, "volume"),
    )

    /** One empty-payload frame per step; every probe request is a read. */
    val frames: List<ByteArray> get() = steps.map { XiberiaWireCodec.frame(it.command) }
}

/**
 * One pass over [XiberiaProbePlan].
 *
 * Only the first response per command is reported; a repeated report from the device would
 * otherwise flood the log. [finish] closes the pass: unanswered commands are reported as
 * `rx=none` and one `done ok=N none=M` line closes it, either because every command answered or
 * because the session ended. The session owns no timer, so a silent device ends the pass with
 * the session instead of a per-command timeout.
 */
internal class XiberiaProbeRun(
    private val write: (String) -> Unit,
) {
    private val answered = linkedSetOf<Int>()
    private var closed = false

    fun collect(frame: XiberiaWireCodec.Frame) {
        if (closed) return
        val step = XiberiaProbePlan.steps.firstOrNull { it.command == frame.command } ?: return
        if (!answered.add(step.command)) return
        val bytes = frame.raw.takeIf { it.isNotEmpty() } ?: frame.payload
        write(line(step, "rx=${bytes.toXiberiaHex()} len=${bytes.size}"))
        if (answered.size == XiberiaProbePlan.steps.size) finish()
    }

    fun finish() {
        if (closed) return
        closed = true
        XiberiaProbePlan.steps.forEach { step ->
            if (step.command !in answered) write(line(step, "rx=none"))
        }
        val ok = answered.size
        val none = XiberiaProbePlan.steps.size - ok
        write("${XiberiaProbePlan.COMPONENT} done ok=$ok none=$none")
    }

    private fun line(step: XiberiaProbeStep, tail: String): String =
        "${XiberiaProbePlan.COMPONENT} ${step.header()} label=${step.label} $tail"
}

/**
 * One stateful CCHIP-protocol conversation for one physical MC20 session.
 *
 * The vendor application performs no handshake: an SPP link is considered ready as soon as the
 * socket connects, and the home screen only starts asking for state afterwards. The read-only
 * queries issued here therefore serve as the protocol probe, and the first structurally valid
 * response confirms the private channel.
 *
 * When the host supplies a [ProtocolDiagnosticsSink] — the module only does so while detailed
 * logging is enabled — the very first read batch is replaced by the read-only
 * [XiberiaProbePlan]. The probe changes what is asked, never what is written: it stays inside the
 * same `GET`-only surface this session uses for telemetry.
 *
 * The same sink also receives one line per distinct frame with its complete `FF 03 …` hex —
 * `dir=rx` for what the device sent, printed before any field is decoded, and `dir=tx` for what the
 * host wrote. One MC20 report and one firmware response are captured in
 * `docs/xiberia-mc20-protocol.md` §4 and §12, but the remaining offsets are still inferred; that
 * line is what keeps the calibration a log comparison instead of guesswork, and it is gated by the
 * same detailed-logging switch and prints each distinct frame once.
 */
internal class XiberiaProtocolSession(
    private val diagnostics: () -> ProtocolDiagnosticsSink? = { null },
) : ProtocolSession {
    private val decoder = XiberiaWireCodec.Decoder()
    private var handshakePublished = false
    private var probeRun: XiberiaProbeRun? = null
    private var probeStarted = false

    /** Distinct raw-frame lines already printed; bounded so reports cannot flood the export. */
    private val loggedFrames = linkedSetOf<String>()

    override fun initialReadCommands(): List<ByteArray> =
        outbound(startProbe() ?: telemetryQueries())

    /**
     * Starts the one probe pass of this session.
     *
     * Returns the probe frames, or `null` when the probe is disabled (no diagnostics sink) or
     * already spent. A reconnect never replays the probe: the session keeps the flag, so a
     * recovered channel only repeats the normal telemetry batch.
     */
    private fun startProbe(): List<ByteArray>? {
        if (probeStarted) return null
        val sink = diagnostics() ?: return null
        probeStarted = true
        probeRun = XiberiaProbeRun { message ->
            sink.debug(XiberiaProbePlan.COMPONENT, message)
        }
        return XiberiaProbePlan.frames
    }

    override fun encode(request: ControlRequest): List<ByteArray> = outbound(
        when {
            request === StandardControlRequest.Refresh -> telemetryQueries()
            request is XiberiaControlRequest.SetGameMode ->
                listOf(XiberiaWireCodec.setGameMode(request.enabled))

            request is XiberiaControlRequest.SetSoundEffectMode ->
                listOf(XiberiaWireCodec.setSoundEffect(request.mode))

            request is XiberiaControlRequest.SetMultipoint ->
                listOf(XiberiaWireCodec.setMultipoint(request.enabled))

            else -> emptyList()
        },
    )

    override fun readback(request: ControlRequest): List<ByteArray> = outbound(
        when {
            request is XiberiaControlRequest.SetGameMode -> listOf(XiberiaWireCodec.queryGameMode)
            request is XiberiaControlRequest.SetSoundEffectMode ->
                listOf(XiberiaWireCodec.querySoundEffect)

            request is XiberiaControlRequest.SetMultipoint ->
                listOf(XiberiaWireCodec.queryMultipoint)

            else -> emptyList()
        },
    )

    override fun query(request: TelemetryQuery): List<ByteArray> = outbound(
        when (request) {
            TelemetryQuery.RefreshAll -> telemetryQueries()
            is TelemetryQuery.RefreshFeature -> when (request.featureId) {
                BatteryFeatureState.FEATURE_ID -> listOf(XiberiaWireCodec.queryBattery)
                XiberiaVolumeFeatureState.FEATURE_ID -> listOf(XiberiaWireCodec.queryVolume)
                XiberiaGameModeFeatureState.FEATURE_ID -> listOf(XiberiaWireCodec.queryGameMode)
                XiberiaMultipointFeatureState.FEATURE_ID ->
                    listOf(XiberiaWireCodec.queryMultipoint)

                XiberiaSoundEffectFeatureState.FEATURE_ID ->
                    listOf(XiberiaWireCodec.querySoundEffect)

                XiberiaFirmwareFeatureState.FEATURE_ID -> listOf(XiberiaWireCodec.queryFirmware)
                else -> emptyList()
            }
        },
    )

    override fun offer(bytes: ByteArray): List<ProtocolEvent> = buildList {
        var accepted = handshakePublished
        val frames = decoder.offer(bytes)
        // Printed before any field is decoded: the raw frame itself is the calibration evidence.
        if (frames.isEmpty()) logUndecoded(bytes) else frames.forEach { frame -> logFrame(frame) }
        frames.forEach { frame ->
            probeRun?.collect(frame)
            var recognized = false
            XiberiaWireCodec.parseBattery(frame)?.let { battery ->
                recognized = true
                accepted = true
                add(ProtocolEvent.CapabilitiesIdentified(battery = true))
                add(
                    ProtocolEvent.FeatureStateChanged(
                        BatteryFeatureState(battery.toEarbudBattery()),
                    ),
                )
            }
            XiberiaWireCodec.parseVolume(frame)?.let { gear ->
                recognized = true
                accepted = true
                add(ProtocolEvent.FeatureStateChanged(XiberiaVolumeFeatureState(gear)))
            }
            XiberiaWireCodec.parseGameMode(frame)?.let { enabled ->
                recognized = true
                accepted = true
                add(ProtocolEvent.FeatureStateChanged(XiberiaGameModeFeatureState(enabled)))
            }
            XiberiaWireCodec.parseMultipoint(frame)?.let { enabled ->
                recognized = true
                accepted = true
                add(ProtocolEvent.FeatureStateChanged(XiberiaMultipointFeatureState(enabled)))
            }
            XiberiaWireCodec.parseSoundEffect(frame)?.let { effect ->
                recognized = true
                accepted = true
                add(ProtocolEvent.FeatureStateChanged(effect))
            }
            XiberiaWireCodec.parseFirmwareVersion(frame)?.let { version ->
                recognized = true
                accepted = true
                add(ProtocolEvent.FeatureStateChanged(XiberiaFirmwareFeatureState(version)))
            }
            if (!recognized) {
                add(
                    ProtocolEvent.UnknownFrame(
                        version = XiberiaWireCodec.HEAD_1,
                        vendor = XiberiaWireCodec.VENDOR_TAG,
                        command = frame.command,
                        payloadSize = frame.payload.size,
                    ),
                )
            }
        }
        if (accepted && !handshakePublished) {
            handshakePublished = true
            add(ProtocolEvent.HandshakeAccepted)
        }
    }

    override fun reset() {
        probeRun?.finish()
        probeRun = null
        decoder.reset()
        handshakePublished = false
        loggedFrames.clear()
    }

    /**
     * Prints one complete inbound frame before any field is decoded.
     *
     * The battery offsets this repository documents are still inferred, so the calibration run
     * compares this line with the field table instead of guessing. The sink is installed by the
     * host only while detailed logging is enabled, and each distinct frame is printed once per
     * session so a device that reports on a timer cannot flood the diagnostics export.
     */
    private fun logFrame(frame: XiberiaWireCodec.Frame) {
        val sink = diagnostics() ?: return
        val bytes = frame.raw.takeIf { it.isNotEmpty() }
            ?: XiberiaWireCodec.frame(frame.command, frame.payload)
        logWire(sink = sink, dir = DIR_RX, command = frame.command, bytes = bytes)
    }

    /** Prints bytes that could not be framed; a mismatched header is itself evidence. */
    private fun logUndecoded(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val sink = diagnostics() ?: return
        val shown = bytes.copyOf(minOf(bytes.size, MAX_UNDECODED_BYTES))
        logWire(sink = sink, dir = DIR_RX, command = null, bytes = bytes, shown = shown)
    }

    /**
     * Prints every frame of one host write and returns the very same list.
     *
     * Without a sink this is the identity function: nothing is copied and no line is formatted,
     * which is what keeps the whole frame log free of cost while detailed logging is off.
     */
    private fun outbound(frames: List<ByteArray>): List<ByteArray> {
        if (frames.isEmpty()) return frames
        val sink = diagnostics() ?: return frames
        frames.forEach { bytes -> logWire(sink, DIR_TX, commandOf(bytes), bytes) }
        return frames
    }

    /**
     * Writes one `XiberiaWire cmd=0x0A11 dir=rx len=16 bytes=FF 03 …` line.
     *
     * [bytes] is the whole frame and [shown] the bytes the line actually dumps, so `len=` always
     * counts real bytes even where the hex is truncated. Each distinct line is printed once per
     * session, bounded by [MAX_LOGGED_FRAMES]; the budget is shared by both directions.
     */
    private fun logWire(
        sink: ProtocolDiagnosticsSink,
        dir: String,
        command: Int?,
        bytes: ByteArray,
        shown: ByteArray = bytes,
    ) {
        if (loggedFrames.size >= MAX_LOGGED_FRAMES) return
        val cmd = command?.let { "0x%04X".format(it) } ?: CMD_NONE
        val line = "$WIRE_COMPONENT cmd=$cmd dir=$dir len=${bytes.size} " +
            "bytes=${shown.toXiberiaHex()}"
        if (!loggedFrames.add(line)) return
        sink.debug(WIRE_COMPONENT, line)
    }

    /**
     * Command number carried by one outgoing frame, or `null` when the bytes are not a frame.
     *
     * The session only ever writes frames built by [XiberiaWireCodec.frame], so this re-reads the
     * header defensively instead of duplicating the vendor parser.
     */
    private fun commandOf(bytes: ByteArray): Int? {
        if (bytes.size < XiberiaWireCodec.HEADER_SIZE) return null
        if ((bytes[0].toInt() and 0xFF) != XiberiaWireCodec.HEAD_0) return null
        if ((bytes[1].toInt() and 0xFF) != XiberiaWireCodec.HEAD_1) return null
        if ((bytes[2].toInt() and 0xFF) != XiberiaWireCodec.HEAD_2) return null
        return ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF)
    }

    /**
     * One read batch in vendor order: battery, game mode, multipoint, the sound-effect value behind
     * the card's `空间音效` switch (`0x0804`) and the read-only firmware version.
     *
     * Every entry is a `GET`; the batch is both the telemetry refresh and the protocol probe, so no
     * write can happen before the device answered. The sound-effect entry is the `0x0804` read —
     * its answer carries the current value (`13`/`14`, or `00` = 无选中), which is the only source
     * of the `xiberia.sound_effect` state; the former `0x0E0E` read belongs to a different family
     * whose answer is a result code and is not queried at all. The multipoint entry is the `0x0E0C`
     * read of the card's third slot (`xiberia.multipoint`); its write half is `0x0E0B`. The removed
     * controls (EQ, call-side noise reduction, find-my-buds) are not queried any more, and neither
     * is the volume gear `0x0602`: the card's `音量档` control is gone because the system volume
     * card covers it, so nothing consumes that value and the batch no longer asks for it. A `0x0603`
     * report the device sends on its own is still decoded and logged, and
     * `TelemetryQuery.RefreshFeature` can still read it on demand. A frame of a removed family that
     * arrives on its own is still logged, but nothing asks for it.
     */
    private fun telemetryQueries(): List<ByteArray> = listOf(
        XiberiaWireCodec.queryBattery,
        XiberiaWireCodec.queryGameMode,
        XiberiaWireCodec.queryMultipoint,
        XiberiaWireCodec.querySoundEffect,
        XiberiaWireCodec.queryFirmware,
    )

    companion object {
        /** Log component of the raw-frame lines, distinct from the [XiberiaProbePlan] tag. */
        const val WIRE_COMPONENT = "XiberiaWire"

        /** `cmd=` column of bytes that carry no complete frame (half a frame or a bad header). */
        private const val CMD_NONE = "none"

        /** `dir=` column of the frames the device sent, and of the frames the host wrote. */
        private const val DIR_RX = "rx"
        private const val DIR_TX = "tx"

        /** Upper bound of distinct lines one session prints; the calibration needs only a few. */
        private const val MAX_LOGGED_FRAMES = 64

        /** Unframed bytes are truncated in the log; a header mismatch shows up in the first ones. */
        private const val MAX_UNDECODED_BYTES = 48
    }
}

/** Space-separated uppercase hex, the shape the diagnostics export uses for frame dumps. */
internal fun ByteArray.toXiberiaHex(): String =
    joinToString(separator = " ") { byte -> "%02X".format(byte.toInt() and 0xFF) }
