package dev.hyperears.integration

/**
 * Brand policy for XIBERIA (西伯利亚) headsets.
 *
 * The vendor application `com.cchip.desheng` drives the whole line-up with one CCHIP frame
 * protocol, but only the MC20 command surface is documented in
 * `docs/xiberia-mc20-protocol.md`. A name match alone therefore keeps Android's standard headset
 * integration and only contributes the vendor-app navigation target and the runtime-yield
 * boundary; the private channel is opened by the concrete model entry alone.
 *
 * The family is presented as [HeadsetFormFactor.TWS]: the line-up this policy covers ships as
 * in-ear buds, and the MC20 itself is a two-bud set with a charging case (see
 * [XiberiaMc20Adapter]).
 */
open class XiberiaEarbudAdapter : StandardEarbudAdapter() {
    override val id: String = ID
    override val displayName: String = "XIBERIA headset"
    override val resolution: AdapterResolution = AdapterResolution.FAMILY_MATCH
    override val formFactor: HeadsetFormFactor = HeadsetFormFactor.TWS
    override val controlApps: List<ControlAppSpec> = listOf(ControlAppCatalog.xiberia)

    override fun matches(identity: EarbudIdentity): Boolean {
        val name = normalizeDeviceName(identity.deviceName.orEmpty())
        return "xiberia" in name || "西伯利亚" in name
    }

    companion object {
        const val ID = "xiberia-family"
    }
}

/**
 * Protocol adapter for the XIBERIA MC20 two-bud TWS set with charging case (Bluetooth name
 * `XIBERIA MC20`).
 *
 * The set speaks the CCHIP private protocol over classic SPP (RFCOMM, UUID `00001101`) with
 * no handshake: the vendor app treats a connected socket as ready and starts with read-only
 * queries. HyperEars does the same, so the battery, low-latency, sound-effect and firmware reads
 * double as the protocol probe, and each capability is published only from its own valid
 * response.
 *
 * Exposed private surface, each item published only from its own valid response:
 *
 * - component battery: left bud, right bud and charging case (`0x0A11` read, `0x0A12` report);
 * - low-latency / game mode (`0x0C01` write, `0x0C02` read, `0x0C03` report);
 * - sound-effect mode behind the `降低漏音` ⇄ `空间音效` pair (`0x0803` write, `0x0804` read;
 *   values `13` = leak suppression, `14` = spatial, `00` = neither selected (read-only) — measured
 *   from the vendor app's own frames, and the read answer carries the same value — see
 *   `XiberiaSoundEffectFeatureState`);
 * - multipoint (双设备) switch (`0x0E0B` write of `1`/`0`, `0x0E0C` read);
 * - read-only firmware version (`0x0D01`).
 *
 * Decoded but no longer controlled: the device volume gear 0–16 (`0x0602`/`0x0603`). Its card
 * control was removed because the HyperOS system volume card already covers the stream, so the
 * telemetry batch no longer queries `0x0602`; a `0x0603` report is still decoded and logged.
 *
 * Deliberately absent: ANC and transparency (the hardware has neither), the call-side bone
 * voiceprint noise reduction — the vendor app has no switch for it, so it is a permanent feature
 * of this set and not a control — plus the EQ switch and preset, find-my-buds,
 * the vendor noise-style family (`0x0E1F`/`0x0E20`), LDAC/LHDC switching, bass boost, wear
 * detection, the custom-EQ gains (`0x0806`/`0x0807`, whose read-back unit is self-contradictory in
 * the vendor code) and the whole Bluetooth (Bluetrum) AB FOTA upgrade path, which is a different
 * wire protocol. The former third sound-effect entry (footstep, vendor code `15`) is gone too: the
 * measured sound-effect domain is `13`/`14`, so no such state exists on this device.
 *
 * The MiLink card ([XiberiaMiLinkPresentationIds.OPTIONS]) repurposes MiLink's three stock noise
 * items — `通透` → 游戏模式, `降噪` → 空间音效（one switch), `关闭` → 双设备（multipoint switch) —
 * see `XiberiaMc20MiLinkCardAdapter` in `system-module`. All three slots are unlocked by the
 * `xiberia.*` value their own read produced, and every write keeps the inherited read-back
 * confirmation.
 */
class XiberiaMc20Adapter : XiberiaEarbudAdapter() {
    override val id: String = ID
    override val displayName: String = "XIBERIA MC20"
    override val resolution: AdapterResolution = AdapterResolution.EXACT_MATCH

    /**
     * The vendored model is a TWS set of two buds plus a charging case, not a headset; the icon
     * and the platform battery template both follow this value.
     */
    override val formFactor: HeadsetFormFactor = HeadsetFormFactor.TWS
    override val privateProtocolRequired: Boolean = true
    override val transportReadiness: TransportReadiness = TransportReadiness.PROTOCOL_HANDSHAKE

    /**
     * Declared source before protocol evidence: Android's aggregate, the fallback this codebase
     * requires of every directly matched private Adapter.
     *
     * The vendor channel reports component levels (`0x0A11` read, `0x0A12` report: left, right
     * and charging case, each as a `(charging, percentage)` pair), and the session publishes only
     * the components a frame really carries. The first valid battery frame switches the effective
     * source to [BatterySource.PRIVATE_PROTOCOL] through
     * [batterySourceAfterProtocolEvidence], after which MiLink renders the three TWS rows instead
     * of one aggregate value. Declaring the private source here instead would break
     * `EarbudAdapterRegistry`'s locked-projection invariant (`requireInitialPrivateCapabilitiesLocked`)
     * at class-load time, so the two-step promotion is the only legal way to reach it.
     */
    override val batterySource: BatterySource = BatterySource.SYSTEM_AGGREGATE
    override val capabilities: EarbudCapabilities = EarbudCapabilities(
        battery = true,
        audioHandoff = true,
    )

    /**
     * Publishes the XIBERIA option card once the private channel produced evidence.
     *
     * The value stays `null` until at least one value behind a card option was decoded — a name
     * match alone never authorizes a card — which keeps the registry's
     * "no presentation before protocol evidence" invariant intact.
     */
    override val miLinkCardPresentationId: MiLinkCardPresentationId?
        get() = XiberiaMiLinkPresentationIds.OPTIONS.takeIf {
            runtimeState().features.values.any { state -> state.featureId in XiberiaFeatureIds.cardBacked }
        }

    /** Non-null only while the host runs with detailed logging enabled. */
    @Volatile
    private var diagnosticsSink: ProtocolDiagnosticsSink? = null

    override val transports: List<EarbudTransportSpec> = listOf(
        RfcommEndpointSpec.ServiceUuid(
            uuid = STANDARD_SPP_UUID,
            id = "xiberia-mc20-spp",
        ),
    )

    /**
     * The vendor requests stay closed until their own state was read back at least once.
     *
     * A name match never authorizes a private write, and neither does a battery response: each
     * control is unlocked by a valid response of the command that reports it. The firmware version
     * is display-only and has no request at all, and no request type exists for a control the card
     * no longer renders — the `0x0601` volume gear request is gone with the `音量档` control, so
     * only game mode, the sound-effect pair and the multipoint switch remain.
     *
     * [XiberiaControlRequest.SetSoundEffectMode] is unlocked by the mere **presence** of a legal
     * `0x0804` answer, not by a non-null mode: the device answers `00`（无选中）between mode changes,
     * and that answer is a real device statement, so the click then writes `14`. Only a missing or
     * unparsable answer leaves the request closed.
     *
     * [XiberiaControlRequest.SetMultipoint] is unlocked by a `0x0E0C` answer carrying `0`／`1`, the
     * same rule as the game mode.
     */
    override val controlRequestContract: ControlRequestContract =
        StandardControlRequestContract.extending { adapter, request ->
            val features = adapter.runtimeState().features
            when (request) {
                is XiberiaControlRequest.SetGameMode ->
                    features.get<XiberiaGameModeFeatureState>() != null

                is XiberiaControlRequest.SetSoundEffectMode ->
                    features.get<XiberiaSoundEffectFeatureState>() != null

                is XiberiaControlRequest.SetMultipoint ->
                    features.get<XiberiaMultipointFeatureState>() != null

                else -> false
            }
        }

    override val featureStateContract: DeviceFeatureStateContract =
        StandardDeviceFeatureStateContract.extending { _, state ->
            state.featureId in XiberiaFeatureIds.all
        }

    override fun matches(identity: EarbudIdentity): Boolean {
        val name = normalizeDeviceName(identity.deviceName.orEmpty())
        return name == EXACT_NAME ||
            ("xiberia" in name && "mc20" in name) ||
            ("西伯利亚" in name && "mc20" in name)
    }

    override fun createProtocolSession(): ProtocolSession =
        XiberiaProtocolSession(diagnostics = { diagnosticsSink })

    /**
     * Enables the read-only [XiberiaProbePlan] probe and the raw-frame log for this device session.
     *
     * The host passes a sink only while detailed logging is enabled, so neither the probe nor the
     * `XiberiaWire` frame dump ever runs otherwise. The sink forwards each line to the module's
     * existing debug log, which keeps the usual tag and the diagnostics export.
     */
    fun configureProtocolProbe(sink: ProtocolDiagnosticsSink?) {
        diagnosticsSink = sink
    }

    /**
     * The vendor sender paces one command every 20 ms on the shared SPP stream
     * (`BTSppLink.setCmdSendIntervalMS(20)`), so every control batch keeps that spacing.
     *
     * Every vendor control keeps the inherited device-report confirmation and its read-back: the
     * vendor acknowledges a write with the shared result byte only, so publishing a value right
     * after the write would show a position the device never confirmed. The multipoint write
     * (`0x0E0B`) therefore also stays invisible until its `0x0E0C` readback arrives.
     */
    override fun controlPolicy(request: ControlRequest): ControlExecutionPolicy =
        super.controlPolicy(request).copy(commandGapMs = SEND_INTERVAL_MS)

    override fun onProtocolReset() {
        super.onProtocolReset()
        XiberiaFeatureIds.all.forEach { featureId -> removeFeatureState(featureId) }
    }

    companion object {
        const val ID = "xiberia-mc20"

        /**
         * Product number carried by the MC20 BLE advertisement (`0x0112`, decimal 274).
         *
         * It is the vendor application's model key: the scan callback reconstructs it from the
         * manufacturer-specific field and stores it as `DeviceEntity.modelInt`. HyperEars cannot
         * read that advertisement from the Bluetooth process, so the constant documents the
         * evidence and the model identity stays anchored on the normalized device name.
         */
        const val PRODUCT_ID = 274

        /** Same product number in the wire order used by the advertisement (`01 12`). */
        const val PRODUCT_ID_HEX = 0x0112

        /** Bluetooth SIG SPP UUID; it identifies the endpoint, never the headset model. */
        const val STANDARD_SPP_UUID = "00001101-0000-1000-8000-00805f9b34fb"

        private const val EXACT_NAME = "xiberiamc20"
        private const val SEND_INTERVAL_MS = 20L
    }
}
