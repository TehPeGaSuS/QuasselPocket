/*
 * Quasseldroid - Quassel client for Android
 *
 * Copyright (c) 2020 Janne Mareike Koschinski
 * Copyright (c) 2020 The Quassel Project
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program. If not, see <http://www.gnu.org/licenses/>.
 */

package de.kuschku.quasseldroid.ui.chat.buffers

import de.kuschku.libquassel.protocol.Buffer_Type
import de.kuschku.libquassel.util.helper.safeSwitchMap
import de.kuschku.libquassel.util.flag.hasFlag
import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.widget.AdapterView
import android.widget.EditText
import androidx.annotation.ColorInt
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatSpinner
import androidx.appcompat.widget.Toolbar
import androidx.core.view.*
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.leinardi.android.speeddial.SpeedDialActionItem
import com.leinardi.android.speeddial.SpeedDialView
import de.kuschku.libquassel.protocol.BufferId
import de.kuschku.libquassel.protocol.NetworkId
import de.kuschku.libquassel.quassel.ExtendedFeature
import de.kuschku.libquassel.quassel.syncables.BufferViewConfig
import de.kuschku.libquassel.util.helper.*
import de.kuschku.quasseldroid.BuildConfig
import de.kuschku.quasseldroid.R
import de.kuschku.quasseldroid.persistence.dao.listenDefaultFiltered
import de.kuschku.quasseldroid.persistence.dao.listenRx
import de.kuschku.quasseldroid.persistence.db.AccountDatabase
import de.kuschku.quasseldroid.persistence.db.QuasselDatabase
import de.kuschku.quasseldroid.persistence.models.Filtered
import de.kuschku.quasseldroid.settings.AppearanceSettings
import de.kuschku.quasseldroid.settings.MessageSettings
import de.kuschku.quasseldroid.ui.chat.ChatActivity
import de.kuschku.quasseldroid.ui.chat.add.create.ChannelCreateActivity
import de.kuschku.quasseldroid.ui.chat.add.join.ChannelJoinActivity
import de.kuschku.quasseldroid.ui.chat.add.query.QueryCreateActivity
import de.kuschku.quasseldroid.ui.chat.archive.ArchiveActivity
import de.kuschku.quasseldroid.util.ColorContext
import de.kuschku.quasseldroid.util.helper.setTooltip
import de.kuschku.quasseldroid.util.helper.styledAttributes
import de.kuschku.quasseldroid.util.helper.toLiveData
import de.kuschku.quasseldroid.util.helper.visibleIf
import de.kuschku.quasseldroid.util.irc.format.IrcFormatDeserializer
import de.kuschku.quasseldroid.util.listener.LinkClickListener
import de.kuschku.quasseldroid.util.listener.QuasselLinkClickListener
import de.kuschku.quasseldroid.util.service.ServiceBoundFragment
import de.kuschku.quasseldroid.util.ui.presenter.BufferContextPresenter
import de.kuschku.quasseldroid.util.ui.presenter.BufferPresenter
import de.kuschku.quasseldroid.util.ui.view.WarningBarView
import de.kuschku.quasseldroid.viewmodel.helper.ChatViewModelHelper
import javax.inject.Inject

class BufferViewConfigFragment : ServiceBoundFragment() {
  lateinit var chatListToolbar: Toolbar
  lateinit var chatListSpinner: AppCompatSpinner
  lateinit var chatList: RecyclerView
  lateinit var featureContextBufferActivitySync: WarningBarView
  lateinit var bufferSearch: EditText
  lateinit var bufferSearchClear: AppCompatImageButton
  lateinit var bufferSearchContainer: ViewGroup
  lateinit var fab: SpeedDialView

  @Inject
  lateinit var appearanceSettings: AppearanceSettings

  @Inject
  lateinit var messageSettings: MessageSettings

  @Inject
  lateinit var database: QuasselDatabase

  @Inject
  lateinit var accountDatabase: AccountDatabase

  @Inject
  lateinit var ircFormatDeserializer: IrcFormatDeserializer

  @Inject
  lateinit var modelHelper: ChatViewModelHelper

  @Inject
  lateinit var colorContext: ColorContext

  @Inject
  lateinit var bufferPresenter: BufferPresenter

  @Inject
  lateinit var internalLinkClickListener: LinkClickListener
  lateinit var linkClickListener: LinkClickListener

  private var actionMode: ActionMode? = null

  private val actionModeCallback = object : ActionMode.Callback {
    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
      val selected = modelHelper.chat.selectedBufferId.safeValue ?: BufferId(-1)
      val session = modelHelper.connectedSession.value?.orNull()
      val bufferSyncer = session?.bufferSyncer
      val info = bufferSyncer?.bufferInfo(selected)
      val networkId =
        if (!selected.isValidId()) NetworkId(-selected.id)
        else info?.networkId
      val network = session?.networks?.get(networkId)
      val bufferViewConfig = modelHelper.bufferViewConfig.value?.orNull()

      return BufferContextPresenter.handleAction(
        requireContext(),
        mode,
        item,
        info,
        session,
        bufferSyncer,
        bufferViewConfig,
        network
      )
    }

    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
      actionMode = mode
      mode?.menuInflater?.inflate(R.menu.context_buffer, menu)
      return true
    }

    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
      mode?.tag = "BUFFERS"
      return true
    }

    override fun onDestroyActionMode(mode: ActionMode?) {
      actionMode = null
      listAdapter.unselectAll()
    }
  }

  private lateinit var listAdapter: BufferListAdapter

  override fun onAttach(context: Context) {
    super.onAttach(context)
    linkClickListener = QuasselLinkClickListener(internalLinkClickListener) {
      activity?.let {
        if (it !is ChatActivity) {
          it.finish()
        }
      }
    }
  }

  override fun onCreateView(
    inflater: LayoutInflater, container: ViewGroup?,
    savedInstanceState: Bundle?
  ): View? {
    val view = inflater.inflate(R.layout.chat_chatlist, container, false)
    val chatListAppbar: ViewGroup = view.findViewById(R.id.chatListAppbar)

    this.chatListToolbar = view.findViewById(R.id.chatListToolbar)
    this.chatListSpinner = view.findViewById(R.id.chatListSpinner)
    this.chatList = view.findViewById(R.id.chatList)
    this.featureContextBufferActivitySync = view.findViewById(R.id.feature_context_bufferactivitysync)
    val connectionStatus = view.findViewById<de.kuschku.quasseldroid.util.ui.view.WarningBarView>(R.id.chatlist_connection_status)
    modelHelper.connectionProgress.toLiveData().observe(viewLifecycleOwner) {
      when (it?.first ?: de.kuschku.libquassel.connection.ConnectionState.DISCONNECTED) {
        de.kuschku.libquassel.connection.ConnectionState.CONNECTED ->
          connectionStatus.setMode(de.kuschku.quasseldroid.util.ui.view.WarningBarView.MODE_NONE)
        de.kuschku.libquassel.connection.ConnectionState.DISCONNECTED,
        de.kuschku.libquassel.connection.ConnectionState.CLOSED -> {
          connectionStatus.setMode(de.kuschku.quasseldroid.util.ui.view.WarningBarView.MODE_ICON)
          connectionStatus.setText(getString(R.string.label_status_disconnected))
        }
        else -> {
          connectionStatus.setMode(de.kuschku.quasseldroid.util.ui.view.WarningBarView.MODE_PROGRESS)
          connectionStatus.setText(getString(R.string.label_status_connecting))
        }
      }
    }
    this.bufferSearch = view.findViewById(R.id.buffer_search)
    this.bufferSearchClear = view.findViewById(R.id.buffer_search_clear)
    this.bufferSearchContainer = view.findViewById(R.id.buffer_search_container)
    this.fab = view.findViewById(R.id.fab_chatlist)

    val initialToolbarPaddingTop = chatListAppbar.paddingTop
    val initialListPaddingBottom = chatList.paddingBottom
    val initialFabMarginBottom = fab.marginBottom

    ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
      val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.updatePadding(
        left = insets.left,
      )
      chatListAppbar.updatePadding(
        top = initialToolbarPaddingTop + insets.top,
      )
      chatList.updatePadding(
        bottom = initialListPaddingBottom + insets.bottom
      )
      fab.updateLayoutParams<ViewGroup.MarginLayoutParams> {
        bottomMargin = initialFabMarginBottom + insets.bottom
      }
      windowInsets
    }

    val adapter = BufferViewConfigAdapter()
    modelHelper.bufferViewConfigs.safeSwitchMap {
      combineLatest(it.map(BufferViewConfig::liveUpdates))
    }.toLiveData().observe(viewLifecycleOwner) {
      if (it != null) {
        adapter.submitList(it)
      }
    }

    var hasSetBufferViewConfigId = false
    adapter.setOnUpdateFinishedListener {
      if (!hasSetBufferViewConfigId) {
        chatListSpinner.setSelection(adapter.indexOf(modelHelper.chat.bufferViewConfigId.or(-1)).nullIf { it == -1 }
          ?: 0)
        modelHelper.chat.bufferViewConfigId.onNext(chatListSpinner.selectedItemId.toInt())
        hasSetBufferViewConfigId = true
      }
    }
    chatListSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
      override fun onNothingSelected(adapter: AdapterView<*>?) {
        if (hasSetBufferViewConfigId)
          modelHelper.chat.bufferViewConfigId.onNext(-1)
      }

      override fun onItemSelected(adapter: AdapterView<*>?, element: View?, position: Int,
                                  id: Long) {
        if (hasSetBufferViewConfigId)
          modelHelper.chat.bufferViewConfigId.onNext(id.toInt())
      }
    }
    chatListSpinner.adapter = adapter

    listAdapter = BufferListAdapter(
      messageSettings,
      modelHelper.chat.selectedBufferId,
      modelHelper.chat.expandedNetworks
    )

    var chatListState: Parcelable? = savedInstanceState?.getParcelable(KEY_STATE_LIST)
    var hasRestoredChatListState = false
    listAdapter.setOnUpdateFinishedListener {
      if (it.isNotEmpty()) {
        chatList.layoutManager?.let {
          if (chatListState != null) {
            it.onRestoreInstanceState(chatListState)
            hasRestoredChatListState = true
          }
        }
      }
    }

    modelHelper.negotiatedFeatures.toLiveData().observe(viewLifecycleOwner) { (connected, features) ->
      featureContextBufferActivitySync.setMode(
        if (!connected || features.hasFeature(
            ExtendedFeature.BufferActivitySync
          )
        ) WarningBarView.MODE_NONE
        else WarningBarView.MODE_ICON
      )
    }

    val filtered = combineLatest(
      database.filtered().listenRx(accountId).toObservable().map {
        it.associateBy(Filtered::bufferId, Filtered::filtered)
      },
      accountDatabase.accounts().listenDefaultFiltered(accountId, 0).toObservable()
    )

    // Optional: the newest message instead of the topic/real name as the second line (#124)
    val lastMessages: io.reactivex.Observable<Map<BufferId, CharSequence>> =
      if (!messageSettings.lastMessageInList) io.reactivex.Observable.just(emptyMap())
      else database.message().listenLastMessages().toObservable().map { list ->
        list.associate { msg ->
          val text = msg.content.replace(IRC_FORMAT, "")
          msg.bufferId to (if (msg.sender.isEmpty()) text
                           else "${de.kuschku.libquassel.util.irc.HostmaskHelper.nick(msg.sender)}: $text")
        }
      }

    // Pinned chats first within their network, right after the network's own entry
    val pinnedChats = modelHelper.connectedSession.safeSwitchMap { session ->
      de.kuschku.quasseldroid.util.PinnedChats.live(requireContext().applicationContext, session.orNull())
    }

    combineLatest(modelHelper.processChatBufferList(filtered), lastMessages, pinnedChats).map { (buffers, last, pinned) ->
      val items = bufferPresenter.render(buffers).map { item ->
        val preview = last[item.props.info.bufferId]
        if (preview == null) item
        else item.copy(props = item.props.copy(description = preview))
      }
      if (pinned.isEmpty()) items
      else {
        val out = ArrayList<de.kuschku.quasseldroid.viewmodel.data.BufferListItem>(items.size)
        var i = 0
        while (i < items.size) {
          val net = items[i].props.info.networkId
          var j = i
          while (j < items.size && items[j].props.info.networkId == net) j++
          val group = items.subList(i, j)
          val (status, rest) = group.partition { it.props.info.type.hasFlag(Buffer_Type.StatusBuffer) }
          val (top, others) = rest.partition { it.props.info.bufferId in pinned }
          out += status; out += top; out += others
          i = j
        }
        out
      }
    }.toLiveData().observe(viewLifecycleOwner) { processedList ->
      if (hasRestoredChatListState) {
        chatListState = chatList.layoutManager?.onSaveInstanceState()
        hasRestoredChatListState = false
      }
      listAdapter.submitList(processedList)
    }

    listAdapter.setOnClickListener(this@BufferViewConfigFragment::clickListener)
    listAdapter.setOnLongClickListener(this@BufferViewConfigFragment::longClickListener)
    chatList.adapter = listAdapter

    modelHelper.selectedBuffer.toLiveData().observe(viewLifecycleOwner) { buffer ->
      actionMode?.let {
        val session = modelHelper.connectedSession.value?.orNull()
        val pinned = buffer?.info?.bufferId?.let { id ->
          de.kuschku.quasseldroid.util.PinnedChats.isPinned(requireContext(), session, id)
        }
        BufferContextPresenter.present(it, buffer, pinned)
      }
    }

    chatListToolbar.inflateMenu(R.menu.context_bufferlist)
    chatListToolbar.menu.findItem(R.id.action_search).isChecked = modelHelper.chat.bufferSearchTemporarilyVisible.or(
      false)
    chatListToolbar.setOnMenuItemClickListener { item ->
      when (item.itemId) {
        R.id.action_highlights -> {
          context?.let {
            de.kuschku.quasseldroid.ui.info.historysearch.HistorySearchActivity.launchHighlights(it)
          }
          true
        }
        R.id.action_archived_chats -> {
          context?.let {
            modelHelper.chat.bufferViewConfigId.safeValue?.let { chatlistId ->
              ArchiveActivity.launch(
                it,
                chatlistId = chatlistId
              )
            }
          }
          true
        }
        R.id.action_mark_all_read  -> {
          val bufferSyncer = modelHelper.connectedSession.value?.orNull()?.bufferSyncer
          val config = modelHelper.bufferViewConfig.value?.orNull()
          if (bufferSyncer != null && config != null) {
            for (buffer in config.buffers()) {
              bufferSyncer.requestMarkBufferAsRead(buffer)
            }
          }
          true
        }
        R.id.action_delete_inactive -> {
          deleteInactiveChats()
          true
        }
        R.id.action_search         -> {
          item.isChecked = !item.isChecked
          modelHelper.chat.bufferSearchTemporarilyVisible.onNext(item.isChecked)
          true
        }
        else                       -> false
      }
    }
    chatList.layoutManager = LinearLayoutManager(context)
    chatList.itemAnimator = DefaultItemAnimator()
    chatList.setItemViewCacheSize(10)

    modelHelper.chat.stateReset.toLiveData().observe(viewLifecycleOwner) {
      listAdapter.submitList(emptyList())
      hasSetBufferViewConfigId = false
    }

    val bufferSearchPermanentlyVisible = modelHelper.bufferViewConfig
      .mapMap(BufferViewConfig::showSearch)
      .mapOrElse(false)

    combineLatest(modelHelper.chat.bufferSearchTemporarilyVisible.distinctUntilChanged(),
      bufferSearchPermanentlyVisible)
      .toLiveData().observe(viewLifecycleOwner) { (temporarily, permanently) ->
        val visible = temporarily || permanently

        val menuItem = chatListToolbar.menu.findItem(R.id.action_search)
        menuItem.isVisible = !permanently
        if (permanently) menuItem.isChecked = false
        else menuItem.isChecked = temporarily

        bufferSearchContainer.visibleIf(visible)
        if (!visible) bufferSearch.setText("")
      }

    bufferSearch.addTextChangedListener(object : TextWatcher {
      override fun afterTextChanged(s: Editable) {
        modelHelper.chat.bufferSearch.onNext(s.toString())
      }

      override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

      override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
    })

    bufferSearchClear.setTooltip()

    bufferSearchClear.setOnClickListener {
      bufferSearch.setText("")
    }

    @ColorInt var colorLabel = 0
    @ColorInt var colorLabelBackground = 0

    @ColorInt var fabBackground0 = 0
    @ColorInt var fabBackground1 = 0
    @ColorInt var fabBackground2 = 0
    view.context.theme.styledAttributes(
      R.attr.colorTextPrimary, R.attr.colorBackgroundCard,
      R.attr.senderColorE, R.attr.senderColorD, R.attr.senderColorC
    ) {
      colorLabel = getColor(0, 0)
      colorLabelBackground = getColor(1, 0)

      fabBackground0 = getColor(2, 0)
      fabBackground1 = getColor(3, 0)
      fabBackground2 = getColor(4, 0)
    }

    fab.addActionItem(
      SpeedDialActionItem.Builder(R.id.fab_create, R.drawable.ic_add)
        .setFabBackgroundColor(fabBackground0)
        .setFabImageTintColor(0xffffffffu.toInt())
        .setLabel(R.string.label_create_channel)
        .setLabelBackgroundColor(colorLabelBackground)
        .setLabelColor(colorLabel)
        .create()
    )

    fab.addActionItem(
      SpeedDialActionItem.Builder(R.id.fab_join, R.drawable.ic_channel)
        .setFabBackgroundColor(fabBackground1)
        .setFabImageTintColor(0xffffffffu.toInt())
        .setLabel(R.string.label_join_long)
        .setLabelBackgroundColor(colorLabelBackground)
        .setLabelColor(colorLabel)
        .create()
    )

    fab.addActionItem(
      SpeedDialActionItem.Builder(R.id.fab_query, R.drawable.ic_account)
        .setFabBackgroundColor(fabBackground2)
        .setFabImageTintColor(0xffffffffu.toInt())
        .setLabel(R.string.label_query_medium)
        .setLabelBackgroundColor(colorLabelBackground)
        .setLabelColor(colorLabel)
        .create()
    )

    fab.setOnActionSelectedListener {
      val networkId = modelHelper.bufferData.value?.network?.networkId()
      when (it.id) {
        R.id.fab_query  -> {
          context?.let {
            QueryCreateActivity.launch(it, networkId = networkId)
          }
          fab.close(false)
          true
        }
        R.id.fab_join   -> {
          context?.let {
            ChannelJoinActivity.launch(it, networkId = networkId)
          }
          fab.close(false)
          true
        }
        R.id.fab_create -> {
          context?.let {
            ChannelCreateActivity.launch(it, networkId = networkId)
          }
          fab.close(false)
          true
        }
        else            -> false
      }
    }

    fab.visibleIf(BuildConfig.DEBUG)

    return view
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putParcelable(KEY_STATE_LIST, chatList.layoutManager?.onSaveInstanceState())
  }

  private fun toggleSelection(buffer: BufferId): Boolean {
    val next = if (modelHelper.chat.selectedBufferId.safeValue == buffer) BufferId.MAX_VALUE else buffer
    modelHelper.chat.selectedBufferId.onNext(next)
    return next != BufferId.MAX_VALUE
  }

  private fun clickListener(bufferId: BufferId) {
    if (actionMode != null) {
      longClickListener(bufferId)
    } else {
      modelHelper.chat.bufferSearchTemporarilyVisible.onNext(false)
      linkClickListener.openBuffer(bufferId = bufferId)
    }
  }

  private fun longClickListener(it: BufferId) {
    if (actionMode == null) {
      chatListToolbar.startActionMode(actionModeCallback)
    }
    if (!toggleSelection(it)) {
      actionMode?.finish()
    }
  }

  companion object {
    /** mIRC bold/colour/reset/italic/strike/mono/underline/reverse codes, colour numbers included */
    private val IRC_FORMAT = Regex("\\u0003(\\d{1,2}(,\\d{1,2})?)?|\\u0004([0-9a-fA-F]{6}(,[0-9a-fA-F]{6})?)?|[\\u0002\\u000f\\u001d\\u001e\\u0011\\u001f\\u0016]")
    private const val KEY_STATE_LIST = "STATE_LIST"
  }

  /** Private chats with people who are gone and channels we've left, chosen in one go */
  private fun deleteInactiveChats() {
    val session = modelHelper.connectedSession.value?.orNull() ?: return
    val bufferSyncer = session.bufferSyncer
    val inactive = bufferSyncer.bufferInfos().filter { info ->
      val network = session.network(info.networkId) ?: return@filter false
      when {
        info.type.hasFlag(de.kuschku.libquassel.protocol.Buffer_Type.QueryBuffer) ->
          network.ircUser(info.bufferName) == null
        info.type.hasFlag(de.kuschku.libquassel.protocol.Buffer_Type.ChannelBuffer) ->
          network.ircChannel(info.bufferName) == null
        else -> false
      }
    }.sortedWith(compareBy({ it.networkId.id }, { it.bufferName?.lowercase() }))
    val context = context ?: return
    if (inactive.isEmpty()) {
      android.widget.Toast.makeText(context, R.string.label_delete_inactive_none,
                                    android.widget.Toast.LENGTH_SHORT).show()
      return
    }
    val names = inactive.map { info ->
      val net = session.network(info.networkId)?.networkName()
      if (net.isNullOrEmpty()) info.bufferName ?: "" else "${info.bufferName} ($net)"
    }
    com.afollestad.materialdialogs.MaterialDialog.Builder(context)
      .title(R.string.label_delete_inactive)
      .items(names)
      .itemsCallbackMultiChoice(names.indices.toList().toTypedArray()) { _, which, _ ->
        for (i in which) bufferSyncer.requestRemoveBuffer(inactive[i].bufferId)
        true
      }
      .positiveText(R.string.label_delete)
      .negativeText(R.string.label_cancel)
      .negativeColorAttr(R.attr.colorTextPrimary)
      .backgroundColorAttr(R.attr.colorBackgroundCard)
      .contentColorAttr(R.attr.colorTextPrimary)
      .titleColorAttr(R.attr.colorTextPrimary)
      .build()
      .show()
  }


}
