package dev.hyperears.hook

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.MiLinkCardPresentationId
import dev.hyperears.integration.NoiseMode
import dev.hyperears.integration.XiberiaControlRequest
import dev.hyperears.integration.XiberiaGameModeFeatureState
import dev.hyperears.integration.XiberiaMiLinkPresentationIds
import dev.hyperears.integration.XiberiaMultipointFeatureState
import dev.hyperears.integration.XiberiaSoundEffectFeatureState
import dev.hyperears.integration.XiberiaSoundEffectMode
import java.lang.ref.WeakReference

/**
 * Presents the XIBERIA MC20 controls through MiLink's own three-state noise row.
 *
 * The set has no earbud noise cancellation and no transparency, so MiLink would neither render its
 * ANC slot nor offer any other host control. This adapter therefore borrows that slot the same way
 * [FitClipUltraGameModeMiLinkCardAdapter] does — [MiLinkNativeCardSurface.ANC_THREE_STATE] is what
 * makes MiLink publish the card at all — and then **repurposes** the three stock items instead of
 * hiding them, which is what [MiLinkNativeCardSurface.ANC_THREE_STATE] happens to provide: three
 * equally sized, already-styled choice slots, plus the host's own system volume card right below
 * them.
 *
 * Slot mapping (stable stock order `通透` / `降噪` / `关闭`, see [NativeAncModeLayout.MODES]):
 *
 * | stock item | label | kind | write | read | highlight |
 * |---|---|---|---|---|---|
 * | `通透` | `游戏模式` | switch | `0x0C01` `1`（开）／`0`（关） | `0x0C02` | 设备开着游戏模式 |
 * | `降噪` | `空间音效` | switch | `0x0803` `14`（开）／`13`（关） | `0x0804` | 当前值是 `14` |
 * | `关闭` | `双设备` | switch | `0x0E0B` `1`（开）／`0`（关） | `0x0E0C` | 当前开着多点 |
 *
 * The two sound-effect values are **one slot**: on this device `13`（降低漏音）and `14`（空间音效）
 * are the two mutually exclusive entries of a single family, so a two-position switch is the
 * honest control — off writes `13`, on writes `14`, and the readback decides which way the switch
 * points. The slot is **read-confirmed**: `0x0804` answers with the current value, so the highlight
 * is the device's own statement and a click only becomes visible after the readback arrived. See
 * [XiberiaSoundEffectFeatureState].
 *
 * The third slot is the headset's own **multipoint** feature: `0x0E0B` writes one byte (`1` allows
 * a second host, `0` drops it and keeps only this phone) and `0x0E0C` reports the position back, so
 * the slot is a normal read-confirmed switch — off is exactly what the vendor app's old
 * 「切换设备」 gesture did (`0x0E0B 00` then `0x0E0B 01`), but observable in both directions. See
 * [XiberiaMultipointFeatureState].
 *
 * The items keep their ids, classes, layout params and icon carriers, so MiLink's own refresh of
 * the row keeps working; only the label text, the content description, the click listener and the
 * selection/enabled state are the module's. MiLink re-applies its own label and listener on every
 * render of the accessory card, so every [MiLinkCardBinding.render] rewrites both again
 * 【推断可行：需实机确认 MiLink 刷新顺序】.
 *
 * **Highlighting**: the host row is a single-select radio group, but the three slots are independent
 * switches, so the native selection visual is used as a multi-highlight: each slot is highlighted
 * from its own device value and any combination may be lit. Clicking `游戏模式` while it is
 * highlighted sends `0` and therefore turns the game mode off again; the other two slots always
 * write the opposite of the value they currently show.
 *
 * **Gating** follows the module rule "a legal read unlocks its control": every slot is clickable
 * and highlightable only while its own `xiberia.*` value exists — for `空间音效` that means a legal
 * `0x0804` answer, including the device's `00`（无选中）that publishes the state with no mode — so a
 * slot without a value never shows a guessed position: it stays on our label, unhighlighted and
 * greyed out, and a disconnected session greys out all three switches.
 *
 * **Volume** is not on the card: HyperOS's system volume card already controls the stream, so the
 * former `音量档` value and its `−`/`+` panel (`XiberiaVolumeDetails`) are gone, together with the
 * `0x0601`/`0x0602` control and its active query.
 *
 * **Degraded path**: if the stock row cannot be resolved or its items no longer carry a text view
 * (`runCatching`, e.g. an upstream MiLink layout change), binding falls back to the previous
 * presentation — the three native items hidden by [NativeNoiseItemHider] plus two module-owned
 * switch options in the stock option row — and logs a warning. That row only carries two switches,
 * so the fallback has no `双设备` slot. Nothing is written to the device by either path before a
 * legal read.
 */
internal object XiberiaMc20MiLinkCardAdapter : MiLinkCardAdapter {
    /**
     * The pre-slot-rewrite presentation, kept only as the degraded path.
     *
     * It is built unconditionally because both paths must publish the same presentation id; the
     * row itself does nothing until [NativeAncToggleMiLinkCardAdapter.bind] runs.
     */
    private val fallbackRow = NativeAncToggleMiLinkCardAdapter(
        presentationId = XiberiaMiLinkPresentationIds.OPTIONS,
        modelLabel = MODEL_LABEL,
        toggles = listOf(XiberiaGameModeToggleSpec, XiberiaSoundEffectToggleSpec),
    )

    override val presentationId: MiLinkCardPresentationId
        get() = fallbackRow.presentationId

    /** The stock three-state row is the carrier and the presentation itself. */
    override val nativeSurface: MiLinkNativeCardSurface
        get() = MiLinkNativeCardSurface.ANC_THREE_STATE

    /**
     * Keeps MiLink's own three-state controller in its "off" position.
     *
     * The projected value only decides which stock item MiLink marks selected, and this adapter
     * overwrites that selection from the real `xiberia.*` values on every render; it never reaches
     * the device, because a noise request coming from MiLink is refused for an adapter without
     * `noiseControl` (`hookNoiseCommand`). That refusal is also the safety net for a click that
     * MiLink re-installed on a repurposed item before the next render replaced it.
     */
    override fun nativeSurfaceNoiseMode(state: EarbudState): NoiseMode = NoiseMode.OFF

    override fun bind(
        root: View,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        XiberiaNativeSlotBinding.attach(root, address, environment)?.let { slots ->
            ModuleLog.debug(
                COMPONENT,
                "bound XIBERIA MC20 native slots address=${maskBluetoothAddress(address)}",
            )
            return slots
        }
        ModuleLog.warn(
            COMPONENT,
            "XIBERIA MC20 native slots unavailable; using hidden-item toggles " +
                "address=${maskBluetoothAddress(address)}",
        )
        return bindFallback(root, address, environment)
    }

    /** The previous presentation: native noise items hidden, two module-owned options instead. */
    private fun bindFallback(
        root: View,
        address: String,
        environment: MiLinkCardEnvironment,
    ): MiLinkCardBinding? {
        val toggles = fallbackRow.bind(root, address, environment)
            ?: return skipped(address, "stock-options-row-unavailable")
        val noiseItems = NativeNoiseItemHider.attach(root)
        ModuleLog.debug(
            COMPONENT,
            "bound XIBERIA MC20 fallback toggles noiseItems=${noiseItems != null} " +
                "address=${maskBluetoothAddress(address)}",
        )
        return object : MiLinkCardBinding {
            override fun render(state: EarbudState) {
                // MiLink re-applies its own noise items on state changes; hide them again so the
                // card never advertises a mode this set cannot execute.
                noiseItems?.hide()
                toggles.render(state)
            }

            override fun unbind() {
                toggles.unbind()
                noiseItems?.restore()
            }
        }
    }

    private fun skipped(address: String, reason: String): MiLinkCardBinding? {
        ModuleLog.debug(
            COMPONENT,
            "skipped XIBERIA MC20 options reason=$reason " +
                "address=${maskBluetoothAddress(address)}",
        )
        return null
    }

    private const val COMPONENT = "MiLinkUi"
    private const val MODEL_LABEL = "XIBERIA MC20"
}

/**
 * The three stock noise items, rewritten into module controls for as long as the card is bound.
 *
 * Nothing is replaced or hidden: the views stay where MiLink put them, so the host keeps owning
 * sizing, spacing, animation and the `anc_select_card`/`anc_card` container. Only the label text,
 * the content description, the click listener and the selected/enabled tree are module-owned, and
 * all of them are re-applied on every render because MiLink rewrites its items on each refresh.
 */
private class XiberiaNativeSlotBinding private constructor(
    private val address: String,
    private val environment: MiLinkCardEnvironment,
    private val slots: List<Slot>,
) : MiLinkCardBinding {
    private val clicks: Map<XiberiaSlotKind, View.OnClickListener> =
        XiberiaSlotKind.entries.associateWith { kind -> View.OnClickListener { onSlotClicked(kind) } }

    private var bound = true
    private var reapplyPosted = false

    /** Last projection printed, so the log holds one line per real change instead of per render. */
    private var lastProjected: XiberiaSlotCardState? = null

    override fun render(state: EarbudState) {
        apply(state)
        // MiLink refreshes the stock items from the same state change this render came from. A
        // second application later in the frame keeps our labels, listeners and highlight last
        // when the host runs after us.
        postReapply()
    }

    private fun apply(state: EarbudState) {
        if (!bound) return
        val projected = XiberiaSlotCardPolicy.render(state)
        slots.forEach { slot -> slot.render(projected.stateOf(slot.kind), clicks.getValue(slot.kind)) }
        // One line per distinct projection: when a slot stays greyed out, this line names which
        // `xiberia.*` value the session is still missing.
        if (projected != lastProjected) {
            lastProjected = projected
            ModuleLog.debug(
                COMPONENT,
                "rendered XIBERIA MC20 slots " +
                    "game=${projected.gameMode.enabled}/${projected.gameMode.selected} " +
                    "effect=${projected.soundEffect.enabled}/" +
                    "${projected.soundEffect.selected} " +
                    "multi=${projected.multipoint.enabled}/" +
                    "${projected.multipoint.selected} " +
                    "address=${maskBluetoothAddress(address)}",
            )
        }
    }

    private fun postReapply() {
        if (!bound || reapplyPosted) return
        val anchor = slots.firstNotNullOfOrNull(Slot::viewOrNull) ?: return
        reapplyPosted = true
        anchor.post {
            reapplyPosted = false
            if (!bound) return@post
            // Never replay the render's snapshot: the card may already hold a newer state.
            apply(environment.stateProvider(address))
        }
    }

    /**
     * One gesture is one consequence, and only while the slot holds what it needs.
     *
     * No slot travels through MiLink's noise plumbing: this listener builds the
     * `XiberiaControlRequest` directly and hands it to
     * [MiLinkCardEnvironment.controlSender], so an adapter without `noiseControl` cannot be
     * refused by `hookNoiseCommand` (`HEADSET_OPERATION_UNSUPPORTED`) on this path. All three slots
     * are switches whose request is the opposite of the value the device reported, and a slot
     * without a reported value produces no request at all.
     */
    private fun onSlotClicked(kind: XiberiaSlotKind) {
        if (!bound) return
        val request = XiberiaSlotCardPolicy.request(environment.stateProvider(address), kind)
        ModuleLog.debug(
            COMPONENT,
            "clicked XIBERIA MC20 slot=${kind.name} " +
                "request=${request?.let { sent -> sent.javaClass.simpleName } ?: "none"} " +
                "address=${maskBluetoothAddress(address)}",
        )
        request ?: return
        environment.controlSender(address, request)
    }

    override fun unbind() {
        bound = false
        slots.forEach(Slot::restore)
    }

    /**
     * One repurposed stock item and the state it originally carried.
     *
     * Everything MiLink needs to keep rendering the row is restored verbatim on unbind. The
     * original click listener is the one thing that cannot be restored — `View` exposes no getter
     * — so it is dropped to `null`; MiLink re-installs its own listener with its next refresh, and
     * until then the item is inert rather than wired to a stale module request.
     */
    private class Slot(
        val kind: XiberiaSlotKind,
        itemView: View,
        labelView: TextView,
    ) {
        private val item = WeakReference(itemView)
        private val label = WeakReference(labelView)
        private val originalText = labelView.text
        private val originalLabelDescription = labelView.contentDescription
        private val originalItemDescription = itemView.contentDescription
        private val originalEnabled = itemView.isEnabled
        private val originalClickable = itemView.isClickable
        private val originalAlpha = itemView.alpha
        private val originalSelected = itemView.isSelected

        fun viewOrNull(): View? = item.get()

        fun render(state: XiberiaSlotState, click: View.OnClickListener) {
            val item = item.get() ?: return
            val label = label.get() ?: return
            // Unconditional: MiLink rewrites these fields on its own refresh, and a text-only
            // comparison would keep a stale content description.
            val text = kind.label
            label.text = text
            label.contentDescription = text
            item.contentDescription = text
            // `setOnClickListener` also makes the view clickable, so the enabled flags come last.
            item.setOnClickListener(click)
            item.isEnabled = state.enabled
            item.isClickable = state.enabled
            item.alpha = if (state.enabled) ENABLED_ALPHA else DISABLED_ALPHA
            item.setSelectedTree(state.selected)
        }

        fun restore() {
            val item = item.get() ?: return
            item.setOnClickListener(null)
            item.isClickable = originalClickable
            item.isEnabled = originalEnabled
            item.alpha = originalAlpha
            item.contentDescription = originalItemDescription
            item.setSelectedTree(originalSelected)
            label.get()?.let { label ->
                label.text = originalText
                label.contentDescription = originalLabelDescription
            }
        }
    }

    companion object {
        private const val ENABLED_ALPHA = 1.0f
        private const val DISABLED_ALPHA = 0.45f

        /**
         * Binds the stock row in place, or returns `null` so the caller can degrade.
         *
         * Every failure is contained: a missing container, an unexpected item class/count, or an
         * item without a text view all mean "this MiLink build does not expose the row we know",
         * which is exactly the degraded path's trigger.
         */
        fun attach(
            root: View,
            address: String,
            environment: MiLinkCardEnvironment,
        ): XiberiaNativeSlotBinding? = runCatching {
            val row = NativeAncModeRow.resolve(root) ?: return@runCatching null
            val slots = XiberiaSlotKind.entries.map { kind ->
                val item = row.item(kind.nativeMode)
                val label = item.findMiLinkView(row.layout.itemTextId) as? TextView
                Slot(kind, item, label ?: item.firstTextView() ?: return@runCatching null)
            }
            XiberiaNativeSlotBinding(address, environment, slots)
        }.onFailure { error ->
            ModuleLog.warn(COMPONENT, "XIBERIA MC20 native slot rewrite failed", error)
        }.getOrNull()

        private const val COMPONENT = "MiLinkUi"
    }
}

/**
 * The three repurposed slots, in the order MiLink lays its stock noise items out.
 *
 * [nativeMode] is the stock item a slot takes over, which is also how [NativeAncModeRow] indexes
 * it; the module never reorders or recreates those items.
 */
internal enum class XiberiaSlotKind(
    val nativeMode: NoiseMode,
    val label: String,
) {
    /** Stock `通透`; the MC20 has no transparency, so the slot carries `0x0C01`/`0x0C02`. */
    GAME_MODE(NoiseMode.TRANSPARENCY, "\u6e38\u620f\u6a21\u5f0f"),

    /**
     * Stock `降噪`; one switch over both `0x0803` values.
     *
     * Off writes `13` (降低漏音, vendor key `LY`), on writes `14` (空间音效, vendor key `KJ`), and
     * `0x0804` decides which way the switch points. The pair has no third writable value, so two
     * separate slots would have been one exclusive choice drawn twice. The device's own `00`
     * answer publishes the state without a mode, which leaves the switch unlocked and unlit — the
     * next click then writes `14`.
     */
    SOUND_EFFECT(NoiseMode.ANC, "\u7a7a\u95f4\u97f3\u6548"),

    /**
     * Stock `关闭`; the headset's multipoint (双设备) feature over `0x0E0B`/`0x0E0C`.
     *
     * On = a second host may join, off = it is dropped and only this phone stays connected, which
     * is what the vendor app's old 「切换设备」 gesture did by writing `0x0E0B 00` then `01`. Unlike
     * that action the switch is a readable state, so the slot is highlighted from the device's own
     * answer and greys out when no answer arrived.
     */
    MULTIPOINT(NoiseMode.OFF, "\u53cc\u8bbe\u5907"),
}

/**
 * The projected state of one slot: highlight and clickability only, never a guessed value.
 */
internal data class XiberiaSlotState(
    val selected: Boolean,
    val enabled: Boolean,
)

/** The whole row, one entry per [XiberiaSlotKind]. */
internal data class XiberiaSlotCardState(
    val gameMode: XiberiaSlotState,
    val soundEffect: XiberiaSlotState,
    val multipoint: XiberiaSlotState,
) {
    fun stateOf(kind: XiberiaSlotKind): XiberiaSlotState = when (kind) {
        XiberiaSlotKind.GAME_MODE -> gameMode
        XiberiaSlotKind.SOUND_EFFECT -> soundEffect
        XiberiaSlotKind.MULTIPOINT -> multipoint
    }
}

/**
 * Turns one [EarbudState] into the three slots and one click into one request.
 *
 * Presentation policy only, so the gating rule is stated exactly once: a slot exists only while its
 * own `xiberia.*` value is held, and it is highlightable/clickable only while the session is live
 * (`sessionActive && connected`). `游戏模式` reads `xiberia.game_mode`; `空间音效` reads
 * `xiberia.sound_effect`; `双设备` reads `xiberia.multipoint`.
 *
 * The sound-effect gate is the **presence** of the state, not a non-null mode: the device answers
 * `0x0804` with `00`（无选中）between mode changes, and that is a real device statement, so the slot
 * stays clickable and simply shows no highlight. Only a missing or unparsable answer leaves it
 * greyed out.
 */
internal object XiberiaSlotCardPolicy {
    fun render(state: EarbudState): XiberiaSlotCardState {
        val live = state.live
        val effect = state.features.get<XiberiaSoundEffectFeatureState>()
        val gameMode = state.features.get<XiberiaGameModeFeatureState>()?.enabled
        val multipoint = state.features.get<XiberiaMultipointFeatureState>()?.enabled
        return XiberiaSlotCardState(
            gameMode = XiberiaSlotState(
                selected = gameMode == true,
                enabled = live && gameMode != null,
            ),
            soundEffect = XiberiaSlotState(
                // `mode = null` is the device's own "neither entry is active", so nothing is lit.
                selected = effect?.mode == XiberiaSoundEffectMode.SPATIAL_AUDIO,
                // The state's existence is the evidence gate; a `null` mode is still an answer.
                enabled = live && effect != null,
            ),
            multipoint = XiberiaSlotState(
                selected = multipoint == true,
                enabled = live && multipoint != null,
            ),
        )
    }

    /**
     * One short text for the dashboard's `模式` row, or `null` when nothing was read yet.
     *
     * The MC20 declares no `noiseControl`, so the standard noise-mode projection stays empty and
     * the dashboard's generic "不支持" was the only thing it could print — while the card's slots
     * were actually driven by the two `xiberia.*` values. The row therefore reports the device's
     * own values, and disappears (instead of claiming "不支持") until one of them was read.
     */
    fun summary(state: EarbudState): String? {
        val effect = state.features.get<XiberiaSoundEffectFeatureState>()
        val gameMode = state.features.get<XiberiaGameModeFeatureState>()?.enabled
        val parts = buildList {
            // Only a *published* mode is a device statement: `mode = null` is the device's own
            // "neither entry is active" answer, so nothing is claimed here either.
            effect?.mode?.let { mode -> add(mode.displayName) }
            gameMode?.let { enabled -> add(if (enabled) GAME_MODE_ON_LABEL else GAME_MODE_OFF_LABEL) }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(separator = " · ")
    }

    fun request(state: EarbudState, kind: XiberiaSlotKind): XiberiaControlRequest? = when (kind) {
        XiberiaSlotKind.GAME_MODE ->
            state.features.get<XiberiaGameModeFeatureState>()?.enabled
                ?.takeIf { state.live }
                ?.let { enabled -> XiberiaControlRequest.SetGameMode(!enabled) }

        XiberiaSlotKind.SOUND_EFFECT -> soundEffectToggle(state)

        XiberiaSlotKind.MULTIPOINT ->
            state.features.get<XiberiaMultipointFeatureState>()?.enabled
                ?.takeIf { state.live }
                ?.let { enabled -> XiberiaControlRequest.SetMultipoint(!enabled) }
    }

    /**
     * The `空间音效` slot is a switch over the `13`／`14` pair, with `null` on the "off" side.
     *
     * Clicking a highlighted slot (the device reported `14`) writes `13`; clicking anything else —
     * `13`, or the device's own `00`（`mode = null`）— writes `14`. That is the only gesture the
     * vendor domain can express: there is no third writable value, and a `null` mode has no
     * position to toggle away from, so "turn it on" is the honest reading of a click. A state that
     * does not exist at all produces no request, which keeps the frame off a device that never
     * answered `0x0804`.
     */
    private fun soundEffectToggle(state: EarbudState): XiberiaControlRequest? {
        val effect = state.features.get<XiberiaSoundEffectFeatureState>() ?: return null
        if (!state.live) return null
        val target = if (effect.mode == XiberiaSoundEffectMode.SPATIAL_AUDIO) {
            XiberiaSoundEffectMode.LEAK_SUPPRESSION
        } else {
            XiberiaSoundEffectMode.SPATIAL_AUDIO
        }
        return XiberiaControlRequest.SetSoundEffectMode(target)
    }

    private val EarbudState.live: Boolean get() = sessionActive && connected

    private const val GAME_MODE_ON_LABEL = "游戏模式开"

    private const val GAME_MODE_OFF_LABEL = "游戏模式关"
}

/** Low-latency (game) mode of `0x0C01`; the value comes from its own `0x0C02`/`0x0C03` read. */
internal object XiberiaGameModeToggleSpec : MiLinkToggleSpec {
    override val label: String = "\u6e38\u620f\u6a21\u5f0f"

    override fun render(state: EarbudState): MiLinkToggleState =
        state.xiberiaSwitch { features.get<XiberiaGameModeFeatureState>()?.enabled }

    override fun request(
        state: EarbudState,
        checked: Boolean,
    ): XiberiaControlRequest.SetGameMode? =
        state.xiberiaChange(checked) { features.get<XiberiaGameModeFeatureState>()?.enabled }
            ?.let(XiberiaControlRequest::SetGameMode)
}

/**
 * The `降低漏音` ⇄ `空间音效` pair of `0x0803`(写)／`0x0804`(读) as one two-position switch.
 *
 * Only the degraded path renders this option now; the normal path carries the same single toggle in
 * the stock `降噪` item (`XiberiaSlotKind.SOUND_EFFECT`), because the vendor app offers the two
 * entries as one mutually exclusive choice. The switch position is the choice itself:
 *
 * - **on** = vendor `14`, `空间音效` (spatial audio, vendor key `KJ`);
 * - **off** = vendor `13`, `降低漏音` (reduce sound leakage, vendor key `LY`).
 *
 * Gating: the switch exists once the `0x0804` read answered at all — the device's own `00`（无选中）
 * answer publishes the state with no mode, and that still counts as evidence. Its checked position
 * is the reported value, so a `null` mode simply renders as off, and clicking it writes `14`.
 */
internal object XiberiaSoundEffectToggleSpec : MiLinkToggleSpec {
    override val label: String = "\u7a7a\u95f4\u97f3\u6548"

    override fun render(state: EarbudState): MiLinkToggleState {
        val effect = state.xiberiaSoundEffect()
        return MiLinkToggleState(
            checked = effect?.mode == XiberiaSoundEffectMode.SPATIAL_AUDIO,
            enabled = state.sessionActive && state.connected && effect != null,
            available = effect != null,
        )
    }

    override fun request(
        state: EarbudState,
        checked: Boolean,
    ): XiberiaControlRequest.SetSoundEffectMode? {
        val effect = state.xiberiaSoundEffect() ?: return null
        if (!state.sessionActive || !state.connected) return null
        val target = if (checked) {
            XiberiaSoundEffectMode.SPATIAL_AUDIO
        } else {
            XiberiaSoundEffectMode.LEAK_SUPPRESSION
        }
        return target
            .takeIf { mode -> mode != effect.mode }
            ?.let(XiberiaControlRequest::SetSoundEffectMode)
    }
}

/**
 * The sound-effect state the device reported over `0x0804`, or `null` when no reading arrived yet.
 *
 * A `null` state keeps the degraded switch hidden and the card slots greyed out; a state whose
 * `mode` is `null` is a real answer (the device's `00`), so the controls exist but nothing is lit.
 */
private fun EarbudState.xiberiaSoundEffect(): XiberiaSoundEffectFeatureState? =
    features.get<XiberiaSoundEffectFeatureState>()

/**
 * Hides the three stock noise items of the borrowed ANC slot and restores them on unbind.
 *
 * Only the degraded path uses this now. Only the items are hidden, never their container:
 * [NativeAncToggleMiLinkCardAdapter] ties the visibility of its own option row to that container,
 * so hiding the container would hide the options too.
 */
private class NativeNoiseItemHider private constructor(
    private val items: List<View>,
    private val originalVisibility: List<Int>,
) {
    fun hide() {
        items.forEach { item -> item.visibility = View.GONE }
    }

    fun restore() {
        items.forEachIndexed { index, item ->
            item.visibility = originalVisibility.getOrElse(index) { View.VISIBLE }
        }
    }

    companion object {
        fun attach(root: View): NativeNoiseItemHider? {
            val row = NativeAncModeRow.resolve(root) ?: return null
            val hider = NativeNoiseItemHider(
                items = row.items,
                originalVisibility = row.items.map { item -> item.visibility },
            )
            hider.hide()
            return hider
        }
    }
}

/**
 * One protocol-backed switch.
 *
 * `available` is the evidence gate: the option only exists while its own `xiberia.*` value is
 * held, so an unanswered read leaves the row hidden instead of showing a guessed position.
 */
private fun EarbudState.xiberiaSwitch(value: EarbudState.() -> Boolean?): MiLinkToggleState {
    val current = value()
    return MiLinkToggleState(
        checked = current == true,
        enabled = sessionActive && connected && current != null,
        available = current != null,
    )
}

/** A gesture becomes a request only when the option is live and the value really changes. */
private fun EarbudState.xiberiaChange(
    checked: Boolean,
    value: EarbudState.() -> Boolean?,
): Boolean? {
    val current = value() ?: return null
    return checked.takeIf { sessionActive && connected && current != checked }
}

/** MiLink marks a whole item selected (background, label and icon), so the tree is propagated. */
private fun View.setSelectedTree(selected: Boolean) {
    isSelected = selected
    if (this !is ViewGroup) return
    for (index in 0 until childCount) getChildAt(index).setSelectedTree(selected)
}

/** Last-resort label lookup for a MiLink item whose known text id is gone. */
private fun View.firstTextView(): TextView? {
    (this as? TextView)?.let { return it }
    val group = this as? ViewGroup ?: return null
    for (index in 0 until group.childCount) {
        group.getChildAt(index).firstTextView()?.let { return it }
    }
    return null
}
