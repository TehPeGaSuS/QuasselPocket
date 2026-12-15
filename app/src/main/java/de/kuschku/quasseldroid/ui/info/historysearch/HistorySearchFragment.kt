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
  /** Highlights mode: every message that highlighted you, all chats, no search text */
  private var highlights = false
  private var text = ""
  private val results = mutableListOf<Message>()
  private var waitingFor: MsgId? = null
  private var hasMore = false
  private val adapter = Adapter()
  private val senderColors: IntArray by lazy {
    requireContext().theme.obtainStyledAttributes(intArrayOf(
      R.attr.senderColor0, R.attr.senderColor1, R.attr.senderColor2, R.attr.senderColor3,
      R.attr.senderColor4, R.attr.senderColor5, R.attr.senderColor6, R.attr.senderColor7,
      R.attr.senderColor8, R.attr.senderColor9, R.attr.senderColorA, R.attr.senderColorB,
      R.attr.senderColorC, R.attr.senderColorD, R.attr.senderColorE, R.attr.senderColorF
    )).run { IntArray(16) { getColor(it, 0) }.also { recycle() } }
  }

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
    highlights = arguments?.getBoolean("highlights", false) ?: false
    if (highlights) {
      (searchInput.parent as? View)?.visibility = View.GONE
      searchButton.visibility = View.GONE
      activity?.setTitle(R.string.label_highlights)
    }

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
      if (highlights) {
        if (it?.orNull() != null && results.isEmpty() && waitingFor == null) requestHighlights(MsgId(-1))
        return@observe
      }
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

  /**
   * Highlights stay listed until cleared: "Clear all" stores the newest listed message id
   * (synced through a quassel-qt6 core, else on this device) and only newer ones are asked for.
   */
  private fun clearedUpTo(): Long {
    val session = modelHelper.connectedSession.value?.orNull()
    if (de.kuschku.quasseldroid.util.SyncedFilters.supported(session)) {
      val v = session!!.syncedSettings.value(CLEARED_KEY)?.data
      return (v as? String)?.toLongOrNull() ?: (v as? Number)?.toLong() ?: -1L
    }
    return requireContext().getSharedPreferences("highlights", android.content.Context.MODE_PRIVATE)
      .getLong(CLEARED_KEY, -1L)
  }

  private fun clearAll() {
    val newest = results.maxOfOrNull { it.messageId.id.toLong() } ?: return
    val session = modelHelper.connectedSession.value?.orNull()
    if (de.kuschku.quasseldroid.util.SyncedFilters.supported(session)) {
      session!!.syncedSettings.requestSet(
        CLEARED_KEY,
        de.kuschku.libquassel.protocol.QVariant.of(newest.toString(), de.kuschku.libquassel.protocol.QtType.QString)
      )
    }
    requireContext().getSharedPreferences("highlights", android.content.Context.MODE_PRIVATE)
      .edit().putLong(CLEARED_KEY, newest).apply()
    results.clear()
    hasMore = false
    adapter.notifyDataSetChanged()
    errorDisplay.setText(getString(R.string.label_highlights_none))
    errorDisplay.setMode(WarningBarView.MODE_ICON)
  }

  /** All chats' messages with the Highlight flag, older than [before]; works on any core with backlog filters */
  private fun requestHighlights(before: MsgId) {
    val session = modelHelper.connectedSession.value?.orNull() ?: return
    waitingFor = before
    progress.show()
    val cleared = clearedUpTo()
    session.backlogManager.requestBacklogAllFiltered(
      first = if (cleared >= 0) MsgId(cleared + 1) else MsgId(-1),
      last = before, limit = PAGE,
      flags = FLAG_HIGHLIGHT
    ) { messages ->
      view?.post {
        if (waitingFor != before) return@post
        waitingFor = null
        progress.hide()
        hasMore = messages.size >= PAGE
        // Ignored or own messages don't count as highlights (same rule as the core's counter)
        results.addAll(messages.filter { it.flag.toInt() and (FLAG_SELF or FLAG_IGNORED) == 0 })
        adapter.notifyDataSetChanged()
        if (results.isEmpty()) {
          errorDisplay.setText(getString(R.string.label_highlights_none))
          errorDisplay.setMode(WarningBarView.MODE_ICON)
        } else {
          errorDisplay.setMode(WarningBarView.MODE_NONE)
        }
      }
      false  // a list for this screen, not for the chats' local cache
    }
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
    // Row 0: scope switch (search) or "Clear all" (highlights, only when there are some)
    private val offset get() = if (!highlights || results.isNotEmpty()) 1 else 0

    override fun getItemCount() = results.size + offset + if (results.isNotEmpty()) 1 else 0

    override fun getItemViewType(position: Int) = when {
      highlights && offset == 1 && position == 0 -> 3    // clear all
      !highlights && position == 0 -> 0                  // scope switch
      position == results.size + offset -> 2             // load older
      else -> 1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
      val inflater = LayoutInflater.from(parent.context)
      val view = when (viewType) {
        0 -> inflater.inflate(android.R.layout.simple_list_item_multiple_choice, parent, false)
        2, 3 -> inflater.inflate(android.R.layout.simple_list_item_1, parent, false)
        else -> inflater.inflate(R.layout.widget_highlight_row, parent, false)
      }
      return object : RecyclerView.ViewHolder(view) {}
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
      val view = holder.itemView
      when (getItemViewType(position)) {
        3 -> {
          view.findViewById<TextView>(android.R.id.text1).setText(R.string.label_highlights_clear)
          view.isEnabled = true
          view.setOnClickListener { clearAll() }
        }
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
            if (hasMore && waitingFor == null) results.lastOrNull()?.let {
              if (highlights) requestHighlights(it.messageId) else request(it.messageId)
            }
          }
        }
        else -> {
          val index = position - offset
          val msg = results[index]
          val nick = msg.sender.substringBefore('!')
          val chat = msg.bufferInfo.bufferName.orEmpty()
          val network = modelHelper.connectedSession.value?.orNull()
            ?.network(msg.bufferInfo.networkId)?.networkName().orEmpty()
          val millis = msg.time.toEpochMilli()
          // Day header above the first highlight of each day (the list is newest first)
          val day = DateUtils.formatDateTime(view.context, millis,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_NUMERIC_DATE)
          val previousDay = results.getOrNull(index - 1)?.let {
            DateUtils.formatDateTime(view.context, it.time.toEpochMilli(),
              DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_NUMERIC_DATE)
          }
          view.findViewById<TextView>(R.id.day).apply {
            text = day
            visibility = if (day != previousDay) View.VISIBLE else View.GONE
          }
          view.findViewById<TextView>(R.id.chat).text =
            if (network.isNotEmpty()) "$chat · $network" else chat
          view.findViewById<TextView>(R.id.time).text =
            DateUtils.formatDateTime(view.context, millis, DateUtils.FORMAT_SHOW_TIME)
          val nickColor = senderColors[de.kuschku.libquassel.util.irc.SenderColorUtil.senderColor(nick)]
          view.findViewById<TextView>(R.id.message).text = android.text.SpannableStringBuilder("<")
            .append(nick, android.text.style.ForegroundColorSpan(nickColor),
              android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            .also { it.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 1, nick.length + 1,
              android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            .append("> ")
            .append(ircFormatDeserializer.formatString(msg.content, true, linkClickListener))
          view.setOnClickListener {
            view.context.startActivity(ChatActivity.intent(
              view.context, bufferId = msg.bufferInfo.bufferId, messageId = msg.messageId
            ))
          }
        }
      }
    }
  }

  companion object {
    const val PAGE = 50
    private const val CLEARED_KEY = "Highlights/ClearedUpTo"
    private const val FLAG_SELF = 0x01
    private const val FLAG_HIGHLIGHT = 0x02
    private const val FLAG_IGNORED = 0x20
  }
}
