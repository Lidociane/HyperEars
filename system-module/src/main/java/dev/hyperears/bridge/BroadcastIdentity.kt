package dev.hyperears.bridge

import android.app.BroadcastOptions
import android.content.Context
import android.content.Intent

/** The platform supplies both fields; Intent extras are never treated as sender credentials. */
internal object BroadcastIdentity {
    /**
     * Accepts a state or control sender that is exactly [expected].
     *
     * The sender identity always comes from the platform, which keeps this an authentication
     * check rather than a self-declared extra.
     */
    fun accepts(context: Context, sender: String?, uid: Int, expected: String): Boolean {
        if (sender == null || uid < 0 || sender != expected) return false
        return acceptsUid(context, uid, expected)
    }

    /**
     * Accepts a sender whose UID belongs to [expected].
     *
     * The UID always comes from the platform; the package mapping is resolved by the receiver's
     * PackageManager. This fallback keeps authenticated control possible when a caller does not
     * opt in to sharing its package name with the receiver.
     */
    fun acceptsUid(context: Context, uid: Int, expected: String): Boolean {
        if (uid < 0) return false
        return context.packageManager.getPackagesForUid(uid).orEmpty().any { it == expected }
    }

    fun send(context: Context, intent: Intent) {
        context.sendBroadcast(
            intent,
            null,
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
        )
    }
}
