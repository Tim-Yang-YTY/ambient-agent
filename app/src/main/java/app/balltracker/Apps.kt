package app.balltracker

import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import java.util.concurrent.ConcurrentHashMap

/**
 * What a package name means on this phone: whether it is the home screen, what it is
 * called, and whether a window class is a real screen.
 *
 * All of it is looked up once and kept, because every event asks.
 */
internal class Apps(
    private val pm: PackageManager,
    private val own: String,
    resolver: ContentResolver,
) {
    companion object {
        /**
         * Windows that come and go in front of whatever the person is doing — the shade,
         * the volume panel, a screenshot flash. A state change from one of these is not a
         * change of screen.
         */
        private val FURNITURE = setOf("com.android.systemui", "android")
    }

    /**
     * Launchers on this phone. `MATCH_DEFAULT_ONLY` + excluding `com.android.settings` and
     * `android` skips the direct-boot `FallbackHome` activity that Settings registers for
     * `CATEGORY_HOME` on stock Android.
     */
    private val home: Set<String> = run {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val defaultHome = try {
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        } catch (e: Exception) {
            null
        }
        val found = try {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo.packageName }
        } catch (e: Exception) {
            emptyList()
        }
        (listOfNotNull(defaultHome) + found + listOf(
            "com.android.launcher",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
        )).filterNot { it == "com.android.settings" || it == "android" }.toSet()
    }

    /** The keyboard's package: it is on top of a screen, it is not the screen. */
    private val ime: String? = try {
        Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
    } catch (e: Exception) {
        null
    }

    private val labels = ConcurrentHashMap<String, String>()
    private val activities = ConcurrentHashMap<String, Boolean>()

    fun isSelf(pkg: String?): Boolean = pkg == own

    fun isHome(pkg: String?): Boolean = pkg != null && pkg in home

    /** Not a screen: a system surface or the keyboard. */
    fun isFurniture(pkg: String): Boolean = pkg in FURNITURE || (ime != null && pkg == ime)

    /** The name under the icon, or the package when it cannot be read. */
    fun label(pkg: String): String = labels.getOrPut(pkg) {
        try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            pkg
        }
    }

    /**
     * Whether a window class is an Activity. A dialog, a toast or a popup menu also
     * announces itself with a window-state change; its class is not an Activity, and
     * treating it as a new screen would make the stream flicker three times per tap.
     * A missing class is given the benefit of the doubt.
     */
    fun isActivity(pkg: String, cls: String?): Boolean {
        if (cls.isNullOrEmpty()) return true
        return activities.getOrPut("$pkg/$cls") {
            try {
                pm.getActivityInfo(android.content.ComponentName(pkg, cls), 0)
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }
    }
}
