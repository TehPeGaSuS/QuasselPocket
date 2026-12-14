/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.util

import de.kuschku.libquassel.protocol.BufferId
import de.kuschku.libquassel.protocol.QVariant
import de.kuschku.libquassel.protocol.QtType
import de.kuschku.libquassel.session.ISession
import de.kuschku.quasseldroid.settings.NotificationSettings

/**
 * Per-chat notification level, stored in a quassel-qt6 core's synced settings
 * ("Buffer/<id>/NotificationLevel" = ALL, HIGHLIGHT or NONE; absent = the app's default for
 * that kind of chat), so it applies on every device.
 */
object ChatNotifications {
  private fun key(buffer: BufferId) = "Buffer/${buffer.id}/NotificationLevel"

  fun supported(session: ISession?) = SyncedFilters.supported(session)

  /** The chat's own level, or null when it follows the default */
  fun level(session: ISession?, buffer: BufferId): NotificationSettings.Level? {
    if (!supported(session)) return null
    val value = session!!.syncedSettings.value(key(buffer))?.data as? String ?: return null
    return NotificationSettings.Level.of(value)
  }

  /** null: back to the default */
  fun set(session: ISession?, buffer: BufferId, level: NotificationSettings.Level?) {
    if (!supported(session)) return
    session!!.syncedSettings.requestSet(
      key(buffer),
      level?.let { QVariant.of(it.name, QtType.QString) }
    )
  }
}
