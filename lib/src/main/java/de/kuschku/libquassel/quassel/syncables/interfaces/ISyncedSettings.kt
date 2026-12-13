/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.libquassel.quassel.syncables.interfaces

import de.justjanne.libquassel.annotations.ProtocolSide
import de.justjanne.libquassel.annotations.SyncedCall
import de.justjanne.libquassel.annotations.SyncedObject
import de.kuschku.libquassel.protocol.QVariantList
import de.kuschku.libquassel.protocol.QVariantMap
import de.kuschku.libquassel.protocol.QtType
import de.kuschku.libquassel.protocol.qVariant

/** quassel-qt6: per-user settings stored in the core and synced to every client */
@SyncedObject(name = "SyncedSettings")
interface ISyncedSettings : ISyncableObject {
  fun initValues(): QVariantMap
  fun initSetValues(values: QVariantMap)

  /** [value] = set, [] = remove */
  @SyncedCall(target = ProtocolSide.CORE)
  fun requestSetValue(key: String?, value: QVariantList) {
    sync(
      target = ProtocolSide.CORE,
      "requestSetValue",
      qVariant(key, QtType.QString),
      qVariant(value, QtType.QVariantList),
    )
  }

  @SyncedCall(target = ProtocolSide.CLIENT)
  fun setValue(key: String?, value: QVariantList) {
    sync(
      target = ProtocolSide.CLIENT,
      "setValue",
      qVariant(key, QtType.QString),
      qVariant(value, QtType.QVariantList),
    )
  }

  @SyncedCall(target = ProtocolSide.CLIENT)
  override fun update(properties: QVariantMap) = super.update(properties)

  @SyncedCall(target = ProtocolSide.CORE)
  override fun requestUpdate(properties: QVariantMap) = super.requestUpdate(properties)
}
