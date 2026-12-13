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
import java.nio.ByteBuffer

/** quassel-qt6: log exports built by the core, downloaded in chunks */
@SyncedObject(name = "LogExportManager")
interface ILogExportManager : ISyncableObject {
  fun initExports(): QVariantList
  fun initSetExports(exports: QVariantList)

  @SyncedCall(target = ProtocolSide.CLIENT)
  fun setExports(exports: QVariantList) {
    sync(target = ProtocolSide.CLIENT, "setExports", qVariant(exports, QtType.QVariantList))
  }

  @SyncedCall(target = ProtocolSide.CORE)
  fun requestStartExport(params: QVariantMap) {
    sync(target = ProtocolSide.CORE, "requestStartExport", qVariant(params, QtType.QVariantMap))
  }

  @SyncedCall(target = ProtocolSide.CORE)
  fun requestCancelExport(id: String?) {
    sync(target = ProtocolSide.CORE, "requestCancelExport", qVariant(id, QtType.QString))
  }

  @SyncedCall(target = ProtocolSide.CORE)
  fun requestDeleteExport(id: String?) {
    sync(target = ProtocolSide.CORE, "requestDeleteExport", qVariant(id, QtType.QString))
  }

  @SyncedCall(target = ProtocolSide.CORE)
  fun requestChunk(id: String?, index: Int) {
    sync(
      target = ProtocolSide.CORE,
      "requestChunk",
      qVariant(id, QtType.QString),
      qVariant(index, QtType.Int),
    )
  }

  @SyncedCall(target = ProtocolSide.CLIENT)
  fun receiveChunk(id: String?, index: Int, data: ByteBuffer?) {
    sync(
      target = ProtocolSide.CLIENT,
      "receiveChunk",
      qVariant(id, QtType.QString),
      qVariant(index, QtType.Int),
      qVariant(data, QtType.QByteArray),
    )
  }

  @SyncedCall(target = ProtocolSide.CLIENT)
  override fun update(properties: QVariantMap) = super.update(properties)

  @SyncedCall(target = ProtocolSide.CORE)
  override fun requestUpdate(properties: QVariantMap) = super.requestUpdate(properties)
}
