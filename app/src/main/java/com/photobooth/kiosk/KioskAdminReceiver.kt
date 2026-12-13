package com.photobooth.kiosk

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.photobooth.core.DiagnosticLog

/**
 * Device admin of the booth. Made device owner with
 * `adb shell dpm set-device-owner com.photobooth/.kiosk.KioskAdminReceiver` (tablet without any account), it lets the
 * app lock the tablet down completely; see docs/kiosk.md.
 */
class KioskAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        DiagnosticLog.event("Kiosk: device admin enabled")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        DiagnosticLog.event("Kiosk: device admin disabled")
    }

    companion object {
        fun component(context: Context) = ComponentName(context, KioskAdminReceiver::class.java)
    }
}

/**
 * Escape hatch over USB when the screen cannot be used:
 * `adb shell am broadcast -a com.photobooth.KIOSK_EXIT -n com.photobooth/.kiosk.KioskEscapeReceiver [--ez removeOwner true]`.
 * Guarded by the DUMP permission, which the adb shell holds and ordinary apps cannot get.
 */
class KioskEscapeReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val removeOwner = intent.getBooleanExtra("removeOwner", false)
        DiagnosticLog.event("Kiosk: escape broadcast received (removeOwner=$removeOwner)")
        KioskManager.from(context).emergencyExit(removeOwner)
    }
}
