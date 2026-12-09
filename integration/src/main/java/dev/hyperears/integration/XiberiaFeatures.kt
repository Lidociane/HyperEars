package dev.hyperears.integration

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * Device-side volume gear reported by `0x0602`/`0x0603`.
 *
 * The vendor app keeps its own 0–16 device scale and converts the Android slider with `app / 6`,
 * so HyperEars exposes the device scale itself and never re-derives a system percentage.
 *
 * Decode-only telemetry since the card dropped its `音量档` control: HyperOS's own system volume
 * card covers the stream, the `0x0601` write and its request type are gone, and the session no
 * longer queries `0x0602` in its telemetry batch. A `0x0603` report the device sends on its own is
 * still decoded into this value (and logged as a raw frame); nothing in the UI shows it and no
 * card control is unlocked by it — [XiberiaFeatureIds.cardBacked] excludes it.
 */
@Serializable
@SerialName("xiberia.volume_gear")
data class XiberiaVolumeFeatureState(
    val gear: Int,
) : DeviceFeatureState {
    init {
        require(gear in MIN_GEAR..MAX_GEAR) { "Volume gear outside the vendor 0..16 scale" }
    }

    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "xiberia.volume_gear"
        const val MIN_GEAR = 0
        const val MAX_GEAR = 16
    }
}

/**
 * Low-latency (game) mode of `0x0C02` (read) and `0x0C03` (report).
 *
 * The vendor acknowledges `0x0C01` with the shared result byte and rewrites a reported `2` into
 * `1`, so both `1` and `2` mean "enabled" while `0` means "disabled"; every other value is treated
 * as unreadable and never published.
 */
@Serializable
@SerialName("xiberia.game_mode")
data class XiberiaGameModeFeatureState(
    val enabled: Boolean,
) : DeviceFeatureState {
    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "xiberia.game_mode"
    }
}

/**
 * Multipoint ("双设备") switch of `0x0E0C` (read) and `0x0E0B` (write).
 *
 * The vendor app's 智能连接／双设备页面 toggles the headset's own multipoint feature with one byte:
 * `1` allows a second host to join, `0` drops the second link and keeps only this phone. The read
 * half reports the current position in the first payload byte with the same `0`／`1` domain, so
 * write and readback agree and the switch position is always the device's own statement.
 *
 * Turning the feature off is what the vendor app's former 「切换设备」 button effectively used
 * (`0x0E0B 00` then `0x0E0B 01`): it kicked the second host off the headset. HyperEars exposes the
 * switch itself instead of that two-frame dance, because a switch is observable in both
 * directions while "which phone is playing" can never be read back.
 *
 * Only `0` and `1` are accepted; every other byte means "no reading" and publishes nothing, so the
 * card slot stays greyed out instead of showing a guessed position.
 */
@Serializable
@SerialName("xiberia.multipoint")
data class XiberiaMultipointFeatureState(
    val enabled: Boolean,
) : DeviceFeatureState {
    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "xiberia.multipoint"
    }
}

/**
 * One entry of the vendor sound-effect family, in wire-value order.
 *
 * The vendor app's sound-effect page offers these as **mutually exclusive** choices: enabling
 * "降低漏音" disables "空间音效" and vice versa, and the page's own prompt ("若不启用【降低漏音】或
 * 【空间音效】，请返回主界面在【均衡器】中选择其他音效模式") says both of them are sound-effect
 * modes rather than standalone switches.
 *
 * The wire domain is the vendor pair `13`/`14` — the raw values behind the vendor resource keys
 * `LY`（降低漏音）and `KJ`（空间音效）— and it is shared by both directions: `0x0803` writes one of
 * them, `0x0804` reports the current one back as its first payload byte. The captured frames are
 * in `XiberiaWireCodec` and `docs/xiberia-mc20-protocol.md` §6 / §7.4.1.
 *
 * The device's own "neither 【降低漏音】 nor 【空间音效】" state is **not** an entry of this enum:
 * the `0x0804` answer reports it as payload byte `00`, and the session publishes that as
 * `XiberiaSoundEffectFeatureState.mode = null`. Keeping it out of the enum is what lets the
 * request type stay two-valued, so a write can never send `00` — the device offers no such write.
 */
@Serializable
enum class XiberiaSoundEffectMode(
    /** Raw vendor byte carried by `0x0803` (write) and reported by `0x0804` (read). */
    val vendorValue: Int,
    /** User-facing label, worded exactly like the vendor app's sound-effect page. */
    val displayName: String,
) {
    /** Reduce sound leakage — the "off" position of the card's 空间音效 switch; vendor key `LY` = `13`. */
    @SerialName("leak_suppression")
    LEAK_SUPPRESSION(XiberiaWireCodec.SOUND_EFFECT_LEAK_SUPPRESSION, "降低漏音"),

    /** Spatial audio — the "on" position of the card's 空间音效 switch; vendor key `KJ` = `14`. */
    @SerialName("spatial_audio")
    SPATIAL_AUDIO(XiberiaWireCodec.SOUND_EFFECT_SPATIAL, "空间音效");

    companion object {
        /** The enum entry of one raw vendor byte, or `null` for every undocumented value. */
        fun ofVendorValue(value: Int): XiberiaSoundEffectMode? =
            XiberiaSoundEffectMode.entries.firstOrNull { mode -> mode.vendorValue == value }
    }
}

/**
 * Sound-effect mode behind the card's `空间音效` switch: `0x0803` write / `0x0804` read, vendor
 * values `13` = reduce sound leakage (`LY`), `14` = spatial audio (`KJ`).
 *
 * The vendor function key `KEY_FUN_LEAK_SOUND_SUPPRESSION` (`leak_sound_suppression`) names the
 * `LY` entry of that same family, and the vendor UI shows "降低漏音" and "空间音效" as an exclusive
 * pair, so the control is modelled as one two-valued mode; the card renders it as a single
 * two-position switch (`14` = on, `13` = off). The vendor's own "neither entry" answer (`00`) is
 * not a third mode — see below.
 *
 * Publication is read-confirmed, exactly like the game mode: only the `0x0804` answer publishes a
 * value, so the switch position is always the device's own statement. The answer is the same
 * `13`/`14` domain the write uses, so a write needs no optimistic publication of its own — the
 * readback that follows it confirms it.
 *
 * The device answers `0x0804` with three documented shapes, and **all three publish this state**:
 * `0D`（降低漏音）, `0E`（空间音效）and `00`（"neither entry is active" → [mode] = `null`). Only the
 * empty payload and any other byte mean "no reading" and publish nothing at all. The state's own
 * existence is therefore the card's evidence gate: a published state unlocks the `空间音效` switch
 * even while [mode] is `null` (the device simply has no selection to highlight), which is what
 * keeps the slot clickable on devices that answer `00` between mode changes. See
 * `docs/xiberia-mc20-protocol.md` §7.4.1.
 */
@Serializable
@SerialName("xiberia.sound_effect")
data class XiberiaSoundEffectFeatureState(
    /**
     * Mode the device reported, or `null` when the `0x0804` answer was `00`（无选中）.
     *
     * Defaulted for backwards-compatible decoding of older payloads; a `null` mode never means
     * "the read has not answered yet" any more — a missing answer leaves no state at all.
     */
    val mode: XiberiaSoundEffectMode? = null,
) : DeviceFeatureState {
    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "xiberia.sound_effect"
    }
}

/**
 * Firmware version reported by `0x0D01`, display only.
 *
 * The vendor reads three segments at frame offsets `[11]`, `[13]` and `[15]` and joins them as
 * `x.y.z`. The decompiled code does not show whether a segment is a binary value or an ASCII
 * digit, so the codec accepts both shapes and the resulting string stays inferred until a real
 * response confirms it. Nothing is ever written from this state: firmware upgrades use the
 * Bluetooth (Bluetrum) AB FOTA protocol, which is an entirely different wire format.
 */
@Serializable
@SerialName("xiberia.firmware")
data class XiberiaFirmwareFeatureState(
    val version: String,
) : DeviceFeatureState {
    init {
        require(version.isNotBlank()) { "Firmware version cannot be blank" }
    }

    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "xiberia.firmware"
    }
}

/**
 * XIBERIA-owned requests stay outside the common refresh and noise-mode control family.
 *
 * The family carries exactly the card's three switch slots: game mode (`0x0C01`), the two mutually
 * exclusive sound-effect values of `0x0803`, and the multipoint feature (`0x0E0B`, `1` on ／ `0`
 * off). Every other vendor command that used to be exposed (EQ, call-side noise reduction,
 * find-my-buds, and the `0x0601` volume gear) is gone from the model, so no request type can
 * re-open a control the card no longer renders.
 *
 * The card's previous third slot (`切换设备`, a local A2DP／HFP disconnect of this phone) is gone
 * entirely: it was never a protocol request, and the multipoint switch replaced it. Nothing in this
 * family reaches the Bluetooth profiles any more — every request here is one vendor frame.
 */
@Serializable
sealed interface XiberiaControlRequest : ControlRequest {
    /** Low-latency (game) switch: `0x0C01` write, `0x0C02` read-back. */
    @Serializable
    @SerialName("xiberia.set_game_mode")
    data class SetGameMode(
        val enabled: Boolean,
    ) : XiberiaControlRequest

    /**
     * Selects one sound-effect mode: `0x0803` write of `13`／`14`, `0x0804` read-back.
     *
     * The two modes are the two mutually exclusive entries of the vendor sound-effect page —
     * `13` = reduce sound leakage (`LY`) and `14` = spatial audio (`KJ`), see
     * [XiberiaSoundEffectMode] — and the request cannot carry anything else, because the enum is
     * the domain. The device's third answer `00`（无选中）has no write counterpart, so a card that
     * sees it simply writes `14` on the next click.
     *
     * The write is only ever issued after a legal `0x0804` answer was decoded (which is also what
     * unlocks the slot), so a device that does not answer that read never receives this frame.
     */
    @Serializable
    @SerialName("xiberia.set_sound_effect")
    data class SetSoundEffectMode(
        val mode: XiberiaSoundEffectMode,
    ) : XiberiaControlRequest

    /**
     * Multipoint switch: `0x0E0B` write of one byte (`1` on ／ `0` off), `0x0E0C` read-back.
     *
     * `1` lets a second host join the headset, `0` drops that second link and keeps only this
     * phone. The write is only ever issued after a legal `0x0E0C` answer was decoded, so a device
     * that never reports multipoint never receives this frame.
     */
    @Serializable
    @SerialName("xiberia.set_multipoint")
    data class SetMultipoint(
        val enabled: Boolean,
    ) : XiberiaControlRequest
}

/**
 * Stable feature ids owned by this family.
 *
 * Protocol reset drops exactly these values, so a new state cannot be forgotten in the adapter's
 * cleanup path. The MiLink card reads [cardBacked] to decide whether an option may open, which is
 * why this list is public.
 */
object XiberiaFeatureIds {
    val all: List<String> = listOf(
        XiberiaVolumeFeatureState.FEATURE_ID,
        XiberiaGameModeFeatureState.FEATURE_ID,
        XiberiaMultipointFeatureState.FEATURE_ID,
        XiberiaSoundEffectFeatureState.FEATURE_ID,
        XiberiaFirmwareFeatureState.FEATURE_ID,
    )

    /**
     * Values that back one card slot.
     *
     * [XiberiaFirmwareFeatureState] is excluded on purpose: the version is display-only telemetry
     * and there is no card row for it, so letting it unlock the card would publish a presentation
     * whose only evidence is a value the card never shows.
     *
     * [XiberiaVolumeFeatureState] is excluded for the same reason now that the card dropped its
     * `音量档` control: the state can still arrive from a `0x0603` report, but no slot shows it,
     * so it must not be the only reason a card appears.
     *
     * The MiLink presentation is published only while at least one of them exists, so a device
     * that answered nothing but a battery or version frame never produces an empty option row.
     */
    val cardBacked: List<String> = listOf(
        XiberiaGameModeFeatureState.FEATURE_ID,
        XiberiaMultipointFeatureState.FEATURE_ID,
        XiberiaSoundEffectFeatureState.FEATURE_ID,
    )
}

/**
 * MiLink card presentations owned by this family.
 *
 * The MC20 has no earbud noise cancellation, so MiLink's stock ANC slot is both carrier and
 * presentation: [OPTIONS] keeps the three native noise items visible and repurposes them —`通透`
 * → 游戏模式, `降噪` → 空间音效 (one switch over `14`／`13`), `关闭` → 双设备 (multipoint switch over
 * `0x0E0B`) — while the module owns their labels, click handlers and selected state. If a MiLink
 * build no longer exposes those items, the adapter degrades to hiding them and drawing two
 * module-owned switches instead (that row has no third slot). The presentation stays unpublished
 * until at least one card-backed `xiberia.*` value was decoded, which is also what the registry's
 * "initial private capabilities locked" invariant requires.
 */
object XiberiaMiLinkPresentationIds {
    val OPTIONS = MiLinkCardPresentationId("xiberia-mc20-options")
}
