package github.tornaco.android.thanos.core.util

import android.os.Build

/**
 * Small API-level subset of Thanox OsUtils used by the migrated public AMS helpers.
 * Device/ROM detection routines remain in the mirrored upstream tree for later ports.
 */
object OsUtils {
    @JvmStatic
    fun isQOrAbove(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
}
