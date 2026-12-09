package com.juice.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.juice.JuiceApplication
import com.juice.notify.ReminderScheduler
import com.juice.overlay.OverlayPermission
import com.juice.overlay.OverlayService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Clock

/**
 * After a reboot or an app update, sets the reminder alarms again (alarms do not survive a reboot) whatever the overlay
 * permission, Routines due on a later day included, and after a reboot brings the trigger strip back only when overlay
 * permission is granted.
 */
class BootReceiver : BroadcastReceiver() {
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var clock: Clock = Clock.systemDefaultZone()

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (shouldStartStrip(intent.action, OverlayPermission.isGranted(context))) {
            OverlayService.start(context)
        }
        val pending = goAsync()
        scope.launch {
            try {
                val repository = (context.applicationContext as JuiceApplication).container.items
                ReminderScheduler(context, clock).rescheduleAll(repository.allActive())
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        fun shouldStartStrip(action: String?, overlayGranted: Boolean): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED && overlayGranted
    }
}
