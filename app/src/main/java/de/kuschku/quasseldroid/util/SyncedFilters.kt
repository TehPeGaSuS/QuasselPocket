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
import de.kuschku.libquassel.protocol.QVariant_
import de.kuschku.libquassel.protocol.QtType
import de.kuschku.libquassel.quassel.ExtendedFeature
import de.kuschku.libquassel.session.ISession
import de.kuschku.quasseldroid.persistence.dao.clear
import de.kuschku.quasseldroid.persistence.dao.setFiltered
import de.kuschku.quasseldroid.persistence.db.AccountDatabase
import de.kuschku.quasseldroid.persistence.db.QuasselDatabase
import de.kuschku.quasseldroid.persistence.models.Filtered
import de.kuschku.quasseldroid.persistence.util.AccountId
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers

/**
 * Per-chat message filters stored in a quassel-qt6 core (SyncedSettings), with the same keys as
 * the desktop client: "Buffer/<id|__default__>/hasMessageTypeFilter" and ".../MessageTypeFilter".
 * The local database stays the app's working copy: the core's values are copied into it, and
 * changes made here are sent to the core too.
 */
object SyncedFilters {
  private const val DEFAULT = "__default__"

  fun supported(session: ISession?) =
    session?.features?.negotiated?.hasFeature(ExtendedFeature.SyncedSettings) == true

  private fun key(buffer: String, name: String) = "Buffer/$buffer/$name"

  /** Sends a chat's filter (null: use the default) or, with buffer null, the default filter */
  fun push(session: ISession?, buffer: BufferId?, filter: Int?) {
    if (!supported(session)) return
    val settings = session!!.syncedSettings
    val id = buffer?.id?.toString() ?: DEFAULT
    if (filter == null) {
      settings.requestSet(key(id, "hasMessageTypeFilter"), QVariant.of(false, QtType.Bool))
    } else {
      settings.requestSet(key(id, "MessageTypeFilter"), QVariant.of(filter, QtType.Int))
      settings.requestSet(key(id, "hasMessageTypeFilter"), QVariant.of(true, QtType.Bool))
    }
  }

  private fun asBool(v: QVariant_?): Boolean? = when (val d = v?.data) {
    is Boolean -> d
    null -> null
    else -> d.toString().equals("true", ignoreCase = true)
  }

  private fun asInt(v: QVariant_?): Int? = when (val d = v?.data) {
    is Number -> d.toInt()
    null -> null
    else -> d.toString().toIntOrNull()
  }

  private fun apply(
    session: ISession, database: QuasselDatabase, accountDatabase: AccountDatabase,
    accountId: AccountId, bufferKey: String
  ) {
    val settings = session.syncedSettings
    val has = asBool(settings.value(key(bufferKey, "hasMessageTypeFilter"))) ?: return
    val filter = asInt(settings.value(key(bufferKey, "MessageTypeFilter")))
    if (bufferKey == DEFAULT) {
      if (has && filter != null) accountDatabase.accounts().setFiltered(accountId, filter)
      return
    }
    val buffer = BufferId(bufferKey.toIntOrNull() ?: return)
    if (has && filter != null) database.filtered().replace(Filtered.of(accountId, buffer, filter))
    else database.filtered().clear(accountId, buffer)
  }

  /** Copies the core's filters into the local database and follows later changes */
  fun follow(
    session: ISession, database: QuasselDatabase, accountDatabase: AccountDatabase,
    accountId: AccountId
  ): Disposable? {
    if (!supported(session)) return null
    val pattern = Regex("^Buffer/([^/]+)/(hasMessageTypeFilter|MessageTypeFilter)$")
    session.syncedSettings.keys()
      .mapNotNull { pattern.find(it)?.groupValues?.get(1) }
      .toSet()
      .forEach { apply(session, database, accountDatabase, accountId, it) }
    return session.syncedSettings.liveChanges()
      .observeOn(Schedulers.io())
      .subscribe { (key, _) ->
        pattern.find(key)?.groupValues?.get(1)?.let {
          apply(session, database, accountDatabase, accountId, it)
        }
      }
  }
}
