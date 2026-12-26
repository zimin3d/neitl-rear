package com.neitl.rear.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.display.RearDisplayHelper

class RearBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val prefs = RearPrefs(context)
        if (!prefs.isAutoKeepOnRear()) return
        if (!RearDisplayHelper.hasShizukuPermission()) return
        try {
            RearKeeperService.start(context, showNow = false)
        } catch (_: Throwable) {
        }
    }
}
