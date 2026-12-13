/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.ui.info.historysearch

import android.os.Bundle
import android.text.format.DateUtils
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import de.kuschku.libquassel.protocol.BufferId
import de.kuschku.libquassel.protocol.Message
import de.kuschku.libquassel.protocol.MsgId
import de.kuschku.libquassel.protocol.NetworkId
import de.kuschku.libquassel.quassel.ExtendedFeature
import de.kuschku.libquassel.quassel.syncables.BacklogManager
import de.kuschku.libquassel.util.helper.value
import de.kuschku.quasseldroid.R
import de.kuschku.quasseldroid.ui.chat.ChatActivity
import de.kuschku.quasseldroid.util.helper.toLiveData
import de.kuschku.quasseldroid.util.irc.format.IrcFormatDeserializer
import de.kuschku.quasseldroid.util.ui.settings.fragment.ServiceBoundSettingsFragment
import de.kuschku.quasseldroid.util.ui.view.MaterialContentLoadingProgressBar
import de.kuschku.quasseldroid.util.ui.view.WarningBarView
import de.kuschku.quasseldroid.viewmodel.helper.EditorViewModelHelper
import io.reactivex.BackpressureStrategy
import javax.inject.Inject

class HistorySearchFragment : ServiceBoundSettingsFragment() {
  @Inject
  lateinit var modelHelper: EditorViewModelHelper

  @Inject
  lateinit var ircFormatDeserializer: IrcFormatDeserializer

  @Inject
  lateinit var linkClickListener: de.kuschku.quasseldroid.util.listener.LinkClickListener

  private lateinit var searchInput: EditText
  private lateinit var progress: MaterialContentLoadingProgressBar
  private lateinit var errorDisplay: WarningBarView

  private var bufferId = BufferId(-1)
  private var networkId = NetworkId(-1)
  private var allChats = false
  private var text = ""
  private val results = mutableListOf<Message>()
  private var waitingFor: MsgId? = null
  private var hasMore = false
  private val adapter = Adapter()

  override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,
                            savedInstanceState: Bundle?): View? {
    val view = inflater.inflate(R.layout.info_channellist, container, false)
    searchInput = view.findViewById(R.id.search_input)
    val searchButton: AppCompatImageButton = view.findViewById(R.id.search_button)
    progress = view.findViewById(R.id.progress)
    errorDisplay = view.findViewById(R.id.error)
    val list: RecyclerView = view.findViewById(R.id.search_results)

    bufferId = BufferId(arguments?.getInt("buffer_id", -1) ?: -1)
    networkId = NetworkId(arguments?.getInt("network_id", -1) ?: -1)
    searchInput.setHint(R.string.label_search_history_hint)

    list.layoutManager = LinearLayoutManager(view.context)
    list.adapter = adapter

    searchButton.setOnClickListener { startSearch() }
    searchInput.setOnEditorActionListener { _, actionId, event ->
      if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
        event?.keyCode == KeyEvent.KEYCODE_ENTER) {
        startSearch(); true
      } else false
    }

    modelHelper.connectedSession.switchMap {
      it.orNull()?.backlogManager?.liveSearchResults()
        ?: io.reactivex.Observable.never<BacklogManager.SearchResult>()
    }.toLiveData(BackpressureStrategy.BUFFER).observe(viewLifecycleOwner) { onResults(it) }

    // The session arrives once the service is bound, so check whenever it changes
    modelHelper.connectedSession.toLiveData().observe(viewLifecycleOwner) {
      val supported = it?.orNull()?.features?.negotiated?.hasFeature(ExtendedFeature.HistorySearch) == true
      if (supported) {
        if (results.isNotEmpty() || text.isEmpty()) errorDisplay.setMode(WarningBarView.MODE_NONE)
      } else {
        errorDisplay.setText(getString(R.string.label_search_history_unsupported))
        errorDisplay.setMode(WarningBarView.MODE_ICON)
      }
    }
    return view
  }

  private fun startSearch() {
    text = searchInput.text.toString().trim()
    results.clear()
    adapter.notifyDataSetChanged()
    if (text.length < 2) return
    request(MsgId(-1))
  }

  private fun request(before: MsgId) {
    val session = modelHelper.connectedSession.value?.orNull() ?: return
    if (!session.features.negotiated.hasFeature(ExtendedFeature.HistorySearch)) return
    waitingFor = before
    progress.show()
    session.backlogManager.requestSearch(
      text,
      if (allChats) BufferId(-1) else bufferId,
      if (allChats) NetworkId(-1) else networkId,
      before,
      PAGE
    )
  }

  private fun onResults(result: BacklogManager.SearchResult) {
    if (result.text != text || result.before != waitingFor) return
    waitingFor = null
    progress.hide()
    results.addAll(result.messages)
    hasMore = result.messages.size >= PAGE
    adapter.notifyDataSetChanged()
    if (results.isEmpty()) {
      errorDisplay.setText(getString(R.string.label_search_history_none))
      errorDisplay.setMode(WarningBarView.MODE_ICON)
    } else {
      errorDisplay.setMode(WarningBarView.MODE_NONE)
    }
  }

  private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount() = results.size + if (results.isNotEmpty()) 2 else 1

    override fun getItemViewType(position: Int) = when {
      position == 0 -> 0                       // scope switch
      position == results.size + 1 -> 2        // load older
      else -> 1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
      val inflater = LayoutInflater.from(parent.context)
      val view = when (viewType) {
        0 -> inflater.inflate(android.R.layout.simple_list_item_multiple_choice, parent, false)
        2 -> inflater.inflate(android.R.layout.simple_list_item_1, parent, false)
        else -> inflater.inflate(android.R.layout.simple_list_item_2, parent, false)
      }
      return object : RecyclerView.ViewHolder(view) {}
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
      val view = holder.itemView
      when (getItemViewType(position)) {
        0 -> {
          val check = view as android.widget.CheckedTextView
          check.setText(R.string.label_search_history_all_chats)
          check.isChecked = allChats
          view.setOnClickListener {
            allChats = !allChats
            check.isChecked = allChats
            if (text.length >= 2) startSearch()
          }
        }
        2 -> {
          val line = view.findViewById<TextView>(android.R.id.text1)
          line.setText(if (hasMore) R.string.label_search_history_older else R.string.label_search_history_end)
          view.isEnabled = hasMore
          view.setOnClickListener {
            if (hasMore && waitingFor == null) results.lastOrNull()?.let { request(it.messageId) }
          }
        }
        else -> {
          val msg = results[position - 1]
          val nick = msg.sender.substringBefore('!')
          val chat = msg.bufferInfo.bufferName.orEmpty()
          val time = DateUtils.formatDateTime(
            view.context, msg.time.toEpochMilli(),
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
          )
          view.findViewById<TextView>(android.R.id.text1).text =
            ircFormatDeserializer.formatString(msg.content, true, linkClickListener)
          view.findViewById<TextView>(android.R.id.text2).text = "<$nick> $chat · $time"
          view.setOnClickListener {
            view.context.startActivity(ChatActivity.intent(view.context, bufferId = msg.bufferInfo.bufferId))
          }
        }
      }
    }
  }

  companion object {
    const val PAGE = 50
  }
}
