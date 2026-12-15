/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.util

import android.content.Context
import de.kuschku.libquassel.protocol.BufferId
import de.kuschku.libquassel.protocol.QVariant
import de.kuschku.libquassel.protocol.QtType
import de.kuschku.libquassel.session.ISession
import io.reactivex.Observable
import io.reactivex.subjects.BehaviorSubject

/**
 * Chats pinned to the top of their network in the chat list. With a quassel-qt6 core the pins
 * live in its synced settings ("Buffer/<id>/Pinned" = "1"), so every device shows them;
 * otherwise they're kept on this device.
 */
object PinnedChats {
  private const val PREFS = "pinned_chats"
  private const val KEY = "buffers"
  private val KEY_PATTERN = Regex("^Buffer/(-?\\d+)/Pinned$")
  private fun key(buffer: BufferId) = "Buffer/${buffer.id}/Pinned"

  private var local: BehaviorSubject<Set<BufferId>>? = null
  private fun local(context: Context): BehaviorSubject<Set<BufferId>> = local ?: BehaviorSubject.createDefault(
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()
      .mapNotNull { it.toIntOrNull()?.let(::BufferId) }.toSet()
  ).also { local = it }

  fun live(context: Context, session: ISession?): Observable<Set<BufferId>> =
    if (SyncedFilters.supported(session)) session!!.syncedSettings.liveValues().map { values ->
      values.mapNotNull { (k, v) ->
        KEY_PATTERN.find(k)?.groupValues?.get(1)?.toIntOrNull()
          ?.takeIf { (v.data as? String) == "1" }?.let(::BufferId)
      }.toSet()
    } else local(context)

  fun isPinned(context: Context, session: ISession?, buffer: BufferId): Boolean =
    if (SyncedFilters.supported(session)) (session!!.syncedSettings.value(key(buffer))?.data as? String) == "1"
    else buffer in local(context).value.orEmpty()

  fun set(context: Context, session: ISession?, buffer: BufferId, pinned: Boolean) {
    if (SyncedFilters.supported(session)) {
      session!!.syncedSettings.requestSet(key(buffer), if (pinned) QVariant.of("1", QtType.QString) else null)
      return
    }
    val subject = local(context)
    val next = subject.value.orEmpty().let { if (pinned) it + buffer else it - buffer }
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putStringSet(KEY, next.map { it.id.toString() }.toSet()).apply()
    subject.onNext(next)
  }
}
