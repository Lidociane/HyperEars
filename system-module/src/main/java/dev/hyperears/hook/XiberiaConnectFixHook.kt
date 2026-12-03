package dev.hyperears.hook

import android.bluetooth.BluetoothDevice
import java.util.Collections
import java.util.WeakHashMap

/**
 * Restores the scan result a XIBERIA connect session needs before its non-null assertion runs.
 *
 * com.cchip.desheng connects through
 * BTSppLink$Connector.run -> SppManager$1.onConnected -> SppManager.reportSppConnected ->
 * BtConnectVm$sppConnectStateListener$1.onSppConnected -> onShakeHandSuc -> addDev /
 * addDevVisitorMode. Both leaves read the Kotlin non-null field BtConnectVm.bleScanResult with
 * `!!`, while onSppDisConnected clears that field to null without unregistering the listener.
 * After one failed or timed-out attempt the next successful connect therefore throws NPE inside
 * reportSppConnected, which has no try/catch; Connector catches it as a connect failure and
 * closes the socket it just opened, so the headset appears to connect and drop within milliseconds.
 *
 * The listener lifecycle cannot be repaired from here, so this hook keeps the value carried by
 * the most recent connectDev(...) call per BtConnectVm instance and writes it back right before
 * addDev / addDevVisitorMode touch the field. With nothing cached the original method is skipped
 * instead of running into the assertion: losing one device registration is recoverable, tearing
 * down a fresh socket is not. Every reflective step is best-effort, so an app update that moves
 * these members only costs this workaround.
 */
internal class XiberiaConnectFixHook : HookContext() {
    private val lastScanResults: MutableMap<Any, Any> =
        Collections.synchronizedMap(WeakHashMap<Any, Any>())

    override fun install() {
        if (findClassOrNull(BT_CONNECT_VM) == null) {
            ModuleLog.warn(HOOK_TAG, "$BT_CONNECT_VM not found, connect fix inactive")
            return
        }

        runCatching {
            val bleScanResultClass = findClassOrNull(BLE_SCAN_RESULT)
            val connectDev = if (bleScanResultClass != null) {
                findMethod(BT_CONNECT_VM, "connectDev", bleScanResultClass)
            } else {
                findMethodByParamCount(BT_CONNECT_VM, "connectDev", 1)
            }
            hookAfter(connectDev) {
                val viewModel = instance ?: return@hookAfter
                // connectDev stores its parameter in bleScanResult; the argument is the fallback
                // for the case where the field is assigned later or the accessor is unavailable.
                val current = runCatching { callMethod(viewModel, GET_BLE_SCAN_RESULT) }
                    .onFailure {
                        ModuleLog.warn(HOOK_TAG, "getBleScanResult failed after connectDev", it)
                    }
                    .getOrNull()
                    ?: args.getOrNull(0)
                    ?: return@hookAfter
                lastScanResults[viewModel] = current
                ModuleLog.debug(HOOK_TAG) {
                    "cached bleScanResult=${current.javaClass.name} " +
                        "for ${viewModel.javaClass.name}"
                }
            }
        }.onFailure { ModuleLog.warn(HOOK_TAG, "connectDev hook unavailable", it) }

        installRestore("addDev")
        installRestore("addDevVisitorMode")
    }

    /** Covers one `(BluetoothDevice)` consumer that dereferences bleScanResult. */
    private fun installRestore(methodName: String) {
        runCatching {
            hookBefore(findMethod(BT_CONNECT_VM, methodName, BluetoothDevice::class.java)) {
                val viewModel = instance ?: return@hookBefore
                val current = runCatching { callMethod(viewModel, GET_BLE_SCAN_RESULT) }
                    .onFailure {
                        ModuleLog.warn(HOOK_TAG, "getBleScanResult failed before $methodName", it)
                    }
                    .getOrNull()
                if (current != null) {
                    ModuleLog.debug(HOOK_TAG) { "$methodName passthrough, bleScanResult present" }
                    return@hookBefore
                }

                val cached = lastScanResults[viewModel]
                if (cached == null) {
                    // Skipping the original method keeps the NPE out of reportSppConnected, so
                    // Connector no longer treats a successful handshake as a failed connect.
                    result = null
                    ModuleLog.debug(HOOK_TAG) {
                        "$methodName skipped, no cached bleScanResult for " +
                            viewModel.javaClass.name
                    }
                    return@hookBefore
                }

                val restored = runCatching { callMethod(viewModel, SET_BLE_SCAN_RESULT, cached) }
                if (restored.isSuccess) {
                    ModuleLog.debug(HOOK_TAG) {
                        "$methodName restored cached bleScanResult=${cached.javaClass.name}"
                    }
                    return@hookBefore
                }
                result = null
                ModuleLog.warn(
                    HOOK_TAG,
                    "$methodName skipped, setBleScanResult failed",
                    restored.exceptionOrNull(),
                )
            }
        }.onFailure { ModuleLog.warn(HOOK_TAG, "$methodName hook unavailable", it) }
    }

    private companion object {
        const val HOOK_TAG = "XiberiaConnectFix"
        const val BT_CONNECT_VM = "com.cchip.desheng.devadd.vm.BtConnectVm"
        const val BLE_SCAN_RESULT = "com.cchip.desheng.devadd.bean.BleScanResult"
        const val GET_BLE_SCAN_RESULT = "getBleScanResult"
        const val SET_BLE_SCAN_RESULT = "setBleScanResult"
    }
}
