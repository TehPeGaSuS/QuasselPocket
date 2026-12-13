/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.libquassel.quassel.syncables

import de.kuschku.libquassel.protocol.*
import de.kuschku.libquassel.quassel.syncables.interfaces.ILogExportManager
import de.kuschku.libquassel.session.SignalProxy
import io.reactivex.Observable
import io.reactivex.subjects.BehaviorSubject
import io.reactivex.subjects.PublishSubject
import java.nio.ByteBuffer
import org.threeten.bp.Instant

/** quassel-qt6 log exports (feature "LogExport") */
class LogExportManager(proxy: SignalProxy) : SyncableObject(proxy, "LogExportManager"), ILogExportManager {
  data class Export(
    val id: String,
    val title: String,
    val created: Instant?,
    val size: Long,
    val state: String,
    val progress: Int,
    val error: String
  )

  data class Chunk(val id: String, val index: Int, val data: ByteArray)

  private var _exports: QVariantList = emptyList()
  private val live_exports = BehaviorSubject.createDefault(Unit)
  private val chunks = PublishSubject.create<Chunk>()

  override fun toVariantMap(): QVariantMap = mapOf(
    "Exports" to QVariant.of(initExports(), QtType.QVariantList)
  )

  override fun fromVariantMap(properties: QVariantMap) {
    initSetExports(properties["Exports"].valueOr(::emptyList))
  }

  override fun initExports(): QVariantList = _exports
  override fun initSetExports(exports: QVariantList) = setExports(exports)

  override fun setExports(exports: QVariantList) {
    _exports = exports
    live_exports.onNext(Unit)
    super.setExports(exports)
  }

  fun exports(): List<Export> = _exports.mapNotNull { v ->
    val m = v.value<QVariantMap?>(null) ?: return@mapNotNull null
    Export(
      id = m["id"].value(""),
      title = m["title"].value(""),
      created = m["created"]?.value<Instant?>(null),
      size = m["size"].value("").toLongOrNull() ?: 0L,
      state = m["state"].value(""),
      progress = m["progress"].value(0),
      error = m["error"].value("")
    )
  }

  fun liveExports(): Observable<List<Export>> = live_exports.map { exports() }
  fun liveChunks(): Observable<Chunk> = chunks

  override fun receiveChunk(id: String?, index: Int, data: ByteBuffer?) {
    if (id == null) return
    val bytes = data?.let { buffer ->
      val copy = buffer.duplicate()
      copy.rewind()
      ByteArray(copy.remaining()).also { copy.get(it) }
    } ?: ByteArray(0)
    chunks.onNext(Chunk(id, index, bytes))
  }

  companion object {
    const val CHUNK_SIZE = 256 * 1024
  }
}
