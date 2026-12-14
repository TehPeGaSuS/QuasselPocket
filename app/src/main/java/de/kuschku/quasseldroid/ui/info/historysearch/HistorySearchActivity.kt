/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.ui.info.historysearch

import android.content.Context
import android.content.Intent
import de.kuschku.libquassel.protocol.BufferId
import de.kuschku.libquassel.protocol.NetworkId
import de.kuschku.quasseldroid.util.ui.settings.ServiceBoundSettingsActivity

/** Searches the whole history stored in a quassel-qt6 core (feature "HistorySearch") */
class HistorySearchActivity : ServiceBoundSettingsActivity(HistorySearchFragment()) {
  companion object {
    fun launch(context: Context, buffer: BufferId, network: NetworkId) =
      context.startActivity(intent(context, buffer, network))

    /** Messages that highlighted you, in all chats, newest first */
    fun launchHighlights(context: Context) =
      context.startActivity(Intent(context, HistorySearchActivity::class.java).apply {
        putExtra("highlights", true)
      })

    fun intent(context: Context, buffer: BufferId, network: NetworkId) =
      Intent(context, HistorySearchActivity::class.java).apply {
        putExtra("buffer_id", buffer.id)
        putExtra("network_id", network.id)
      }
  }
}
