package com.photobooth.kiosk

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothManager
import android.content.ContentResolver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import com.photobooth.MainActivity
import com.photobooth.core.DiagnosticLog
import com.photobooth.core.PhotoboothLog.TAG
import com.photobooth.data.settings.SettingsRepository
import com.photobooth.di.ApplicationScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** One line of the kiosk report shown in the admin panel. */
data class KioskCheck(val label: String, val ok: Boolean, val detail: String)

data class KioskStatus(
    val deviceOwner: Boolean = false,
    val lockdownActive: Boolean = false,
    val checks: List<KioskCheck> = emptyList(),
)

/**
 * Kiosk lockdown: keeps the guests inside the booth and turns off what drains the battery and is not needed
 * (Bluetooth, location, background sync, haptics). Only Wi-Fi stays on (sharing, CCAPI cameras).
 *
 * Two levels, picked automatically:
 * - **device owner** (`dpm set-device-owner`, tablet without accounts): true lock task (no home, recents, notification
 *   shade, quick settings, power menu), status bar and keyguard disabled, user restrictions for Bluetooth/location/
 *   tethering, booth as permanent home app.
 * - **fallback**: screen pinning, immersive mode, and whatever the granted permissions allow
 *   (WRITE_SECURE_SETTINGS through adb: location off, heads-up notifications off, PIN to unpin).
 *
 * Every system value changed is saved first and put back by [exitLockdown], so leaving kiosk mode restores the tablet.
 */
@Singleton
class KioskManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = KioskAdminReceiver.component(context)
    private val saved = context.getSharedPreferences("kiosk_restore", Context.MODE_PRIVATE)

    private val _status = MutableStateFlow(KioskStatus())
    val status: StateFlow<KioskStatus> = _status.asStateFlow()

    val isDeviceOwner: Boolean get() = dpm.isDeviceOwnerApp(context.packageName)

    private fun canWriteSecure() =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    // ---- Enter -------------------------------------------------------------------------------

    /** Applies every lockdown measure available, then starts lock task (true kiosk as device owner, pinning otherwise). */
    fun enterLockdown(activity: Activity) {
        val owner = isDeviceOwner
        if (owner) applyOwnerPolicies() else applyFallbackSettings()
        applyCommonSettings()
        // Haptics: the app's own views never vibrate, whatever the system setting.
        activity.window.decorView.isHapticFeedbackEnabled = false
        val am = activity.getSystemService(ActivityManager::class.java)
        if (am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE) {
            runCatching { activity.startLockTask() }.onFailure { Log.w(TAG, "Kiosk: startLockTask failed: ${it.message}") }
        }
        saved.edit().putBoolean(KEY_ACTIVE, true).apply()
        refresh(activity)
        // The system reports the pinned/locked state a moment after startLockTask: read it again then.
        scope.launch {
            delay(LOCK_STATE_SETTLE_MS)
            refresh(activity)
        }
        DiagnosticLog.event("Kiosk: lockdown applied (deviceOwner=$owner) ${_status.value.checks.joinToString { "${it.label}=${it.ok}" }}")
    }

    private fun applyOwnerPolicies() = runCatching {
        // System UI is allow-listed only so its USB permission dialog (camera, printer) can still open over the booth;
        // the shade, quick settings and navigation stay blocked by the lock task features below.
        dpm.setLockTaskPackages(admin, lockTaskPackages())
        // Nothing of the system UI is reachable: no home, recents, notifications, quick settings, power menu.
        dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        dpm.setStatusBarDisabled(admin, true)
        dpm.setKeyguardDisabled(admin, true)
        if (!saved.contains(KEY_LOCATION)) {
            saved.edit().putBoolean(KEY_LOCATION, context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true).apply()
        }
        dpm.setLocationEnabled(admin, false)
        ownerRestrictions().forEach { r ->
            runCatching { dpm.addUserRestriction(admin, r) }.onFailure { Log.w(TAG, "Kiosk: restriction $r: ${it.message}") }
        }
        // The booth comes back by itself after a reboot or a crash.
        val home = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        dpm.addPersistentPreferredActivity(admin, home, android.content.ComponentName(context, MainActivity::class.java))
        // Wi-Fi is the one radio the booth needs (sharing, CCAPI cameras).
        val wifi = context.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        if (wifi != null && !wifi.isWifiEnabled) wifi.setWifiEnabled(true)
    }.onFailure { DiagnosticLog.event("Kiosk: device owner policy failed: ${it.message}") }

    /** Without device owner: secure settings when WRITE_SECURE_SETTINGS was granted over adb. */
    private fun applyFallbackSettings() {
        if (!canWriteSecure()) return
        saveAndPut(Scope.SECURE, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF.toString())
        // Unpinning then asks for the tablet's PIN (only meaningful when a screen lock is set).
        if (context.getSystemService(KeyguardManager::class.java).isDeviceSecure) saveAndPut(Scope.SECURE, LOCK_TO_APP_EXIT_LOCKED, "1")
    }

    /** Measures that work at both levels. */
    private fun applyCommonSettings() {
        if (canWriteSecure()) saveAndPut(Scope.GLOBAL, HEADS_UP, "0")
        // Background account sync (WRITE_SYNC_SETTINGS is a normal permission).
        runCatching {
            if (!saved.contains(KEY_SYNC)) saved.edit().putBoolean(KEY_SYNC, ContentResolver.getMasterSyncAutomatically()).apply()
            ContentResolver.setMasterSyncAutomatically(false)
        }.onFailure { Log.w(TAG, "Kiosk: master sync: ${it.message}") }
        // System-wide touch vibration: needs "modify system settings" (granted with appops, see docs/kiosk.md).
        if (Settings.System.canWrite(context)) saveAndPut(Scope.SYSTEM, Settings.System.HAPTIC_FEEDBACK_ENABLED, "0")
    }

    // A package that is not installed is simply ignored by the system.
    private fun lockTaskPackages(): Array<String> = (listOf(context.packageName) + USB_DIALOG_PACKAGES).toTypedArray()

    // ---- Exit --------------------------------------------------------------------------------

    /** Ends lock task and puts back every policy and setting changed by [enterLockdown]. */
    fun exitLockdown(activity: Activity?) {
        activity?.let { a ->
            // Unconditionally: a pin requested a moment ago may not be reported yet but would still take effect.
            runCatching { a.stopLockTask() }.onFailure { Log.w(TAG, "Kiosk: stopLockTask failed: ${it.message}") }
            a.window.decorView.isHapticFeedbackEnabled = true
        }
        if (isDeviceOwner) clearOwnerPolicies()
        restoreSettings()
        saved.edit().putBoolean(KEY_ACTIVE, false).apply()
        refresh(activity)
        DiagnosticLog.event("Kiosk: lockdown removed, settings restored")
    }

    private fun clearOwnerPolicies() = runCatching {
        dpm.setStatusBarDisabled(admin, false)
        dpm.setKeyguardDisabled(admin, false)
        ownerRestrictions().forEach { r -> runCatching { dpm.clearUserRestriction(admin, r) } }
        if (saved.getBoolean(KEY_LOCATION, false)) dpm.setLocationEnabled(admin, true)
        saved.edit().remove(KEY_LOCATION).apply()
        dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
        dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        dpm.setLockTaskPackages(admin, emptyArray())
    }.onFailure { DiagnosticLog.event("Kiosk: clearing device owner policies failed: ${it.message}") }

    /**
     * Leaves kiosk mode and gives up device ownership for good: the tablet is a normal tablet again and the admin can
     * be uninstalled. Setting it again needs adb (and no account on the tablet).
     */
    fun removeDeviceOwner(activity: Activity?): Boolean {
        exitLockdown(activity)
        scope.launch { settings.setKioskMode(false) }
        if (!isDeviceOwner) return true
        return runCatching {
            @Suppress("DEPRECATION")
            dpm.clearDeviceOwnerApp(context.packageName)
            DiagnosticLog.event("Kiosk: device owner removed")
            true
        }.getOrElse {
            DiagnosticLog.event("Kiosk: clearDeviceOwnerApp failed: ${it.message}")
            false
        }.also { refresh(activity) }
    }

    /** adb escape hatch (see [KioskEscapeReceiver]): no activity at hand, lock task ends when the packages are cleared. */
    fun emergencyExit(removeOwner: Boolean) {
        scope.launch { settings.setKioskMode(false) }
        if (removeOwner) removeDeviceOwner(null) else exitLockdown(null)
    }

    // ---- Settings bookkeeping ------------------------------------------------------------------

    private enum class Scope { SYSTEM, SECURE, GLOBAL }

    private fun read(scope: Scope, name: String): String? = when (scope) {
        Scope.SYSTEM -> Settings.System.getString(context.contentResolver, name)
        Scope.SECURE -> Settings.Secure.getString(context.contentResolver, name)
        Scope.GLOBAL -> Settings.Global.getString(context.contentResolver, name)
    }

    private fun write(scope: Scope, name: String, value: String?): Boolean = runCatching {
        when (scope) {
            Scope.SYSTEM -> Settings.System.putString(context.contentResolver, name, value)
            Scope.SECURE -> Settings.Secure.putString(context.contentResolver, name, value)
            Scope.GLOBAL -> Settings.Global.putString(context.contentResolver, name, value)
        }
    }.onFailure { Log.w(TAG, "Kiosk: cannot write $scope/$name: ${it.message}") }.getOrDefault(false)

    /** Remembers the original value once (a second lockdown must not overwrite it with ours), then sets [value]. */
    private fun saveAndPut(scope: Scope, name: String, value: String) {
        val key = "${scope.name}/$name"
        if (!saved.contains(key)) saved.edit().putString(key, read(scope, name) ?: NULL_MARK).apply()
        if (read(scope, name) != value) write(scope, name, value)
    }

    private fun restoreSettings() {
        val edit = saved.edit()
        for ((key, original) in saved.all) {
            when {
                key == KEY_SYNC -> runCatching { ContentResolver.setMasterSyncAutomatically(original as Boolean) }
                key.contains('/') -> {
                    val (scopeName, name) = key.split('/', limit = 2)
                    val value = (original as? String)?.takeIf { it != NULL_MARK } ?: continue
                    write(Scope.valueOf(scopeName), name, value)
                }
                else -> continue
            }
            edit.remove(key)
        }
        edit.apply()
    }

    // ---- Report ------------------------------------------------------------------------------

    /** What is really in effect on this tablet, for the admin panel (French). */
    fun refresh(activity: Activity? = null): KioskStatus {
        val owner = isDeviceOwner
        val pm = context.packageManager
        val am = context.getSystemService(ActivityManager::class.java)
        val lockState = am.lockTaskModeState
        val checks = buildList {
            add(
                KioskCheck(
                    "Propriétaire de l'appareil", owner,
                    if (owner) "Verrouillage complet disponible" else "Non : épinglage d'écran seulement (voir docs/kiosk.md)",
                ),
            )
            add(
                KioskCheck(
                    "Verrouillage de l'app", lockState != ActivityManager.LOCK_TASK_MODE_NONE,
                    when (lockState) {
                        ActivityManager.LOCK_TASK_MODE_LOCKED -> "Mode kiosque : accueil, récents, notifications et réglages rapides bloqués"
                        ActivityManager.LOCK_TASK_MODE_PINNED -> "Épinglage d'écran : quittable par le geste d'Android"
                        else -> "Inactif"
                    },
                ),
            )
            val bt = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (bt != null) {
                @Suppress("MissingPermission")
                val on = runCatching { bt.isEnabled }.getOrDefault(false)
                add(KioskCheck("Bluetooth coupé", !on, if (on) (if (owner) "Restriction en cours d'application" else "À couper à la main (impossible sans propriétaire)") else "OK"))
            }
            val location = context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
            add(KioskCheck("Localisation coupée", !location, if (location) (if (owner || canWriteSecure()) (if (saved.getBoolean(KEY_ACTIVE, false)) "Refusé par le système" else "Sera coupée à l'activation du kiosque") else "À couper à la main, ou accorder WRITE_SECURE_SETTINGS") else "OK"))
            add(KioskCheck("Synchronisation auto coupée", !ContentResolver.getMasterSyncAutomatically(), "Comptes : synchro en arrière-plan"))
            val haptic = Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 1
            add(KioskCheck("Vibrations au toucher coupées", !haptic, if (haptic) "Coupées dans l'app ; système : accorder « modifier les paramètres système »" else "OK"))
            if (pm.hasSystemFeature(PackageManager.FEATURE_NFC)) {
                val nfc = NfcAdapter.getDefaultAdapter(context)?.isEnabled == true
                add(
                    KioskCheck(
                        "NFC coupé", !nfc,
                        when {
                            !nfc -> "OK"
                            owner -> "Restriction en cours d'application"
                            else -> "À couper à la main (Réglages › Connexions › NFC) : sans propriétaire, Android le réserve aux apps système"
                        },
                    ),
                )
            }
            if (pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
                val data = Settings.Global.getInt(context.contentResolver, "mobile_data", 0) == 1
                add(KioskCheck("Données mobiles coupées", !data, if (data) "À couper à la main" else "OK"))
            }
            val wifi = context.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
            add(KioskCheck("Wi-Fi allumé", wifi, if (wifi) "Gardé pour le partage et les appareils CCAPI" else "À rallumer"))
            add(KioskCheck("WRITE_SECURE_SETTINGS", canWriteSecure(), if (canWriteSecure()) "Accordé" else "Non accordé (adb shell pm grant …)"))
        }
        return KioskStatus(owner, saved.getBoolean(KEY_ACTIVE, false), checks).also { _status.value = it }
    }

    companion object {
        private const val KEY_ACTIVE = "active"
        private const val LOCK_STATE_SETTLE_MS = 1_000L
        private const val KEY_SYNC = "masterSync"
        private const val KEY_LOCATION = "ownerLocation"
        private const val NULL_MARK = "\u0000null"
        private const val LOCK_TO_APP_EXIT_LOCKED = "lock_to_app_exit_locked"
        private const val HEADS_UP = "heads_up_notifications_enabled"

        /** Packages that host the USB permission dialog (AOSP and Samsung put it in System UI). */
        private val USB_DIALOG_PACKAGES = listOf("com.android.systemui")

        /**
         * Restrictions that switch radios off (not only lock their settings): Bluetooth, Wi-Fi hotspot (the app does
         * not use one: the "hotspot" of PinAndHotspot.kt is a touch area), NFC and UWB (Android 14+).
         */
        private fun ownerRestrictions(): List<String> = buildList {
            add(UserManager.DISALLOW_BLUETOOTH)
            add(UserManager.DISALLOW_CONFIG_BLUETOOTH)
            add(UserManager.DISALLOW_BLUETOOTH_SHARING)
            add(UserManager.DISALLOW_CONFIG_TETHERING)
            add(UserManager.DISALLOW_SHARE_LOCATION)
            add(UserManager.DISALLOW_CONFIG_LOCATION)
            add(UserManager.DISALLOW_OUTGOING_BEAM)
            add(UserManager.DISALLOW_CREATE_WINDOWS)
            add(UserManager.DISALLOW_ADD_USER)
            add(UserManager.DISALLOW_DATA_ROAMING)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(UserManager.DISALLOW_WIFI_TETHERING)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(UserManager.DISALLOW_NEAR_FIELD_COMMUNICATION_RADIO)
                add(UserManager.DISALLOW_ULTRA_WIDEBAND_RADIO)
            }
        }

        fun from(context: Context): KioskManager =
            EntryPointAccessors.fromApplication(context.applicationContext, KioskEntryPoint::class.java).kioskManager()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface KioskEntryPoint {
    fun kioskManager(): KioskManager
}
