/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.ui.info.logexport

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatImageButton
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.afollestad.materialdialogs.MaterialDialog
import de.kuschku.libquassel.protocol.QVariant
import de.kuschku.libquassel.protocol.QtType
import de.kuschku.libquassel.quassel.ExtendedFeature
import de.kuschku.libquassel.quassel.syncables.LogExportManager
import de.kuschku.libquassel.util.helper.value
import de.kuschku.quasseldroid.R
import de.kuschku.quasseldroid.util.helper.toLiveData
import de.kuschku.quasseldroid.util.ui.settings.fragment.ServiceBoundSettingsFragment
import de.kuschku.quasseldroid.util.ui.view.MaterialContentLoadingProgressBar
import de.kuschku.quasseldroid.util.ui.view.WarningBarView
import de.kuschku.quasseldroid.viewmodel.helper.EditorViewModelHelper
import io.reactivex.BackpressureStrategy
import io.reactivex.Observable
import java.io.OutputStream
import javax.inject.Inject

class LogExportFragment : ServiceBoundSettingsFragment() {
  @Inject
  lateinit var modelHelper: EditorViewModelHelper

  private lateinit var progress: MaterialContentLoadingProgressBar
  private lateinit var errorDisplay: WarningBarView
  private var exports = emptyList<LogExportManager.Export>()
  private val adapter = Adapter()

  /** Running download: export id, output, next chunk, bytes written, total */
  private var download: Download? = null
  private var pendingSave: LogExportManager.Export? = null

  private class Download(val id: String, val out: OutputStream, var next: Int, var written: Long, val total: Long)

  private fun manager() = modelHelper.connectedSession.value?.orNull()?.let { session ->
    if (session.features.negotiated.hasFeature(ExtendedFeature.LogExport)) session.logExportManager else null
  }

  override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,
                            savedInstanceState: Bundle?): View? {
    // Same layout as the channel list: the input is the new export's title
    val view = inflater.inflate(R.layout.info_channellist, container, false)
    val titleInput: android.widget.EditText = view.findViewById(R.id.search_input)
    val startButton: AppCompatImageButton = view.findViewById(R.id.search_button)
    progress = view.findViewById(R.id.progress)
    errorDisplay = view.findViewById(R.id.error)
    val list: RecyclerView = view.findViewById(R.id.search_results)

    titleInput.setHint(R.string.label_log_export_title_hint)
    startButton.setImageResource(R.drawable.ic_add)
    startButton.contentDescription = getString(R.string.label_log_export_new)
    startButton.setOnClickListener {
      val manager = manager() ?: return@setOnClickListener
      val bufferId = arguments?.getInt("buffer_id", -1) ?: -1
      val networkId = arguments?.getInt("network_id", -1) ?: -1
      val session = modelHelper.connectedSession.value?.orNull()
      val bufferName = session?.bufferSyncer?.bufferInfo(de.kuschku.libquassel.protocol.BufferId(bufferId))?.bufferName
      val networkName = session?.network(de.kuschku.libquassel.protocol.NetworkId(networkId))?.networkName()
      // (label, scope, id, default title)
      val choices = listOfNotNull(
        Triple(getString(R.string.label_log_export_scope_all), "all", -1) to getString(R.string.label_log_export_default_title),
        networkName?.takeIf { networkId > 0 }?.let {
          Triple(getString(R.string.label_log_export_scope_network, it), "network", networkId) to it
        },
        bufferName?.takeIf { bufferId > 0 && it.isNotEmpty() }?.let {
          Triple(getString(R.string.label_log_export_scope_buffer, it), "buffer", bufferId) to it
        }
      )
      MaterialDialog.Builder(requireContext())
        .title(R.string.label_log_export_new)
        .items(choices.map { it.first.first })
        .itemsCallback { _, _, which, _ ->
          val (choice, defaultTitle) = choices[which]
          val title = titleInput.text.toString().trim().ifEmpty { defaultTitle }
          val params = mutableMapOf(
            "scope" to QVariant.of<Any>(choice.second, QtType.QString),
            "title" to QVariant.of<Any>(title, QtType.QString)
          )
          if (choice.third > 0)
            params["ids"] = QVariant.of<Any>(listOf(QVariant.of(choice.third, QtType.Int)), QtType.QVariantList)
          manager.requestStartExport(params)
          titleInput.setText("")
        }
        .negativeText(R.string.label_cancel)
        .build()
        .show()
    }

    list.layoutManager = LinearLayoutManager(view.context)
    list.adapter = adapter

    // The session arrives once the service is bound, so check whenever it changes
    modelHelper.connectedSession.toLiveData().observe(viewLifecycleOwner) {
      val supported = it?.orNull()?.features?.negotiated?.hasFeature(ExtendedFeature.LogExport) == true
      if (supported) {
        errorDisplay.setMode(WarningBarView.MODE_NONE)
      } else {
        errorDisplay.setText(getString(R.string.label_log_export_unsupported))
        errorDisplay.setMode(WarningBarView.MODE_ICON)
      }
    }

    modelHelper.connectedSession.switchMap {
      it.orNull()?.logExportManager?.liveExports() ?: Observable.just(emptyList())
    }.toLiveData().observe(viewLifecycleOwner) {
      exports = it.orEmpty().sortedByDescending { e -> e.created }
      adapter.notifyDataSetChanged()
    }

    modelHelper.connectedSession.switchMap {
      it.orNull()?.logExportManager?.liveChunks() ?: Observable.never()
    }.toLiveData(BackpressureStrategy.BUFFER).observe(viewLifecycleOwner) { onChunk(it) }

    return view
  }

  private fun save(export: LogExportManager.Export) {
    if (download != null) return
    pendingSave = export
    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "application/gzip"
      putExtra(Intent.EXTRA_TITLE, "${export.title.ifEmpty { "quassel-logs" }}.tar.gz")
    }
    startActivityForResult(intent, REQUEST_SAVE)
  }

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode != REQUEST_SAVE) return
    val export = pendingSave
    pendingSave = null
    val uri: Uri = data?.data ?: return
    if (resultCode != Activity.RESULT_OK || export == null) return
    val out = requireContext().contentResolver.openOutputStream(uri) ?: return
    download = Download(export.id, out, 0, 0, export.size)
    progress.show()
    manager()?.requestChunk(export.id, 0)
    adapter.notifyDataSetChanged()
  }

  private fun onChunk(chunk: LogExportManager.Chunk) {
    val d = download ?: return
    if (chunk.id != d.id || chunk.index != d.next) return
    try {
      if (chunk.data.isEmpty()) {
        d.out.close()
        download = null
        progress.hide()
        val ok = d.total <= 0 || d.written == d.total
        Toast.makeText(requireContext(),
          if (ok) R.string.label_log_export_saved else R.string.label_log_export_failed,
          Toast.LENGTH_LONG).show()
      } else {
        d.out.write(chunk.data)
        d.written += chunk.data.size
        d.next++
        manager()?.requestChunk(d.id, d.next)
      }
    } catch (e: Exception) {
      runCatching { d.out.close() }
      download = null
      progress.hide()
      Toast.makeText(requireContext(), R.string.label_log_export_failed, Toast.LENGTH_LONG).show()
    }
    adapter.notifyDataSetChanged()
  }

  private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount() = exports.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
      object : RecyclerView.ViewHolder(
        LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_2, parent, false)
      ) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
      val e = exports[position]
      val view = holder.itemView
      val ctx = view.context
      val created = e.created?.let {
        DateUtils.formatDateTime(ctx, it.toEpochMilli(),
          DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)
      }.orEmpty()
      val d = download
      val status = when {
        d != null && d.id == e.id ->
          getString(R.string.label_log_export_downloading, if (d.total > 0) (d.written * 100 / d.total).toInt() else 0)
        e.state == "running" -> getString(R.string.label_log_export_running, e.progress)
        e.state == "ready" -> getString(R.string.label_log_export_ready, Formatter.formatShortFileSize(ctx, e.size))
        e.state == "failed" -> getString(R.string.label_log_export_state_failed, e.error)
        else -> getString(R.string.label_log_export_cancelled)
      }
      view.findViewById<TextView>(android.R.id.text1).text = e.title
      view.findViewById<TextView>(android.R.id.text2).text = "$created · $status"
      view.setOnClickListener { if (e.state == "ready") save(e) }
      view.setOnLongClickListener {
        val running = e.state == "running"
        MaterialDialog.Builder(ctx)
          .content(if (running) R.string.label_log_export_cancel_confirm else R.string.label_log_export_delete_confirm)
          .positiveText(R.string.label_yes)
          .negativeText(R.string.label_no)
          .onPositive { _, _ ->
            if (running) manager()?.requestCancelExport(e.id) else manager()?.requestDeleteExport(e.id)
          }
          .build()
          .show()
        true
      }
    }
  }

  companion object {
    private const val REQUEST_SAVE = 4711
  }
}
