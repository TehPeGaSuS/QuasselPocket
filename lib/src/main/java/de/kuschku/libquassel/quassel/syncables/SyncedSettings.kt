/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.libquassel.quassel.syncables

import de.kuschku.libquassel.protocol.*
import de.kuschku.libquassel.quassel.syncables.interfaces.ISyncedSettings
import de.kuschku.libquassel.session.SignalProxy
import io.reactivex.Observable
import io.reactivex.subjects.BehaviorSubject
import io.reactivex.subjects.PublishSubject

/**
 * Key/value settings stored in a quassel-qt6 core (feature "SyncedSettings"), e.g. per-chat
 * message filters ("Buffer/<id>/MessageTypeFilter") and MONITOR lists ("Monitor/<networkId>").
 */
class SyncedSettings(proxy: SignalProxy) : SyncableObject(proxy, "SyncedSettings"), ISyncedSettings {
  private var _values: Map<String, QVariant_> = emptyMap()
  private val live_values = BehaviorSubject.createDefault(Unit)
  private val changes = PublishSubject.create<Pair<String, QVariant_?>>()

  override fun toVariantMap(): QVariantMap = mapOf(
    "Values" to QVariant.of(initValues(), QtType.QVariantMap)
  )

  override fun fromVariantMap(properties: QVariantMap) {
    initSetValues(properties["Values"].valueOr(::emptyMap))
  }

  override fun initValues(): QVariantMap = _values

  override fun initSetValues(values: QVariantMap) {
    _values = values
    live_values.onNext(Unit)
  }

  override fun setValue(key: String?, value: QVariantList) {
    if (key == null) return
    val v = value.firstOrNull()
    _values = if (v == null) _values - key else _values + (key to v)
    live_values.onNext(Unit)
    changes.onNext(key to v)
    super.setValue(key, value)
  }

  fun value(key: String): QVariant_? = _values[key]
  fun keys(): Set<String> = _values.keys
  fun liveValues(): Observable<Map<String, QVariant_>> = live_values.map { _values }
  /** Each change from the core: key and new value (null = removed) */
  fun liveChanges(): Observable<Pair<String, QVariant_?>> = changes

  /** Asks the core to set (null: remove) a value */
  fun requestSet(key: String, value: QVariant_?) =
    requestSetValue(key, if (value == null) emptyList() else listOf(value))

  companion object {
    fun monitorKey(networkId: NetworkId) = "Monitor/${networkId.id}"
  }
}
