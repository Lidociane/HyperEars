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
import dev.hyperears.integration.XiberiaSoundEffectFeatureState
import dev.hyperears.integration.XiberiaSoundEffectMode
import java.lang.ref.WeakReference

/**
 * Presents the three XIBERIA MC20 protocol controls through MiLink's own three-state noise row.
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
 * | stock item | label | write | read | evidence |
 * |---|---|---|---|---|
 * | `通透` | `游戏模式` | `0x0C01` `1`/`0` | `0x0C02` | command 【实证】, MC20 answer 【推断】 |
 * | `降噪` | `空间音效` | `0x0803` `14` | `0x0804`（回 `0E`） | 厂家 App 实测帧 【实证】 |
 * | `关闭` | `降低漏音` | `0x0803` `13` | `0x0804`（回 `0D`） | 厂家 App 实测帧 【实证】 |
 *
 * The sound-effect slots are **read-confirmed**: `0x0804` answers with the current value (`13` /
 * `14`), so the highlighted slot is the device's own statement and a click only becomes visible
 * after the readback arrived. See [XiberiaSoundEffectFeatureState].
 *
 * The items keep their ids, classes, layout params and icon carriers, so MiLink's own refresh of
 * the row keeps working; only the label text, the content description, the click listener and the
 * selection/enabled state are the module's. MiLink re-applies its own label and listener on every
 * render of the accessory card, so every [MiLinkCardBinding.render] rewrites both again
 * 【推断可行：需实机确认 MiLink 刷新顺序】.
 *
 * **Mutual exclusion**: the host row is a single-select radio group, but the module's three slots
 * are not one exclusive choice — `游戏模式` is an independent switch, while `降低漏音` and
 * `空间音效` are the two mutually exclusive values of the same sound-effect write. The compromise
 * is to use the native visuals as a multi-highlight: each slot is highlighted from its own device
 * value, so the two sound-effect slots are never highlighted together (the device domain is
 * exclusive), while `游戏模式` may be highlighted next to either of them. Clicking `游戏模式` when
 * it is highlighted sends `0` and therefore turns the game mode off again; clicking a sound-effect
 * slot selects that mode (the pair has no "neither" state on this device, see
 * [XiberiaSoundEffectMode]).
 *
 * **Gating** follows the module rule "a legal read unlocks its control": a slot is clickable and
 * highlighted only while its own `xiberia.*` value exists. For the two sound-effect slots that
 * means the value itself — the `0x0804` answer must have carried `13`／`14` — so a slot without a
 * value never shows a guessed position: it stays on our label, unhighlighted and greyed out, and a
 * disconnected session greys out all three.
 *
 * **Volume** is not on the card: HyperOS's system volume card already controls the stream, so the
 * former `音量档` value and its `−`/`+` panel (`XiberiaVolumeDetails`) are gone, together with the
 * `0x0601`/`0x0602` control and its active query.
 *
 * **Degraded path**: if the stock row cannot be resolved or its items no longer carry a text view
 * (`runCatching`, e.g. an upstream MiLink layout change), binding falls back to the previous
 * presentation — the three native items hidden by [NativeNoiseItemHider] plus two module-owned
 * switch options in the stock option row — and logs a warning. Nothing is written to the device by
 * either path before a legal read.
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
                    "spatial=${projected.spatialAudio.enabled}/${projected.spatialAudio.selected} " +
                    "leak=${projected.leakSuppression.enabled}/" +
                    "${projected.leakSuppression.selected} " +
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
     * One gesture is one request, and only when that slot's own value is held.
     *
     * The request never travels through MiLink's noise plumbing: this listener builds the
     * `XiberiaControlRequest` directly and hands it to
     * [MiLinkCardEnvironment.controlSender], so an adapter without `noiseControl` cannot be
     * refused by `hookNoiseCommand` (`HEADSET_OPERATION_UNSUPPORTED`) on this path. `游戏模式` is
     * the only slot that toggles (its value is a boolean); the two sound-effect slots select their
     * mode and do nothing while already selected.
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
            label.text = kind.label
            label.contentDescription = kind.label
            item.contentDescription = kind.label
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
    /** Stock `通透`; the MC20 has no transparency, so the slot carries `0x0C01`. */
    GAME_MODE(NoiseMode.TRANSPARENCY, "\u6e38\u620f\u6a21\u5f0f"),

    /** Stock `降噪`; carries `0x0803` value `14` (spatial audio, vendor key `KJ`). */
    SPATIAL_AUDIO(NoiseMode.ANC, "\u7a7a\u95f4\u97f3\u6548"),

    /** Stock `关闭`; carries `0x0803` value `13` (reduce sound leakage, vendor key `LY`). */
    LEAK_SUPPRESSION(NoiseMode.OFF, "\u964d\u4f4e\u6f0f\u97f3"),
}

/** The projected state of one slot: highlight and clickability only, never a guessed value. */
internal data class XiberiaSlotState(
    val selected: Boolean,
    val enabled: Boolean,
)

/** The whole row, one entry per [XiberiaSlotKind]. */
internal data class XiberiaSlotCardState(
    val gameMode: XiberiaSlotState,
    val spatialAudio: XiberiaSlotState,
    val leakSuppression: XiberiaSlotState,
) {
    fun stateOf(kind: XiberiaSlotKind): XiberiaSlotState = when (kind) {
        XiberiaSlotKind.GAME_MODE -> gameMode
        XiberiaSlotKind.SPATIAL_AUDIO -> spatialAudio
        XiberiaSlotKind.LEAK_SUPPRESSION -> leakSuppression
    }
}

/**
 * Turns one [EarbudState] into the three slots and one click into one request.
 *
 * Presentation policy only, so the gating rule is stated exactly once: a slot exists only while
 * its own `xiberia.*` value is held, and it is highlightable/clickable only while the session is
 * live. `游戏模式` reads `xiberia.game_mode`; both sound-effect slots read the single
 * `xiberia.sound_effect` value, which is why they can never be highlighted together. The pair is
 * unlocked by the *value* of the `0x0804` read, not by the mere presence of the state: the answer
 * carries the current `13`／`14`, so a state without a mode is still "no reading yet" and keeps
 * both slots greyed out. A click therefore always has a real device position to compare against.
 */
internal object XiberiaSlotCardPolicy {
    fun render(state: EarbudState): XiberiaSlotCardState {
        val live = state.live
        // A published mode is the evidence gate: only the `0x0804` answer carries it (`13`／`14`).
        // Without it the two slots stay on our labels, unhighlighted and greyed out, so no
        // position is ever guessed from a missing answer.
        val effectMode = state.features.get<XiberiaSoundEffectFeatureState>()?.mode
        val gameMode = state.features.get<XiberiaGameModeFeatureState>()?.enabled
        val effectEnabled = live && effectMode != null
        return XiberiaSlotCardState(
            gameMode = XiberiaSlotState(
                selected = gameMode == true,
                enabled = live && gameMode != null,
            ),
            spatialAudio = XiberiaSlotState(
                selected = effectMode == XiberiaSoundEffectMode.SPATIAL_AUDIO,
                enabled = effectEnabled,
            ),
            leakSuppression = XiberiaSlotState(
                selected = effectMode == XiberiaSoundEffectMode.LEAK_SUPPRESSION,
                enabled = effectEnabled,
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
            // Only a *published* mode is a device statement: a state without one (`mode = null`)
            // simply means the `0x0804` read has not answered yet, so nothing is claimed here.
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

        XiberiaSlotKind.SPATIAL_AUDIO ->
            soundEffect(state, XiberiaSoundEffectMode.SPATIAL_AUDIO)

        XiberiaSlotKind.LEAK_SUPPRESSION ->
            soundEffect(state, XiberiaSoundEffectMode.LEAK_SUPPRESSION)
    }

    /**
     * Selecting the mode the device already reports is not a request.
     *
     * A state without a mode (`mode = null`) means the `0x0804` read has not answered yet, and
     * both slots are greyed out in that case, so the gesture produces nothing instead of a frame
     * whose result the card could not show.
     */
    private fun soundEffect(
        state: EarbudState,
        mode: XiberiaSoundEffectMode,
    ): XiberiaControlRequest? {
        val current = state.features.get<XiberiaSoundEffectFeatureState>()?.mode ?: return null
        if (!state.live || current == mode) return null
        return XiberiaControlRequest.SetSoundEffectMode(mode)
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
 * Only the degraded path renders this option now; the normal path maps the pair onto the two stock
 * noise items (`降噪` = 空间音效, `关闭` = 降低漏音). The vendor app offers the two entries as a
 * mutually exclusive choice, and the host row can only carry a two-position switch, so the switch
 * position is the choice itself:
 *
 * - **on** = vendor `14`, `空间音效` (spatial audio, vendor key `KJ`);
 * - **off** = vendor `13`, `降低漏音` (reduce sound leakage, vendor key `LY`).
 *
 * Gating: the switch exists only once the `0x0804` read reported a value, and its checked position
 * is that reported value — the read and the write share the `13`／`14` domain, so no optimistic
 * position is needed. An unanswered read hides the row instead of showing a guessed position.
 */
internal object XiberiaSoundEffectToggleSpec : MiLinkToggleSpec {
    override val label: String = "\u7a7a\u95f4\u97f3\u6548"

    override fun render(state: EarbudState): MiLinkToggleState {
        val mode = state.xiberiaSoundEffect()
        return MiLinkToggleState(
            checked = mode == XiberiaSoundEffectMode.SPATIAL_AUDIO,
            enabled = state.sessionActive && state.connected && mode != null,
            available = mode != null,
        )
    }

    override fun request(
        state: EarbudState,
        checked: Boolean,
    ): XiberiaControlRequest.SetSoundEffectMode? {
        val current = state.xiberiaSoundEffect() ?: return null
        if (!state.sessionActive || !state.connected) return null
        val target = if (checked) {
            XiberiaSoundEffectMode.SPATIAL_AUDIO
        } else {
            XiberiaSoundEffectMode.LEAK_SUPPRESSION
        }
        return target
            .takeIf { mode -> mode != current }
            ?.let(XiberiaControlRequest::SetSoundEffectMode)
    }
}

/**
 * The sound-effect mode the device reported over `0x0804`, or `null` when no reading arrived yet.
 *
 * A `null` value keeps the degraded switch hidden and both card slots greyed out, so neither path
 * shows a position the device never stated.
 */
private fun EarbudState.xiberiaSoundEffect(): XiberiaSoundEffectMode? =
    features.get<XiberiaSoundEffectFeatureState>()?.mode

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
