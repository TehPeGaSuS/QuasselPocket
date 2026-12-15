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

package de.kuschku.quasseldroid.ui.chat.messages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.util.TypedValue
import android.view.ActionMode
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.paging.LivePagedListBuilder
import androidx.paging.PagedList
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.ListPreloader
import com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader
import com.bumptech.glide.util.FixedPreloadSizeProvider
import com.google.android.material.floatingactionbutton.FloatingActionButton
import de.kuschku.libquassel.connection.ConnectionState
import de.kuschku.libquassel.protocol.BufferId
import de.kuschku.libquassel.protocol.Buffer_Type
import de.kuschku.libquassel.protocol.Message_Type
import de.kuschku.libquassel.protocol.MsgId
import de.kuschku.libquassel.protocol.NetworkId
import de.kuschku.libquassel.quassel.BufferInfo
import de.kuschku.libquassel.quassel.syncables.BufferSyncer
import de.kuschku.libquassel.session.SessionManager
import de.kuschku.libquassel.util.flag.hasFlag
import de.kuschku.libquassel.util.helper.combineLatest
import de.kuschku.libquassel.util.helper.invoke
import de.kuschku.libquassel.util.helper.mapSwitchMap
import de.kuschku.libquassel.util.helper.nullIf
import de.kuschku.libquassel.util.helper.safeValue
import de.kuschku.libquassel.util.helper.value
import de.kuschku.libquassel.util.irc.HostmaskHelper
import de.kuschku.quasseldroid.R
import de.kuschku.quasseldroid.persistence.dao.findByBufferIdPaged
import de.kuschku.quasseldroid.persistence.dao.findById
import de.kuschku.quasseldroid.persistence.dao.findFirstByBufferId
import de.kuschku.quasseldroid.persistence.dao.get
import de.kuschku.quasseldroid.persistence.dao.hasVisibleMessages
import de.kuschku.quasseldroid.persistence.dao.lastMsgId
import de.kuschku.quasseldroid.persistence.dao.listen
import de.kuschku.quasseldroid.persistence.db.AccountDatabase
import de.kuschku.quasseldroid.persistence.db.QuasselDatabase
import de.kuschku.quasseldroid.persistence.models.MessageData
import de.kuschku.quasseldroid.service.BacklogRequester
import de.kuschku.quasseldroid.settings.AppearanceSettings
import de.kuschku.quasseldroid.settings.AutoCompleteSettings
import de.kuschku.quasseldroid.settings.BacklogSettings
import de.kuschku.quasseldroid.settings.MessageSettings
import de.kuschku.quasseldroid.settings.RedirectionSettings
import de.kuschku.quasseldroid.ui.info.user.UserInfoActivity
import de.kuschku.quasseldroid.util.Patterns
import de.kuschku.quasseldroid.util.avatars.AvatarHelper
import de.kuschku.quasseldroid.util.helper.loadWithFallbacks
import de.kuschku.quasseldroid.util.helper.mapReverse
import de.kuschku.quasseldroid.util.helper.safeSwitchMap
import de.kuschku.quasseldroid.util.helper.styledAttributes
import de.kuschku.quasseldroid.util.helper.switchMapNotNull
import de.kuschku.quasseldroid.util.helper.toLiveData
import de.kuschku.quasseldroid.util.helper.toggle
import de.kuschku.quasseldroid.util.helper.zip
import de.kuschku.quasseldroid.util.listener.AutocompleteTextListener
import de.kuschku.quasseldroid.util.service.ServiceBoundFragment
import de.kuschku.quasseldroid.util.ui.LinkLongClickMenuHelper
import de.kuschku.quasseldroid.util.ui.SpanFormatter
import de.kuschku.quasseldroid.viewmodel.ChatViewModel
import de.kuschku.quasseldroid.viewmodel.data.Avatar
import de.kuschku.quasseldroid.viewmodel.helper.ChatViewModelHelper
import org.threeten.bp.ZoneId
import org.threeten.bp.ZonedDateTime
import org.threeten.bp.temporal.ChronoUnit
import javax.inject.Inject
import kotlin.math.roundToInt

class MessageListFragment : ServiceBoundFragment() {
  lateinit var messageList: RecyclerView
  lateinit var scrollDown: FloatingActionButton
  lateinit var swipeRefreshLayout: SwipeRefreshLayout

  @Inject
  lateinit var appearanceSettings: AppearanceSettings

  @Inject
  lateinit var autoCompleteSettings: AutoCompleteSettings

  @Inject
  lateinit var backlogSettings: BacklogSettings

  @Inject
  lateinit var messageSettings: MessageSettings

  @Inject
  lateinit var redirectionSettings: RedirectionSettings

  @Inject
  lateinit var database: QuasselDatabase

  @Inject
  lateinit var accountDatabase: AccountDatabase

  @Inject
  lateinit var adapter: MessageAdapter

  @Inject
  lateinit var chatViewModel: ChatViewModel

  @Inject
  lateinit var modelHelper: ChatViewModelHelper

  @Inject
  lateinit var autocompleteTextListener: AutocompleteTextListener

  private lateinit var linearLayoutManager: LinearLayoutManager

  private lateinit var backlogRequester: BacklogRequester

  private var lastBuffer: BufferId? = null
  private var previousMessageId: MsgId? = null
  private var previousLoadKey: Int? = null

  private var actionMode: ActionMode? = null

  private val actionModeCallback = object : ActionMode.Callback {
    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) = when (item?.itemId) {
      R.id.action_user_info -> {
        modelHelper.chat.selectedMessages.safeValue?.values?.firstOrNull()?.let { msg ->
          modelHelper.connectedSession.value?.orNull()?.bufferSyncer?.let { bufferSyncer ->
            modelHelper.bufferData.value?.info?.let(BufferInfo::networkId)?.let { networkId ->
              UserInfoActivity.launch(
                requireContext(),
                openBuffer = false,
                networkId = networkId,
                bufferId = bufferSyncer.find(
                  bufferName = HostmaskHelper.nick(msg.original.sender),
                  networkId = networkId,
                  type = Buffer_Type.of(Buffer_Type.QueryBuffer)
                )?.let(BufferInfo::bufferId),
                hostmask = msg.original.sender,
                realname = msg.original.realName
              )
            }
          }

          true
        } ?: false
      }
      R.id.action_copy      -> {
        val builder = SpannableStringBuilder()
        modelHelper.chat.selectedMessages.safeValue?.values.orEmpty().asSequence().sortedBy {
          it.original.messageId
        }.map {
          if (it.name != null && it.content != null) {
            SpanFormatter.format(getString(R.string.message_format_copy_complex),
                                 it.time,
                                 it.name,
                                 it.content)
          } else {
            SpanFormatter.format(getString(R.string.message_format_copy), it.time, it.combined)
          }
        }.forEach {
          builder.append(it)
          builder.append("\n")
        }

        val data = if (builder.endsWith('\n'))
          builder.subSequence(0, builder.length - 1)
        else
          builder

        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(null, data))
        actionMode?.finish()
        true
      }
      R.id.action_share     -> {
        val builder = SpannableStringBuilder()
        modelHelper.chat.selectedMessages.safeValue?.values.orEmpty().asSequence().sortedBy {
          it.original.messageId
        }.map {
          if (it.name != null && it.content != null) {
            SpanFormatter.format(getString(R.string.message_format_copy_complex),
                                 it.time,
                                 it.name,
                                 it.content)
          } else {
            SpanFormatter.format(getString(R.string.message_format_copy), it.time, it.combined)
          }
        }.forEach {
          builder.append(it)
          builder.append("\n")
        }

        val data = if (builder.endsWith('\n'))
          builder.subSequence(0, builder.length - 1)
        else
          builder

        val intent = Intent(Intent.ACTION_SEND)
        intent.type = "text/plain"
        intent.putExtra(Intent.EXTRA_TEXT, data)
        requireContext().startActivity(
          Intent.createChooser(
            intent,
            requireContext().getString(R.string.label_share)
          )
        )
        actionMode?.finish()
        true
      }
      else                  -> false
    }

    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
      actionMode = mode
      mode?.menuInflater?.inflate(R.menu.context_messages, menu)
      return true
    }

    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
      mode?.tag = "MESSAGES"
      return true
    }

    override fun onDestroyActionMode(mode: ActionMode?) {
      actionMode = null
      modelHelper.chat.selectedMessages.onNext(emptyMap())
    }
  }

  private val boundaryCallback = object : PagedList.BoundaryCallback<DisplayMessage>() {
    override fun onItemAtFrontLoaded(itemAtFront: DisplayMessage) = Unit
    override fun onItemAtEndLoaded(itemAtEnd: DisplayMessage) {
      loadMore()
    }
  }

  override fun onCreateView(
    inflater: LayoutInflater, container: ViewGroup?,
    savedInstanceState: Bundle?
  ): View? {
    val view = inflater.inflate(R.layout.chat_messages, container, false)
    this.messageList = view.findViewById(R.id.messages)
    this.scrollDown = view.findViewById(R.id.scrollDown)
    this.swipeRefreshLayout = view.findViewById(R.id.swipeRefreshLayout)

    linearLayoutManager = LinearLayoutManager(context)
    linearLayoutManager.reverseLayout = true

    backlogRequester = BacklogRequester(modelHelper.connectedSession, database, accountDatabase)

    // BOT tag on the separate nickname line
    var botSession: de.kuschku.libquassel.session.ISession? = null
    modelHelper.connectedSession.toLiveData().observe(viewLifecycleOwner) { botSession = it?.orNull() }
    adapter.collapseEvents = messageSettings.collapseEvents
    adapter.setBotLookup { networkId, nick ->
      botSession?.network(networkId)?.let { network ->
        val botMode = network.support("BOT").orEmpty().take(1)
        botMode.isNotEmpty() && network.ircUser(nick)?.userModes()?.contains(botMode) == true
      } ?: false
    }
    adapter.setOnClickListener { msg ->
      if (actionMode != null) {
        when (modelHelper.chat.selectedMessagesToggle(msg.original.messageId, msg)) {
          0    -> actionMode?.finish()
          1    -> actionMode?.menu?.findItem(R.id.action_user_info)?.isVisible = true
          else -> actionMode?.menu?.findItem(R.id.action_user_info)?.isVisible = false
        }
      } else if (msg.hasSpoilers) {
        val value = modelHelper.chat.expandedMessages.safeValue
        modelHelper.chat.expandedMessages.onNext(
          if (value.contains(msg.original.messageId)) value - msg.original.messageId
          else value + msg.original.messageId
        )
      }
    }
    adapter.setOnLongClickListener { msg ->
      if (actionMode == null) {
        activity?.startActionMode(actionModeCallback)
      }
      when (modelHelper.chat.selectedMessagesToggle(msg.original.messageId, msg)) {
        0    -> actionMode?.finish()
        1    -> actionMode?.menu?.findItem(R.id.action_user_info)?.isVisible = true
        else -> actionMode?.menu?.findItem(R.id.action_user_info)?.isVisible = false
      }
    }
    if (autoCompleteSettings.senderDoubleClick)
      adapter.setOnDoubleClickListener { msg ->
        autocompleteTextListener.autocompleteText(HostmaskHelper.nick(msg.sender), ": ")
      }
    adapter.setOnSenderIconClickListener { msg ->
      modelHelper.connectedSession.value?.orNull()?.bufferSyncer?.let { bufferSyncer ->
        modelHelper.bufferData.value?.info?.let(BufferInfo::networkId)?.let { networkId ->
          UserInfoActivity.launch(
            requireContext(),
            openBuffer = false,
            networkId = networkId,
            bufferId = bufferSyncer.find(
              bufferName = HostmaskHelper.nick(msg.sender),
              networkId = networkId,
              type = Buffer_Type.of(Buffer_Type.QueryBuffer)
            )?.let(BufferInfo::bufferId),
            hostmask = msg.sender,
            realname = msg.realName
          )
        }
      }
    }
    adapter.setOnUrlLongClickListener(LinkLongClickMenuHelper())

    messageList.adapter = adapter
    messageList.layoutManager = linearLayoutManager
    messageList.itemAnimator = null

    val senderColors = requireContext().theme.styledAttributes(
      R.attr.senderColor0, R.attr.senderColor1, R.attr.senderColor2, R.attr.senderColor3,
      R.attr.senderColor4, R.attr.senderColor5, R.attr.senderColor6, R.attr.senderColor7,
      R.attr.senderColor8, R.attr.senderColor9, R.attr.senderColorA, R.attr.senderColorB,
      R.attr.senderColorC, R.attr.senderColorD, R.attr.senderColorE, R.attr.senderColorF
    ) {
      IntArray(length()) {
        getColor(it, 0)
      }
    }

    swipeRefreshLayout.setColorSchemeColors(*senderColors)
    swipeRefreshLayout.setOnRefreshListener {
      loadMore()
    }

    var isScrolling = false
    messageList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
      override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
        val canScrollDown = recyclerView.canScrollVertically(1)
        val isScrollingDown = dy > 0

        scrollDown.toggle(canScrollDown && isScrollingDown)
      }

      override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
        isScrolling = when (newState) {
          RecyclerView.SCROLL_STATE_SETTLING, RecyclerView.SCROLL_STATE_IDLE -> false
          RecyclerView.SCROLL_STATE_DRAGGING                                 -> true
          else                                                               -> isScrolling
        }
      }
    })

    fun processMessages(list: List<MessageData>, selected: Set<MsgId>,
                        expanded: Set<MsgId>, markerLine: MsgId?): List<DisplayMessage> {
      var previous: MessageData? = null
      var previousDate: ZonedDateTime? = null
      return list.mapReverse {
        val date = it.time.atZone(ZoneId.systemDefault()).truncatedTo(ChronoUnit.DAYS)
        val isSameDay = previousDate?.isEqual(date) ?: false
        val isFollowUp = previous?.sender == it.sender && previous?.type == it.type && isSameDay
        previous = it
        previousDate = date
        DisplayMessage(
          content = it,
          hasDayChange = !isSameDay,
          isFollowUp = isFollowUp,
          isSelected = selected.contains(it.messageId),
          isExpanded = expanded.contains(it.messageId),
          isMarkerLine = markerLine == it.messageId,
          // Do not run the emoji regex if not necessary, this saves quite a bit of performance
          isEmoji = it.type.hasFlag(Message_Type.Plain) &&
                    it.content.isNotBlank() &&
                    messageSettings.largerEmoji && Patterns.EMOJI.matches(it.content)
        )
      }
    }

    val data = combineLatest(modelHelper.bufferSyncer,
                             modelHelper.chat.bufferId,
                             modelHelper.chat.selectedMessages,
                             modelHelper.chat.expandedMessages,
                             modelHelper.markerLine)
      .toLiveData().switchMapNotNull { (bufferSyncer, buffer, selected, expanded, markerLine) ->
        val network = bufferSyncer.orNull()?.bufferInfo(buffer)?.networkId ?: NetworkId(0)
        val serverBuffer = bufferSyncer.orNull()?.find(
          networkId = network,
          type = Buffer_Type.of(Buffer_Type.StatusBuffer)
        )?.bufferId ?: BufferId(0)

        accountDatabase.accounts().listen(accountId).safeSwitchMap {
          database.filtered().listen(accountId,
                                     buffer,
                                     it.defaultFiltered).switchMapNotNull { savedFilter ->
            modelHelper.chat.showFiltered.toLiveData().switchMapNotNull { shownChats ->
            // Filtered types shown for now in this chat: no filter
            val filtered = if (buffer in shownChats) 0 else savedFilter
            LivePagedListBuilder(
              database.message().findByBufferIdPaged(network,
                                                     serverBuffer,
                                                     buffer,
                                                     filtered,
                                                     redirectionSettings.userNotices,
                                                     redirectionSettings.serverNotices,
                                                     redirectionSettings.errors).mapByPage {
                processMessages(it, selected.keys, expanded, markerLine.orNull())
              },
              PagedList.Config.Builder()
                .setPageSize(backlogSettings.pageSize)
                .setPrefetchDistance(backlogSettings.pageSize)
                .setInitialLoadSizeHint(backlogSettings.pageSize)
                .setEnablePlaceholders(true)
                .build()
            ).setBoundaryCallback(boundaryCallback)
              .setInitialLoadKey(previousLoadKey)
              .build()
            }
          }
        }
      }

    val lastMessageId = modelHelper.chat.bufferId.toLiveData().switchMapNotNull {
      database.message().lastMsgId(it)
    }

    modelHelper.chat.bufferId.toLiveData().observe(viewLifecycleOwner) { bufferId ->
      swipeRefreshLayout.isEnabled = (bufferId != null || bufferId?.isValidId() == true)
    }

    // A reconnect empties the local message store; remember where the reader was so
    // the chat can come back to that spot instead of jumping to the newest messages
    modelHelper.sessionManager.mapSwitchMap(SessionManager::state).distinctUntilChanged()
      .toLiveData().observe(viewLifecycleOwner) { state ->
        val connected = state?.orNull() == ConnectionState.CONNECTED
        if (!connected && wasConnected) {
          val pos = linearLayoutManager.findFirstVisibleItemPosition()
          restoreAfterReconnect = if (pos >= 2) adapter[pos]?.content?.messageId else null
        } else if (connected && !wasConnected) {
          restoreAfterReconnect?.let { target ->
            restoreAfterReconnect = null
            messageList.postDelayed({
              if (view != null) {
                quietJump = true
                modelHelper.chat.jumpTo.onNext(target)
              }
            }, 1500)
          }
        }
        wasConnected = connected
      }

    combineLatest(modelHelper.bufferSyncer,
                  modelHelper.sessionManager.mapSwitchMap(SessionManager::state).distinctUntilChanged())
      .toLiveData().observe(viewLifecycleOwner) { (bufferSyncer, state) ->
        if (state?.orNull() == ConnectionState.CONNECTED) {
          runInBackgroundDelayed(16) {
            modelHelper.chat.bufferId { bufferId ->
              val currentNetwork = bufferSyncer.orNull()?.bufferInfo(bufferId)?.networkId
                ?: NetworkId(0)
              val currentServerBuffer = bufferSyncer.orNull()?.find(
                networkId = currentNetwork,
                type = Buffer_Type.of(Buffer_Type.StatusBuffer)
              )?.bufferId ?: BufferId(0)

              val filtered = database.filtered().get(
                accountId,
                bufferId,
                accountDatabase.accounts().findById(accountId)?.defaultFiltered
                  ?: 0
              )
              // Try loading messages when switching to isEmpty bufferId
              val hasVisibleMessages = database.message().hasVisibleMessages(
                currentNetwork,
                currentServerBuffer,
                bufferId,
                filtered,
                redirectionSettings.userNotices,
                redirectionSettings.serverNotices,
                redirectionSettings.errors
              )
              if (!hasVisibleMessages) {
                if (bufferId.isValidId() && bufferId != BufferId.MAX_VALUE) {
                  loadMore(initial = true)
                }
              }
            }
          }
        }
      }

    // While the full-screen editor covers the chat nothing is marked as read; closing it
    // marks what came in meanwhile (#230)
    var pendingRead: Pair<BufferSyncer, de.kuschku.quasseldroid.persistence.models.MessageData>? = null
    modelHelper.chat.editorExpanded.toLiveData().observe(viewLifecycleOwner) { expanded ->
      if (expanded == false) pendingRead?.let { (syncer, message) ->
        pendingRead = null
        runInBackground {
          if (previousMessageId != message.messageId) {
            markAsRead(syncer, message.bufferId, message.messageId)
            previousMessageId = message.messageId
          }
        }
      }
    }

    modelHelper.connectedSession.toLiveData().zip(lastMessageId).observe(viewLifecycleOwner) {
      val sessionNow = it?.first?.orNull()
      val messageNow = it?.second
      if (modelHelper.chat.editorExpanded.value == true) {
        if (sessionNow != null && messageNow != null) pendingRead = sessionNow.bufferSyncer to messageNow
        return@observe
      }
      runInBackground {
        val session = it?.first?.orNull()
        val message = it?.second
        val bufferSyncer = session?.bufferSyncer
        if (message != null && bufferSyncer != null && previousMessageId != message.messageId) {
          markAsRead(bufferSyncer, message.bufferId, message.messageId)
          previousMessageId = message.messageId
        }
      }
    }

    var hasLoaded = false
    fun checkScroll() {
      if (hasLoaded) {
        if (linearLayoutManager.findFirstVisibleItemPosition() < 2 && !isScrolling) {
          messageList.scrollToPosition(0)
        }
      } else {
        savedInstanceState?.apply {
          (messageList.layoutManager as RecyclerView.LayoutManager).onRestoreInstanceState(
            getParcelable(KEY_STATE_LIST))
        }
        hasLoaded = true
      }
    }

    adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
      override fun onChanged() = checkScroll()
      override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = checkScroll()
    })

    scrollDown.hide(object : FloatingActionButton.OnVisibilityChangedListener() {
      override fun onHidden(fab: FloatingActionButton) {
        (fab as View).visibility = View.VISIBLE
      }
    })
    scrollDown.setOnClickListener { messageList.scrollToPosition(0) }

    // Jump to a message (highlights, history search, marker line): fetch the history back to it
    // if this device doesn't have it, then page through the list until it's there
    modelHelper.chat.jumpTo.toLiveData().observe(viewLifecycleOwner) { target ->
      if (target == null || target.id < 0) return@observe
      modelHelper.chat.bufferId { bufferId -> startJump(bufferId, target) }
    }

    val avatarSize = TypedValue.applyDimension(
      TypedValue.COMPLEX_UNIT_SP,
      messageSettings.textSize * 2.5f,
      requireContext().resources.displayMetrics
    ).roundToInt()

    val sizeProvider = FixedPreloadSizeProvider<List<Avatar>>(avatarSize, avatarSize)

    val preloadModelProvider = object : ListPreloader.PreloadModelProvider<List<Avatar>> {
      override fun getPreloadItems(position: Int) = listOfNotNull(
        adapter[position]?.content?.let { AvatarHelper.avatar(messageSettings, it, avatarSize) }
      )

      override fun getPreloadRequestBuilder(item: List<Avatar>) =
        Glide.with(this@MessageListFragment).loadWithFallbacks(item)?.override(avatarSize)
    }

    val preloader = RecyclerViewPreloader(Glide.with(this), preloadModelProvider, sizeProvider, 10)

    messageList.addOnScrollListener(preloader)
    messageList.addItemDecoration(MarkerLineItemDecoration(
      adapter, requireContext(), R.dimen.markerline_height, R.attr.colorMarkerLine
    ))

    savedInstanceState?.run {
      (messageList.layoutManager as RecyclerView.LayoutManager).onRestoreInstanceState(getParcelable(
        KEY_STATE_LIST))
      previousLoadKey = getInt(KEY_STATE_PAGING).nullIf { it == -1 }
      lastBuffer = BufferId(getInt(KEY_STATE_BUFFER)).nullIf { !it.isValidId() }
    }

    data.observe(viewLifecycleOwner) { list ->
      previousLoadKey = list?.lastKey as? Int
      val firstVisibleItemPosition = linearLayoutManager.findFirstVisibleItemPosition()
      val firstVisibleMessageId = adapter[firstVisibleItemPosition]?.content?.messageId
      runInBackground {
        activity?.runOnUiThread {
          list?.let(adapter::submitList)
        }

        val buffer = modelHelper.chat.bufferId.safeValue
          ?: BufferId(-1)
        val network = modelHelper.bufferSyncer.value?.orNull()?.bufferInfo(buffer)?.networkId
          ?: NetworkId(0)
        val serverBuffer = modelHelper.bufferSyncer.value?.orNull()?.find(
          networkId = network,
          type = Buffer_Type.of(Buffer_Type.StatusBuffer)
        )?.bufferId ?: BufferId(0)
        if (buffer != lastBuffer) {
          adapter.clearCache()
          modelHelper.connectedSession.value?.orNull()?.bufferSyncer?.let { bufferSyncer ->
            onBufferChange(
              lastBuffer,
              network,
              buffer,
              serverBuffer,
              firstVisibleMessageId,
              bufferSyncer
            )
          }
          modelHelper.backend.value?.orNull()?.setCurrentBuffer(buffer)
          lastBuffer = buffer
        }
      }
    }

    return view
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putParcelable(KEY_STATE_LIST, messageList.layoutManager?.onSaveInstanceState())
    outState.putInt(KEY_STATE_PAGING, previousLoadKey ?: -1)
    outState.putInt(KEY_STATE_BUFFER, lastBuffer?.id ?: -1)
  }

  private fun markAsRead(bufferSyncer: BufferSyncer, buffer: BufferId, lastMessageId: MsgId?) {
    bufferSyncer.requestMarkBufferAsRead(buffer)
    if (lastMessageId != null)
      bufferSyncer.requestSetLastSeenMsg(buffer, lastMessageId)
  }

  private fun onBufferChange(
    previous: BufferId?,
    currentNetwork: NetworkId,
    current: BufferId,
    currentServerBuffer: BufferId,
    lastMessageId: MsgId?,
    bufferSyncer: BufferSyncer
  ) {
    if (previous != null && lastMessageId != null) {
      bufferSyncer.requestSetMarkerLine(previous, lastMessageId)
    }
    // Try loading messages when switching to isEmpty bufferId
    val filtered = database.filtered().get(accountId,
                                           current,
                                           accountDatabase.accounts().findById(accountId)?.defaultFiltered
                                           ?: 0)
    val hasVisibleMessages = database.message().hasVisibleMessages(currentNetwork,
                                                                   currentServerBuffer,
                                                                   current,
                                                                   filtered,
                                                                   redirectionSettings.userNotices,
                                                                   redirectionSettings.serverNotices,
                                                                   redirectionSettings.errors)
    if (!hasVisibleMessages) {
      if (current.isValidId() && current != BufferId.MAX_VALUE) {
        loadMore(initial = true)
      }
    }
    activity?.runOnUiThread { messageList.scrollToPosition(0) }
  }

  override fun onPause() {
    val previous = lastBuffer
    val firstVisibleItemPosition = linearLayoutManager.findFirstVisibleItemPosition()
    val messageId = adapter[firstVisibleItemPosition]?.content?.messageId
    val bufferSyncer = modelHelper.connectedSession.value?.orNull()?.bufferSyncer
    if (previous != null && messageId != null) {
      bufferSyncer?.requestSetMarkerLine(previous, messageId)
    }
    super.onPause()
  }

  private var jumpAttempts = 0
  private var wasConnected = false
  private var restoreAfterReconnect: MsgId? = null
  /** Going back to the reading position after a reconnect: no flash, no "not found" */
  private var quietJump = false

  private fun startJump(bufferId: BufferId, target: MsgId) {
    runInBackground {
      val oldest = database.message().oldestStoredMsgId(bufferId.id)
      val session = modelHelper.connectedSession.value?.orNull()
      if ((oldest == null || oldest > target.id) && session != null) {
        // Everything from the target up to what we have, plus some context before it
        session.backlogManager.requestBacklog(
          bufferId,
          first = target,
          last = if (oldest != null) MsgId(oldest) else MsgId(-1),
          limit = JUMP_MAX_MESSAGES,
          additional = backlogSettings.pageSize
        ) { true }
      }
      activity?.runOnUiThread {
        jumpAttempts = 0
        findJumpTarget(target)
      }
    }
  }

  /** Looks for [target] in the list; items that aren't loaded yet are loaded by asking for them */
  private fun findJumpTarget(target: MsgId) {
    if (view == null || modelHelper.chat.jumpTo.value != target) return
    val list = adapter.currentList
    var found = -1
    if (list != null) {
      for (i in 0 until list.size) {
        val item = list[i]  // a placeholder triggers loading around it
        if (item == null) continue
        val id = item.content.messageId
        if (id == target) { found = i; break }
        if (id < target) break  // newest first: we're past it
      }
    }
    when {
      found >= 0 -> {
        modelHelper.chat.jumpTo.onNext(MsgId(-1))
        linearLayoutManager.scrollToPositionWithOffset(found, messageList.height / 3)
        if (!quietJump) messageList.post { flash(found) }
        quietJump = false
      }
      jumpAttempts++ < JUMP_TRIES ->
        // still loading (placeholders, or the requested history hasn't arrived yet)
        messageList.postDelayed({ findJumpTarget(target) }, 250)
      else -> {
        // Not shown here: filtered out, deleted by retention, or the history never came
        modelHelper.chat.jumpTo.onNext(MsgId(-1))
        if (quietJump) { quietJump = false; return }
        android.widget.Toast.makeText(requireContext(), R.string.label_jump_not_found,
                                      android.widget.Toast.LENGTH_SHORT).show()
      }
    }
  }

  /** Briefly tints the message so it's easy to spot */
  private fun flash(position: Int) {
    val holder = messageList.findViewHolderForAdapterPosition(position) ?: return
    val v = holder.itemView
    val color = requireContext().theme.styledAttributes(R.attr.colorTintHighlight) { getColor(0, 0) }
    val tint = android.graphics.drawable.ColorDrawable(color).apply { alpha = 90 }
    v.foreground = tint
    android.animation.ObjectAnimator.ofInt(tint, "alpha", 90, 0).apply {
      startDelay = 600
      duration = 1200
      addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) { v.foreground = null }
      })
      start()
    }
  }

  private fun loadMore(initial: Boolean = false, lastMessageId: MsgId? = null) {
    // This can be called *after* we’re already detached from the activity
    activity?.runOnUiThread {
      modelHelper.chat.bufferId { bufferId ->
        if (bufferId.isValidId() && bufferId != BufferId.MAX_VALUE) {
          if (initial) swipeRefreshLayout.isRefreshing = true
          runInBackground {
            backlogRequester.loadMore(
              accountId = accountId,
              buffer = bufferId,
              amount = if (initial) backlogSettings.initialAmount else backlogSettings.pageSize,
              pageSize = backlogSettings.pageSize,
              lastMessageId = lastMessageId
                              ?: database.message().findFirstByBufferId(bufferId)?.messageId
                              ?: MsgId(-1),
              untilAllVisible = initial
            ) {
              activity?.runOnUiThread {
                swipeRefreshLayout.isRefreshing = false
              }
            }
          }
        }
      }
    }
  }

  companion object {
    private const val KEY_STATE_LIST = "KEY_STATE_LIST"
    private const val KEY_STATE_PAGING = "KEY_STATE_PAGING"
    private const val KEY_STATE_BUFFER = "KEY_STATE_BUFFER"
    private const val JUMP_MAX_MESSAGES = 2000
    private const val JUMP_TRIES = 40
  }
}
