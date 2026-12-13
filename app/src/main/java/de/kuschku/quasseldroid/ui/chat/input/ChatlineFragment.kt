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

package de.kuschku.quasseldroid.ui.chat.input

import de.kuschku.libquassel.util.flag.hasFlag
import android.content.Context
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.appcompat.widget.AppCompatImageButton
import androidx.lifecycle.Observer
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import de.kuschku.libquassel.quassel.syncables.interfaces.IAliasManager
import de.kuschku.libquassel.util.Optional
import de.kuschku.libquassel.util.helper.invoke
import de.kuschku.quasseldroid.R
import de.kuschku.quasseldroid.settings.AppearanceSettings
import de.kuschku.quasseldroid.settings.AutoCompleteSettings
import de.kuschku.quasseldroid.settings.MessageSettings
import de.kuschku.quasseldroid.ui.chat.ChatActivity
import de.kuschku.quasseldroid.util.emoji.EmojiHandler
import de.kuschku.quasseldroid.util.helper.lineSequence
import de.kuschku.quasseldroid.util.helper.retint
import de.kuschku.quasseldroid.util.helper.setTooltip
import de.kuschku.quasseldroid.util.helper.toLiveData
import de.kuschku.quasseldroid.util.helper.visibleIf
import de.kuschku.quasseldroid.util.irc.format.ContentFormatter
import de.kuschku.quasseldroid.util.irc.format.IrcFormatDeserializer
import de.kuschku.quasseldroid.util.irc.format.IrcFormatSerializer
import de.kuschku.quasseldroid.util.listener.LinkClickListener
import de.kuschku.quasseldroid.util.listener.QuasselLinkClickListener
import de.kuschku.quasseldroid.util.service.ServiceBoundFragment
import de.kuschku.quasseldroid.viewmodel.helper.EditorViewModelHelper
import javax.inject.Inject

class ChatlineFragment : ServiceBoundFragment() {
  lateinit var chatline: RichEditText
  lateinit var toolbar: RichToolbar
  lateinit var send: AppCompatImageButton
  lateinit var tabComplete: AppCompatImageButton
  lateinit var messageHistory: RecyclerView
  lateinit var autoCompleteList: RecyclerView
  lateinit var close: AppCompatImageButton
  lateinit var cardPanel: View
  lateinit var editorContainer: View

  @Inject
  lateinit var autoCompleteSettings: AutoCompleteSettings

  @Inject
  lateinit var messageSettings: MessageSettings

  @Inject
  lateinit var appearanceSettings: AppearanceSettings

  @Inject
  lateinit var ircFormatDeserializer: IrcFormatDeserializer

  @Inject
  lateinit var contentFormatter: ContentFormatter

  @Inject
  lateinit var ircFormatSerializer: IrcFormatSerializer

  @Inject
  lateinit var internalLinkClickListener: LinkClickListener
  lateinit var linkClickListener: LinkClickListener

  @Inject
  lateinit var autoCompleteAdapter: AutoCompleteAdapter

  @Inject
  lateinit var emojiHandler: EmojiHandler

  lateinit var editorHelper: EditorHelper

  lateinit var autoCompleteHelper: AutoCompleteHelper

  lateinit var historyBottomSheet: BottomSheetBehavior<View>

  @Inject
  lateinit var modelHelper: EditorViewModelHelper

  private val historyBottomSheetCallback: OnBackPressedCallback = object : OnBackPressedCallback(false) {
    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
      historyBottomSheet.updateBackProgress(backEvent)
    }

    override fun handleOnBackStarted(backEvent: BackEventCompat) {
      historyBottomSheet.startBackProgress(backEvent)
    }

    override fun handleOnBackCancelled() {
      historyBottomSheet.cancelBackProgress()
    }

    override fun handleOnBackPressed() {
      historyBottomSheet.handleBackInvoked()
      historyBottomSheet.state = BottomSheetBehavior.STATE_COLLAPSED
    }
  }

  val historySlideListener = object : BottomSheetBehavior.BottomSheetCallback() {
    override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit

    override fun onStateChanged(bottomSheet: View, newState: Int) {
      historyBottomSheetCallback.isEnabled = newState == BottomSheetBehavior.STATE_EXPANDED
    }
  }

  val panelSlideListener = object : BottomSheetBehavior.BottomSheetCallback() {
    override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit

    override fun onStateChanged(bottomSheet: View, newState: Int) {
      editorHelper.setMultiLine(newState != BottomSheetBehavior.STATE_COLLAPSED)
    }
  }

  override fun onAttach(context: Context) {
    super.onAttach(context)
    linkClickListener = QuasselLinkClickListener(internalLinkClickListener) {
      activity?.let {
        if (it !is ChatActivity) {
          it.finish()
        }
      }
    }

    activity?.onBackPressedDispatcher?.addCallback(this, historyBottomSheetCallback)
  }

  private var sendTyping: (de.kuschku.libquassel.quassel.BufferInfo, String) -> Unit = { _, _ -> }

  override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,
                            savedInstanceState: Bundle?): View? {
    val view = inflater.inflate(R.layout.chat_chatline, container, false)
    this.chatline = view.findViewById(R.id.chatline)
    this.toolbar = view.findViewById(R.id.formatting_toolbar)
    this.send = view.findViewById(R.id.send)
    this.tabComplete = view.findViewById(R.id.tab_complete)
    this.messageHistory = view.findViewById(R.id.msg_history)
    this.autoCompleteList = view.findViewById(R.id.autocomplete_list)
    this.close = view.findViewById(R.id.close)
    this.cardPanel = view.findViewById(R.id.card_panel)
    this.editorContainer = view.findViewById(R.id.editor_container)

    autoCompleteHelper = AutoCompleteHelper(
      requireActivity(),
      autoCompleteSettings,
      messageSettings,
      ircFormatDeserializer,
      linkClickListener,
      contentFormatter,
      modelHelper,
      emojiHandler
    )

    editorHelper = EditorHelper(
      requireActivity(),
      chatline,
      toolbar,
      autoCompleteHelper,
      autoCompleteSettings,
      appearanceSettings
    )

    modelHelper.editor.lastWord.onNext(editorHelper.lastWord)

    val autoCompleteBottomSheet = BottomSheetBehavior.from(autoCompleteList)
    if (autoCompleteSettings.prefix || autoCompleteSettings.auto) {
      autoCompleteAdapter.setOnClickListener(chatline::autoComplete)
      autoCompleteList.layoutManager = LinearLayoutManager(context)
      autoCompleteList.itemAnimator = DefaultItemAnimator()
      autoCompleteList.adapter = autoCompleteAdapter
      autoCompleteHelper.addDataListener {
        autoCompleteBottomSheet.state =
          if (it.isEmpty()) BottomSheetBehavior.STATE_HIDDEN
          else BottomSheetBehavior.STATE_COLLAPSED
        autoCompleteAdapter.submitList(it)
      }
    }

    historyBottomSheet = BottomSheetBehavior.from(cardPanel)
    historyBottomSheet.state = BottomSheetBehavior.STATE_HIDDEN
    historyBottomSheet.addBottomSheetCallback(historySlideListener)
    messageHistory.itemAnimator = DefaultItemAnimator()
    messageHistory.layoutManager = LinearLayoutManager(requireContext())
    val messageHistoryAdapter = MessageHistoryAdapter()
    messageHistoryAdapter.setOnItemClickListener { text ->
      editorHelper.replaceText(text)
      historyBottomSheet.state = BottomSheetBehavior.STATE_HIDDEN
    }
    close.setTooltip()
    close.setOnClickListener {
      historyBottomSheet.state = BottomSheetBehavior.STATE_HIDDEN
    }
    messageHistory.adapter = messageHistoryAdapter
    modelHelper.chat.recentlySentMessages.toLiveData()
      .observe(viewLifecycleOwner, Observer(messageHistoryAdapter::submitList))
    messageHistoryAdapter.setOnUpdateFinishedListener {
      messageHistory.scrollToPosition(0)
    }

    // Typing notifications (quassel-qt6 "Typing" feature), same rules as the desktop client
    var typingState = "done"
    var typingBuffer: de.kuschku.libquassel.quassel.BufferInfo? = null
    var lastActiveSent = 0L
    val typingIdle = Runnable {
      val buffer = typingBuffer
      if (typingState == "active" && buffer != null) sendTyping(buffer, "paused")
    }

    fun sendTypingTo(
      session: de.kuschku.libquassel.session.ISession,
      buffer: de.kuschku.libquassel.quassel.BufferInfo,
      state: String
    ) {
      if (!session.features.negotiated.hasFeature(de.kuschku.libquassel.quassel.ExtendedFeature.Typing)) return
      if (!buffer.type.hasFlag(de.kuschku.libquassel.protocol.Buffer_Type.ChannelBuffer) &&
        !buffer.type.hasFlag(de.kuschku.libquassel.protocol.Buffer_Type.QueryBuffer)) return
      session.rpcHandler.sendInput(buffer, "/TYPING $state")
      typingState = state
      typingBuffer = buffer
      if (state == "active") lastActiveSent = System.currentTimeMillis()
    }
    fun sendTypingState(buffer: de.kuschku.libquassel.quassel.BufferInfo, state: String) {
      var session: de.kuschku.libquassel.session.ISession? = null
      modelHelper.connectedSession { session = it.orNull() }
      val s = session ?: return
      sendTypingTo(s, buffer, state)
    }

    sendTyping = ::sendTypingState

    chatline.addTextChangedListener(object : android.text.TextWatcher {
      override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
      override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
      override fun afterTextChanged(s: android.text.Editable?) {
        val enabled = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
          .getBoolean(getString(R.string.preference_send_typing_key), true)
        if (!enabled) return
        var session: de.kuschku.libquassel.session.ISession? = null
        modelHelper.connectedSession { session = it.orNull() }
        var bufferId: de.kuschku.libquassel.protocol.BufferId? = null
        modelHelper.chat.bufferId { bufferId = it }
        val buffer = bufferId?.let { session?.bufferSyncer?.bufferInfo(it) }
        val text = s?.toString().orEmpty()
        val command = text.startsWith("/") && !text.startsWith("//") &&
          !text.startsWith("/me ", ignoreCase = true)
        chatline.removeCallbacks(typingIdle)
        if (text.isBlank() || command || buffer == null) {
          val last = typingBuffer
          if (typingState != "done" && last != null) sendTypingState(last, "done")
          return
        }
        val now = System.currentTimeMillis()
        if (typingState != "active" || typingBuffer?.bufferId != buffer.bufferId || now - lastActiveSent >= 3000)
          sendTypingState(buffer, "active")
        chatline.postDelayed(typingIdle, 5000)
      }
    })

    fun send() {
      val safeText =
        if (messageSettings.replaceEmoji) emojiHandler.replaceShortcodes(chatline.safeText)
        else chatline.safeText

      if (safeText.isNotEmpty()) {
        val lines = safeText.lineSequence().map {
          SpannableString(it).apply {
            for (span in getSpans(0, length, Any::class.java)) {
              if (getSpanFlags(span) and Spanned.SPAN_COMPOSING != 0) {
                removeSpan(span)
              }
            }
          } to ircFormatSerializer.toEscapeCodes(SpannableString(it))
        }

        for ((stripped, _) in lines) {
          modelHelper.chat.addRecentlySentMessage(stripped)
        }
        modelHelper.connectedSession { sessionOptional ->
          val session = sessionOptional.orNull()
          modelHelper.chat.bufferId { bufferId ->
            session?.bufferSyncer?.bufferInfo(bufferId)?.also { bufferInfo ->
              val output = mutableListOf<IAliasManager.Command>()
              for ((_, formatted) in lines) {
                session.aliasManager.processInput(bufferInfo, formatted, output)
              }
              for (command in output) {
                if (command.message.startsWith("/join", ignoreCase = true)) {
                  val channel = command.message
                    .substringAfter(' ')
                    .substringBefore(' ')
                    .split(",")
                    .last()

                  modelHelper.chat.chatToJoin.onNext(Optional.of(
                    Pair(command.buffer.networkId, channel)
                  ))
                }
              }
              for (command in output) {
                session.rpcHandler.sendInput(command.buffer, command.message)
              }
            }
          }
        }
      }
      modelHelper.chat.recentMessagesIndexReset()
      // The message itself ends the typing state on IRC
      typingState = "done"
      chatline.removeCallbacks(typingIdle)
      chatline.setText("")
    }

    editorHelper.setOnEnterListener(::send)
    editorHelper.setOnDownListener {
      chatline.setText(modelHelper.chat.recentMessagesIndexDown(chatline.safeText))
    }
    editorHelper.setOnUpListener {
      chatline.setText(modelHelper.chat.recentMessagesIndexUp())
    }
    send.setOnClickListener { send() }
    send.setTooltip()

    tabComplete.setTooltip()
    tabComplete.visibleIf(autoCompleteSettings.button)
    tabComplete.setOnClickListener {
      autoCompleteHelper.autoComplete()
    }

    toolbar.inflateMenu(R.menu.editor)
    toolbar.menu.retint(requireActivity())
    toolbar.setOnMenuItemClickListener {
      when (it.itemId) {
        R.id.action_input_history -> {
          historyBottomSheet.state = BottomSheetBehavior.STATE_EXPANDED
          true
        }
        else                      -> false
      }
    }

    return view
  }

  fun replaceText(text: CharSequence) {
    if (chatline.safeText.isNotEmpty()) {
      chatline.safeText.lineSequence().forEach(modelHelper.chat::addRecentlySentMessage)
    }
    editorHelper.replaceText(text)
  }
}
