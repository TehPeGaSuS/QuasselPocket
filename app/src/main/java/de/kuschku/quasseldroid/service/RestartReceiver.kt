/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.kuschku.quasseldroid.Keys

/**
 * Reconnects after a reboot or an app update, but only if the app was connected
 * (an account selected and not disconnected by the user) (#219).
 */
class RestartReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    when (intent.action) {
      Intent.ACTION_BOOT_COMPLETED,
      Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
      else -> return
    }
    // An app update always reconnects; a reboot only with
    // Settings → Connection → Reconnect after a restart
    if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
      val enabled = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        .getBoolean(context.getString(de.kuschku.quasseldroid.R.string.preference_reconnect_on_restart_key), false)
      if (!enabled) return
    }
    val status = context.getSharedPreferences(Keys.Status.NAME, Context.MODE_PRIVATE)
    val connected = status.getLong(Keys.Status.selectedAccount, -1) != -1L &&
                    status.getBoolean(Keys.Status.reconnect, false)
    if (connected) {
      runCatching { QuasselService.launch(context) }
    }
  }
}
