/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.ui.info.logexport

import android.content.Context
import android.content.Intent
import de.kuschku.quasseldroid.util.ui.settings.ServiceBoundSettingsActivity

/** Log exports built by a quassel-qt6 core (feature "LogExport") */
class LogExportActivity : ServiceBoundSettingsActivity(LogExportFragment()) {
  companion object {
    fun launch(context: Context) = context.startActivity(Intent(context, LogExportActivity::class.java))
  }
}
