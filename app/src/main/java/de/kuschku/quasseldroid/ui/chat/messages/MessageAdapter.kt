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

import android.annotation.SuppressLint
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.paging.PagedListAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import de.kuschku.libquassel.protocol.Message_Flag
import de.kuschku.libquassel.protocol.Message_Type
import de.kuschku.libquassel.util.flag.hasFlag
import de.kuschku.quasseldroid.R
import de.kuschku.quasseldroid.persistence.models.MessageData
import de.kuschku.quasseldroid.settings.MessageSettings
import de.kuschku.quasseldroid.util.helper.getOrPut
import de.kuschku.quasseldroid.util.helper.loadAvatars
import de.kuschku.quasseldroid.util.helper.visibleIf
import de.kuschku.quasseldroid.util.ui.BetterLinkMovementMethod
import de.kuschku.quasseldroid.util.ui.DoubleClickHelper
import de.kuschku.quasseldroid.viewmodel.data.FormattedMessage
import javax.inject.Inject

class MessageAdapter @Inject constructor(
  private val messageRenderer: MessageRenderer
) : PagedListAdapter<DisplayMessage, MessageAdapter.QuasselMessageViewHolder>(
  object : DiffUtil.ItemCallback<DisplayMessage>() {
    override fun areItemsTheSame(oldItem: DisplayMessage, newItem: DisplayMessage) =
      oldItem.content.messageId == newItem.content.messageId

    override fun areContentsTheSame(oldItem: DisplayMessage, newItem: DisplayMessage) =
      oldItem == newItem
  }) {
  private val movementMethod = BetterLinkMovementMethod.newInstance()
  private var clickListener: ((FormattedMessage) -> Unit)? = null

  fun setBotLookup(lookup: (de.kuschku.libquassel.protocol.NetworkId, String) -> Boolean) {
    (messageRenderer as? QuasselMessageRenderer)?.botLookup = lookup
  }
  private var longClickListener: ((FormattedMessage) -> Unit)? = null
  private var doubleClickListener: ((MessageData) -> Unit)? = null
  private var senderIconClickListener: ((MessageData) -> Unit)? = null
  private var expansionListener: ((MessageData) -> Unit)? = null
  private var urlLongClickListener: ((TextView, String) -> Boolean)? = null

  fun setOnClickListener(listener: ((FormattedMessage) -> Unit)?) {
    this.clickListener = listener
  }

  fun setOnLongClickListener(listener: ((FormattedMessage) -> Unit)?) {
    this.longClickListener = listener
  }

  fun setOnDoubleClickListener(listener: ((MessageData) -> Unit)?) {
    this.doubleClickListener = listener
  }

  fun setOnSenderIconClickListener(listener: ((MessageData) -> Unit)?) {
    this.senderIconClickListener = listener
  }

  fun setOnExpansionListener(listener: ((MessageData) -> Unit)?) {
    this.expansionListener = listener
  }

  fun setOnUrlLongClickListener(listener: ((TextView, String) -> Boolean)?) {
    this.urlLongClickListener = listener
  }

  init {
    movementMethod.setOnLinkLongClickListener { textView, url ->
      urlLongClickListener?.invoke(textView, url) ?: false
    }
  }

  private val messageCache = LruCache<DisplayMessage.Tag, FormattedMessage>(512)

  fun clearCache() {
    messageCache.evictAll()
  }

  // ---- Collapsing runs of joins/parts/quits/nick changes (#43) ----
  /** Set by the message list from the settings */
  var collapseEvents: Boolean = false
  /** Runs the user expanded, keyed by the run's oldest message */
  private val expandedRuns = mutableSetOf<Long>()

  private fun isEvent(item: DisplayMessage?): Boolean {
    val type = item?.content?.type ?: return false
    return type.hasFlag(Message_Type.Join) || type.hasFlag(Message_Type.Part) ||
      type.hasFlag(Message_Type.Quit) || type.hasFlag(Message_Type.Nick) ||
      type.hasFlag(Message_Type.NetsplitJoin) || type.hasFlag(Message_Type.NetsplitQuit)
  }

  /** The run [position] belongs to as (newest index, oldest index); the list is newest first */
  private fun runAround(position: Int): IntRange? {
    val list = currentList ?: return null
    if (!isEvent(list.getOrNull(position))) return null
    var newest = position
    // A day change sits above (before) its row, so a row with one starts a new run
    while (newest - 1 >= 0 && isEvent(list.getOrNull(newest - 1)) &&
           list.getOrNull(newest - 1)?.hasDayChange != true) newest--
    var oldest = position
    while (oldest + 1 < list.size && isEvent(list.getOrNull(oldest + 1)) &&
           list.getOrNull(oldest)?.hasDayChange != true) oldest++
    return if (oldest > newest) newest..oldest else null
  }

  /**
   * IRCCloud-style summary of a run, oldest first: "→ a and b joined ← c left ⇐ d quit
   * ↔ e popped in ↔ f nipped out · g_ → g". One entry per person: someone who joined and
   * left again "popped in", someone who left and came back "nipped out".
   */
  private fun summary(context: android.content.Context, run: IntRange): String {
    val list = currentList ?: return ""
    class Person(var nick: String, val first: Int, var last: Int, val wasNick: String)
    val people = LinkedHashMap<String, Person>()   // by current nick, lower case
    val renamed = mutableListOf<Pair<String, String>>()
    fun nickOf(sender: String) = sender.substringBefore('!')
    // oldest (highest index) to newest
    for (i in run.last downTo run.first) {
      val msg = list.getOrNull(i)?.content ?: continue
      val type = msg.type
      val kind = when {
        type.hasFlag(Message_Type.Join) || type.hasFlag(Message_Type.NetsplitJoin) -> 1
        type.hasFlag(Message_Type.Part) -> 2
        type.hasFlag(Message_Type.Quit) || type.hasFlag(Message_Type.NetsplitQuit) -> 3
        type.hasFlag(Message_Type.Nick) -> 4
        else -> continue
      }
      val nick = nickOf(msg.sender)
      if (kind == 4) {
        val newNick = msg.content.trim()
        val person = people.remove(nick.lowercase())
        if (person != null) {
          person.nick = newNick
          people[newNick.lowercase()] = person
        } else {
          val from = renamed.firstOrNull { it.second.equals(nick, true) }?.first ?: nick
          renamed.removeAll { it.second.equals(nick, true) }
          renamed += from to newNick
        }
        continue
      }
      val person = people[nick.lowercase()]
      if (person == null) people[nick.lowercase()] = Person(nick, kind, kind, nick)
      else person.last = kind
    }
    val joined = mutableListOf<String>(); val left = mutableListOf<String>()
    val quit = mutableListOf<String>(); val poppedIn = mutableListOf<String>()
    val nippedOut = mutableListOf<String>()
    for (p in people.values) {
      when {
        p.first == 1 && p.last == 1 -> joined += p.nick
        p.first == 1 -> poppedIn += p.nick
        p.last == 1 -> nippedOut += p.nick
        p.last == 2 -> left += p.nick
        else -> quit += p.nick
      }
    }
    fun names(list: List<String>): String {
      val shown = if (list.size > 5) list.take(4) else list
      val rest = list.size - shown.size
      val all = if (rest > 0) shown + context.getString(R.string.label_events_others, rest) else shown
      return when (all.size) {
        1 -> all[0]
        2 -> context.getString(R.string.label_events_two, all[0], all[1])
        else -> context.getString(R.string.label_events_many, all.dropLast(1).joinToString(", "), all.last())
      }
    }
    val parts = mutableListOf<String>()
    if (joined.isNotEmpty()) parts += "→ " + context.resources.getQuantityString(R.plurals.label_events_joined, joined.size, names(joined))
    if (left.isNotEmpty()) parts += "← " + context.resources.getQuantityString(R.plurals.label_events_left, left.size, names(left))
    if (quit.isNotEmpty()) parts += "⇐ " + context.resources.getQuantityString(R.plurals.label_events_quit, quit.size, names(quit))
    if (poppedIn.isNotEmpty()) parts += "↔ " + context.resources.getQuantityString(R.plurals.label_events_popped_in, poppedIn.size, names(poppedIn))
    if (nippedOut.isNotEmpty()) parts += "↔ " + context.resources.getQuantityString(R.plurals.label_events_nipped_out, nippedOut.size, names(nippedOut))
    val nickChanges = renamed.map { (a, b) -> "$a → $b" }
    return (parts + nickChanges).joinToString("  ")
  }

  override fun onBindViewHolder(holder: QuasselMessageViewHolder, position: Int) {
    getItem(position)?.let {
      messageRenderer.bind(
        holder,
        messageCache.getOrPut(it.tag) {
          messageRenderer.render(holder.itemView.context, it)
        },
        it.content
      )
    }
    holder.overrideClick = null
    holder.setCollapsedHidden(false)
    val run = if (collapseEvents) runAround(position) else null
    if (run != null) {
      val key = currentList?.getOrNull(run.last)?.content?.messageId?.id ?: return
      val expanded = key in expandedRuns
      val toggle = {
        if (!expandedRuns.remove(key)) expandedRuns.add(key)
        notifyItemRangeChanged(run.first, run.last - run.first + 1)
      }
      if (position == run.last) {
        // The run's oldest row (shown on top) carries the summary, IRCCloud-style:
        // "⊞ summary" folded, "⊟ summary" + its own event as the first "›" line unfolded
        val summary = summary(holder.itemView.context, run)
        holder.showSummary(if (expanded) "⊟ $summary" else "⊞ $summary", expanded)
        holder.overrideClick = toggle
      } else if (!expanded) {
        holder.setCollapsedHidden(true)
      } else {
        holder.indentEvent()
        holder.overrideClick = toggle
      }
    }
  }

  override fun onCurrentListChanged(previousList: androidx.paging.PagedList<DisplayMessage>?,
                                    currentList: androidx.paging.PagedList<DisplayMessage>?) {
    super.onCurrentListChanged(previousList, currentList)
    // New events extend runs at the newest end: refresh the rows whose summary may change
    if (collapseEvents && currentList != null && currentList.size > 0)
      notifyItemRangeChanged(0, minOf(currentList.size, 60))
  }

  override fun getItemViewType(position: Int) = getItem(position)?.let {
    it.content.type.value.toInt() or
      (if (it.content.flag.hasFlag(Message_Flag.Highlight)) MASK_HIGHLIGHT else 0x00) or
      (if (it.isFollowUp) MASK_FOLLOWUP else 0x00) or
      (if (it.isEmoji) MASK_EMOJI else 0x00) or
      (if (it.content.flag.hasFlag(Message_Flag.Self)) MASK_SELF else 0x00)
  } ?: 0

  override fun getItemId(position: Int): Long {
    return getItem(position)?.content?.messageId?.id ?: 0L
  }

  private fun messageType(viewType: Int): Message_Type? =
    Message_Type.of(viewType and MASK_TYPE).enabledValues().firstOrNull()

  private fun hasHiglight(viewType: Int) = viewType and MASK_HIGHLIGHT != 0

  private fun isFollowUp(viewType: Int) = viewType and MASK_FOLLOWUP != 0

  private fun isEmoji(viewType: Int) = viewType and MASK_EMOJI != 0

  private fun isSelf(viewType: Int) = viewType and MASK_SELF != 0

  companion object {
    private const val SHIFT_HIGHLIGHT = 32 - 1
    private const val SHIFT_FOLLOWUP = SHIFT_HIGHLIGHT - 1
    private const val SHIFT_EMOJI = SHIFT_FOLLOWUP - 1
    private const val SHIFT_SELF = SHIFT_EMOJI - 1
    const val MASK_HIGHLIGHT = 0x01 shl SHIFT_HIGHLIGHT
    const val MASK_FOLLOWUP = 0x01 shl SHIFT_FOLLOWUP
    const val MASK_EMOJI = 0x01 shl SHIFT_EMOJI
    const val MASK_SELF = 0x01 shl SHIFT_SELF
    const val MASK_TYPE = 0xFFFFFF
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QuasselMessageViewHolder {
    val messageType = messageType(viewType)
    val hasHighlight = hasHiglight(viewType)
    val isFollowUp = isFollowUp(viewType)
    val isEmoji = isEmoji(viewType)
    val isSelf = isSelf(viewType)
    val viewHolder = QuasselMessageViewHolder(
      LayoutInflater.from(parent.context).inflate(
        messageRenderer.layout(messageType, hasHighlight, isFollowUp, isEmoji, isSelf),
        parent,
        false
      ),
      clickListener,
      longClickListener,
      doubleClickListener,
      senderIconClickListener,
      expansionListener,
      movementMethod
    )
    messageRenderer.init(viewHolder, messageType, hasHighlight, isFollowUp, isEmoji, isSelf)
    return viewHolder
  }

  operator fun get(position: Int) = if (position in 0 until itemCount) {
    getItem(position)
  } else {
    null
  }

  @SuppressLint("ClickableViewAccessibility")
  class QuasselMessageViewHolder(
    itemView: View,
    clickListener: ((FormattedMessage) -> Unit)? = null,
    longClickListener: ((FormattedMessage) -> Unit)? = null,
    doubleClickListener: ((MessageData) -> Unit)? = null,
    senderIconClickListener: ((MessageData) -> Unit)? = null,
    expansionListener: ((MessageData) -> Unit)? = null,
    movementMethod: BetterLinkMovementMethod
  ) : RecyclerView.ViewHolder(itemView) {
    val daychangeContainer: View? = itemView.findViewById(R.id.daychange_container)
    val daychange: TextView? = itemView.findViewById(R.id.daychange)
    val messageContainer: View? = itemView.findViewById(R.id.message_container)
    val timeLeft: TextView? = itemView.findViewById(R.id.time_left)
    val timeRight: TextView? = itemView.findViewById(R.id.time_right)
    val avatar: ImageView? = itemView.findViewById(R.id.avatar)
    val name: TextView? = itemView.findViewById(R.id.name)
    val realname: TextView? = itemView.findViewById(R.id.realname)
    val content: TextView? = itemView.findViewById(R.id.content)
    val combined: TextView? = itemView.findViewById(R.id.combined)
    val imagePreview: ImageView? = itemView.findViewById(R.id.image_preview)
    val imagePreviewToggle: TextView? = itemView.findViewById(R.id.image_preview_toggle)

    private var message: FormattedMessage? = null
    private var original: MessageData? = null

    /** Set on the head of a collapsible run: a tap expands/collapses instead of selecting */
    var overrideClick: (() -> Unit)? = null

    private val localClickListener = View.OnClickListener {
      overrideClick?.let { return@OnClickListener it() }
      message?.let {
        clickListener?.invoke(it)
      }
    }

    /** [withOwn]: keep this row's own event under the summary as a "›" line */
    fun showSummary(text: CharSequence, withOwn: Boolean) {
      for (view in listOf(combined, content)) {
        if (view == null) continue
        view.text = if (withOwn) android.text.SpannableStringBuilder(text).append("\n› ").append(view.text)
                    else text
      }
    }

    /** An event inside an unfolded run */
    fun indentEvent() {
      for (view in listOf(combined, content)) {
        if (view == null) continue
        view.text = android.text.SpannableStringBuilder("› ").append(view.text)
      }
    }

    /** Hide a row inside a collapsed run (no height, so the list closes up) */
    fun setCollapsedHidden(hidden: Boolean) {
      val params = itemView.layoutParams ?: return
      val height = if (hidden) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
      if (params.height != height || (itemView.visibility == View.GONE) != hidden) {
        params.height = height
        itemView.layoutParams = params
        itemView.visibility = if (hidden) View.GONE else View.VISIBLE
      }
    }

    private val localLongClickListener = View.OnLongClickListener {
      message?.let {
        longClickListener?.invoke(it)
      }
      true
    }

    private val localDoubleClickListener: () -> Unit = {
      original?.let {
        doubleClickListener?.invoke(it)
      }
    }

    private val localSenderIconClickListener = View.OnClickListener {
      original?.let {
        senderIconClickListener?.invoke(it)
      }
    }

    init {
      content?.movementMethod = movementMethod
      combined?.movementMethod = movementMethod

      messageContainer?.setOnClickListener(localClickListener)
      messageContainer?.setOnLongClickListener(localLongClickListener)
      messageContainer?.setOnTouchListener(DoubleClickHelper(itemView).apply {
        this.doubleClickListener = localDoubleClickListener
      })
      avatar?.setOnClickListener(localSenderIconClickListener)
    }

    fun bind(message: FormattedMessage, original: MessageData,
             hasDayChange: Boolean, messageSettings: MessageSettings) {
      this.message = message
      this.original = original

      timeLeft?.text = message.time
      timeRight?.text = message.time
      name?.text = message.name
      realname?.text = message.realName
      content?.text = message.content
      combined?.text = message.combined

      this.messageContainer?.isSelected = message.isSelected

      if (hasDayChange) daychange?.text = message.dayChange
      daychangeContainer?.visibleIf(hasDayChange)

      avatar?.loadAvatars(message.avatarUrls,
                          message.fallbackDrawable,
                          crop = !messageSettings.squareAvatars)

      // Image previews (off by default: loading them shows the image host your IP)
      imagePreview?.let { view ->
        val url = if (messageSettings.imagePreviews) MEDIA_LINK.find(original.content)?.value else null
        val isVideo = url != null && VIDEO_EXT.containsMatchIn(url.substringBefore('?'))
        if (url == null) {
          com.bumptech.glide.Glide.with(view).clear(view)
          view.visibility = View.GONE
          imagePreviewToggle?.visibility = View.GONE
        } else {
          val id = original.messageId.id
          // "[Hide image]" / "[Show image]" at the end of the message folds the preview;
          // videos start folded and play in the in-app viewer
          fun show() {
            val folded = if (isVideo) id !in unfoldedVideos else id in foldedPreviews
            for (text in listOf(content, combined)) {
              val base = if (text === content) message.content else message.combined
              if (text == null || base == null) continue
              val arrow = " " + text.context.getString(when {
                isVideo && folded -> R.string.label_show_video
                isVideo -> R.string.label_hide_video
                folded -> R.string.label_show_image
                else -> R.string.label_hide_image
              })
              text.text = android.text.SpannableStringBuilder(base).append(arrow).apply {
                setSpan(object : android.text.style.ClickableSpan() {
                  override fun onClick(widget: View) {
                    if (isVideo) { if (!unfoldedVideos.remove(id)) unfoldedVideos.add(id) }
                    else if (!foldedPreviews.remove(id)) foldedPreviews.add(id)
                    show()
                  }
                  override fun updateDrawState(ds: android.text.TextPaint) {
                    ds.isUnderlineText = false
                    ds.color = text.currentTextColor
                    ds.alpha = 170
                  }
                }, length - arrow.length, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
              }
            }
            view.visibility = if (folded) View.GONE else View.VISIBLE
            if (folded) com.bumptech.glide.Glide.with(view).clear(view)
            else if (isVideo) view.setImageResource(R.drawable.ic_play_video)
            else com.bumptech.glide.Glide.with(view).load(url).into(view)
          }
          imagePreviewToggle?.visibility = View.GONE
          show()
          view.setOnClickListener {
            when {
              !messageSettings.imagesInApp -> openInBrowser(it.context, url)
              isVideo -> showVideo(it.context, url)
              else -> showImage(it.context, url)
            }
          }
        }
      }
    }

    companion object {
      fun openInBrowser(context: android.content.Context, url: String) {
        runCatching {
          context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                                      android.net.Uri.parse(url)))
        }
      }

      /** Full-screen viewer inside the app: tap the image or Close to leave */
      fun showImage(context: android.content.Context, url: String) {
        val dialog = android.app.Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val density = context.resources.displayMetrics.density
        val root = android.widget.FrameLayout(context).apply { setBackgroundColor(0xF0000000.toInt()) }
        val image = ImageView(context).apply {
          scaleType = ImageView.ScaleType.FIT_CENTER
          setOnClickListener { dialog.dismiss() }
        }
        root.addView(image, android.widget.FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val bar = android.widget.LinearLayout(context).apply {
          orientation = android.widget.LinearLayout.HORIZONTAL
          setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (24 * density).toInt())
        }
        fun button(label: Int, action: () -> Unit) = android.widget.Button(context, null, android.R.attr.borderlessButtonStyle).apply {
          setText(label)
          setTextColor(0xFFFFFFFF.toInt())
          setOnClickListener { action() }
        }
        bar.addView(button(R.string.label_open_in_browser) { dialog.dismiss(); openInBrowser(context, url) })
        bar.addView(button(R.string.label_close) { dialog.dismiss() })
        root.addView(bar, android.widget.FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
          android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL))
        dialog.setContentView(root)
        com.bumptech.glide.Glide.with(context).load(url).into(image)
        dialog.show()
      }

      /** Previews folded by the user, videos unfolded by the user (kept while the app runs) */
      private val foldedPreviews = mutableSetOf<Long>()
      private val unfoldedVideos = mutableSetOf<Long>()
      private val VIDEO_EXT = Regex("\\.(?:mp4|webm|mov|m4v)$", RegexOption.IGNORE_CASE)

      /** Full-screen video player inside the app */
      fun showVideo(context: android.content.Context, url: String) {
        val dialog = android.app.Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = android.widget.FrameLayout(context).apply { setBackgroundColor(0xFF000000.toInt()) }
        val video = android.widget.VideoView(context)
        root.addView(video, android.widget.FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
          android.view.Gravity.CENTER))
        val controller = android.widget.MediaController(context).apply { setAnchorView(video) }
        video.setMediaController(controller)
        video.setVideoURI(android.net.Uri.parse(url))
        video.setOnPreparedListener { it.isLooping = false; video.start(); controller.show(3000) }
        video.setOnErrorListener { _, _, _ -> dialog.dismiss(); openInBrowser(context, url); true }
        dialog.setOnDismissListener { video.stopPlayback() }
        dialog.setContentView(root)
        dialog.show()
      }

      /** First http(s) link that ends in an image extension (query string allowed) */
      private val MEDIA_LINK = Regex("https?://\\S+?\\.(?:png|jpe?g|gif|webp|mp4|webm|mov|m4v)(?:\\?\\S*)?(?=\\s|$)",
                                     RegexOption.IGNORE_CASE)
    }
  }
}
