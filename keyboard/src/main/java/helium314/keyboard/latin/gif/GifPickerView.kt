// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.gif

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.dpToPx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GIFs, stickers, memes and emojis from KLIPY. While looking around, the pictures take the place of the keys.
 * While searching, the keys are back and the results are one row above them.
 */
class GifPickerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {
    var targetProvider: (() -> Pair<InputConnection?, EditorInfo?>)? = null
    var sessionProvider: (() -> Long)? = null
    var onCloseRequested: (() -> Unit)? = null
    /** Shows or hides the keys below. */
    var onKeysWanted: ((Boolean) -> Unit)? = null
    /** All the room of the keyboard, for looking around. */
    var fullHeight = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var opened = false
    private var searching = false
    /** null is what was sent last */
    private var kind: GifKind? = GifKind.GIF

    private val query = StringBuilder()
    private var cursor = 0
    private var loading: Job? = null
    private var sending: Job? = null
    private var page = 0
    private var hasNext = false

    private val colors get() = Settings.getValues().mColors
    private val ink get() = colors.get(ColorType.KEY_TEXT)
    private val muted get() = colors.get(ColorType.KEY_HINT_TEXT)

    private var searchText: TextView? = null
    private var caret: View? = null
    private var clear: View? = null
    private var tabs: LinearLayout? = null
    private var list: RecyclerView? = null
    private var status: LinearLayout? = null
    private val adapter = Tiles()

    init {
        orientation = VERTICAL
        isClickable = true
    }

    fun open() {
        if (opened) return
        opened = true
        kind = GifKind.GIF
        query.clear()
        cursor = 0
        build()
        browse()
        reload()
        val duration = Settings.getAnimationDuration(140)
        if (duration > 0L) {
            alpha = 0f
            animate().alpha(1f).setDuration(duration).withLayer().start()
        }
    }

    fun close() {
        if (!opened) return
        opened = false
        animate().cancel()
        alpha = 1f
        scope.coroutineContext.cancelChildren()
        list?.adapter = null // stops all pictures
        adapter.show(emptyList())
        removeAllViews()
        onKeysWanted?.invoke(true)
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch { Klipy.clean(app) }
    }

    override fun onDetachedFromWindow() {
        close()
        super.onDetachedFromWindow()
    }

    // ---- parts ----

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        removeAllViews()
        setBackgroundColor(colors.get(ColorType.MAIN_BACKGROUND))

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(icon(R.drawable.ic_arrow_back, R.string.action_back) { onCloseRequested?.invoke() }, LayoutParams(44.dp, 44.dp))
        val text = label("", 16f, ink).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            hint = "Search KLIPY" // the words KLIPY asks for
            setHintTextColor(muted)
            setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (searching && query.isNotEmpty()) cursor = getOffsetForPosition(event.x, event.y).coerceIn(0, query.length)
                    search()
                    view.performClick()
                }
                true
            }
        }
        val line = View(context).apply { setBackgroundColor(colors.get(ColorType.ACTION_KEY_BACKGROUND)) }
        val field = FrameLayout(context)
        field.addView(text, FrameLayout.LayoutParams(MATCH, MATCH))
        field.addView(line, FrameLayout.LayoutParams(2.dp, 20.dp, Gravity.CENTER_VERTICAL))
        val erase = icon(R.drawable.ic_close_rounded, R.string.gif_search_clear) {
            query.clear()
            cursor = 0
            reload()
        }
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = pill(colors.get(ColorType.KEY_BACKGROUND))
            setPadding(14.dp, 0, 2.dp, 0)
        }
        bar.addView(ImageView(context).apply {
            setImageResource(R.drawable.sym_keyboard_search_rounded)
            setColorFilter(muted)
        }, LayoutParams(20.dp, 20.dp).apply { marginEnd = 10.dp })
        bar.addView(field, LayoutParams(0, MATCH, 1f))
        bar.addView(erase, LayoutParams(40.dp, 40.dp))
        header.addView(bar, LayoutParams(0, 40.dp, 1f).apply { marginEnd = 8.dp })
        addView(header, LayoutParams(MATCH, 48.dp))

        val pictures = RecyclerView(context).apply {
            setHasFixedSize(true)
            itemAnimator = null
            clipToPadding = false
            setPadding(5.dp, 0, 5.dp, 0)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if ((dx > 0 || dy > 0) && nearEnd()) more()
                }
            })
        }
        val message = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(24.dp, 0, 24.dp, 0)
        }
        val content = FrameLayout(context)
        content.addView(pictures, FrameLayout.LayoutParams(MATCH, MATCH))
        content.addView(message, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(content, LayoutParams(MATCH, 0, 1f))

        val bottom = LinearLayout(context).apply { setPadding(6.dp, 4.dp, 6.dp, 6.dp) }
        addView(bottom, LayoutParams(MATCH, 46.dp))

        searchText = text
        caret = line
        clear = erase
        list = pictures
        status = message
        tabs = bottom
        showTabs()
        showQuery()
    }

    private fun showTabs() {
        val row = tabs ?: return
        row.removeAllViews()
        val names = listOf(
            null to R.string.gif_category_recent, GifKind.GIF to R.string.gif_category_gifs, GifKind.STICKER to R.string.gif_category_stickers,
            GifKind.MEME to R.string.gif_category_memes, GifKind.EMOJI to R.string.gif_category_emojis
        )
        for ((tab, name) in names) {
            val on = tab == kind
            val content = if (on) colors.get(ColorType.ACTION_KEY_ICON) else ink
            row.addView(label(context.getString(name), 13f, content).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                isSelected = on
                background = pressable(pill(if (on) colors.get(ColorType.ACTION_KEY_BACKGROUND) else Color.TRANSPARENT))
                onTap {
                    kind = tab
                    showTabs()
                    reload()
                }
            }, LayoutParams(0, MATCH, 1f))
        }
    }

    /** The pictures fill the keyboard. */
    private fun browse() {
        searching = false
        onKeysWanted?.invoke(false)
        tabs?.visibility = VISIBLE
        layoutParams = layoutParams.apply { height = fullHeight }
        val columns = (resources.displayMetrics.widthPixels / 125.dp).coerceAtLeast(2)
        list?.layoutManager = StaggeredGridLayoutManager(columns, RecyclerView.VERTICAL)
        list?.adapter = adapter
        showQuery()
    }

    /** The keys are back, with one row of pictures above them. */
    private fun search() {
        if (!searching) {
            searching = true
            if (kind == null) {
                kind = GifKind.GIF
                showTabs()
                reload()
            }
            tabs?.visibility = GONE
            layoutParams = layoutParams.apply { height = 48.dp + 104.dp }
            list?.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            list?.adapter = adapter
            onKeysWanted?.invoke(true)
        }
        showQuery()
    }

    private fun showQuery(selected: IntRange? = null) {
        val text = searchText ?: return
        text.text = if (selected == null) query.toString() else SpannableString(query).apply {
            setSpan(BackgroundColorSpan(ColorUtils.setAlphaComponent(ink, 0x50)), selected.first, selected.last, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        clear?.visibility = if (query.isEmpty()) GONE else VISIBLE
        caret?.visibility = if (searching && selected == null) VISIBLE else GONE
        val before = text.paint.measureText(query, 0, cursor)
        text.post { caret?.translationX = before.coerceIn(0f, (text.width - 2.dp).coerceAtLeast(0).toFloat()) }
    }

    // ---- typing, sent here by the keyboard while this is open ----

    fun onHostKey(code: Int): Boolean {
        when {
            code == KeyCode.DELETE -> {
                if (cursor == 0) return true
                val start = query.offsetByCodePoints(cursor, -1)
                query.delete(start, cursor)
                cursor = start
            }
            code == Constants.CODE_ENTER -> {
                browse()
                return true
            }
            code == KeyCode.ARROW_LEFT -> return onMoveCursor(-1)
            code == KeyCode.ARROW_RIGHT -> return onMoveCursor(1)
            code >= Constants.CODE_SPACE -> return onHostText(String(Character.toChars(code)))
            else -> return false
        }
        reload(typing = true)
        return true
    }

    fun onHostText(text: String): Boolean {
        search()
        if (query.length + text.length <= MAX_QUERY) {
            query.insert(cursor, text)
            cursor += text.length
            reload(typing = true)
        }
        return true
    }

    private fun moved(from: Int, steps: Int): Int {
        val count = steps.coerceIn(-query.codePointCount(0, from), query.codePointCount(from, query.length))
        return query.offsetByCodePoints(from, count)
    }

    fun onMoveCursor(steps: Int): Boolean {
        val to = moved(cursor, steps)
        if (to == cursor) return false
        cursor = to
        showQuery()
        return true
    }

    private var deleteTo = -1

    /** Sliding from the delete key marks what goes when the finger lifts. */
    fun onMoveDeletePointer(stepsX: Int, stepsY: Int) {
        if (query.isEmpty()) return
        if (deleteTo < 0) deleteTo = cursor
        deleteTo = if (stepsY < 0) 0 else if (stepsY > 0) cursor else moved(deleteTo, stepsX)
        showQuery(minOf(cursor, deleteTo)..maxOf(cursor, deleteTo))
    }

    fun onUpWithDeletePointerActive() {
        if (deleteTo < 0) return
        val start = minOf(cursor, deleteTo)
        val end = maxOf(cursor, deleteTo)
        deleteTo = -1
        query.delete(start, end)
        cursor = start
        if (start < end) reload(typing = true) else showQuery()
    }

    // ---- loading ----

    private fun reload(typing: Boolean = false) {
        showQuery()
        loading?.cancel()
        page = 0
        hasNext = false
        val words = query.toString().trim()
        if (typing && words.length == 1) return // too little to search for
        val chosen = kind
        if (chosen == null) {
            val recents = GifRecentManager.getRecents(context).filter { it.title.contains(words, ignoreCase = true) }
            adapter.show(recents)
            if (recents.isNotEmpty()) say(null) else say(if (words.isEmpty()) R.string.gif_no_recent_items else R.string.gif_no_results)
            return
        }
        loading = scope.launch {
            if (typing) delay(TYPING_PAUSE)
            if (!typing) {
                adapter.show(emptyList())
                say(null)
            }
            load(chosen, words)
        }
    }

    private suspend fun load(chosen: GifKind, words: String) {
        val answer = try {
            Klipy.load(context, chosen, words, page + 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (page == 0) {
                adapter.show(emptyList())
                say(if ((e as? GifException)?.busy == true) R.string.gif_error_busy else R.string.gif_error_offline, retry = true)
            }
            return
        }
        page++
        hasNext = answer.hasNext
        if (page == 1) {
            adapter.show(answer.gifs)
            list?.scrollToPosition(0)
            if (answer.gifs.isEmpty()) say(R.string.gif_no_results) else say(null)
        } else adapter.add(answer.gifs)
    }

    private fun nearEnd(): Boolean {
        val last = when (val manager = list?.layoutManager) {
            is LinearLayoutManager -> manager.findLastVisibleItemPosition()
            is StaggeredGridLayoutManager -> manager.findLastVisibleItemPositions(null).max()
            else -> return false
        }
        return last >= adapter.itemCount - 8
    }

    private fun more() {
        val chosen = kind ?: return
        if (!hasNext || loading?.isActive == true) return
        loading = scope.launch { load(chosen, query.toString().trim()) }
    }

    private fun say(text: Int?, retry: Boolean = false) {
        val box = status ?: return
        box.removeAllViews()
        box.visibility = if (text == null) GONE else VISIBLE
        if (text == null) return
        box.addView(label(context.getString(text), 15f, muted).apply { gravity = Gravity.CENTER })
        if (retry) box.addView(label(context.getString(R.string.gif_retry), 15f, colors.get(ColorType.ACTION_KEY_ICON)).apply {
            gravity = Gravity.CENTER
            background = pressable(pill(colors.get(ColorType.ACTION_KEY_BACKGROUND)))
            setPadding(20.dp, 0, 20.dp, 0)
            onTap { reload() }
        }, LayoutParams(WRAP, 36.dp).apply { topMargin = 10.dp })
    }

    // ---- sending ----

    private fun send(gif: Gif, tile: View) {
        if (sending?.isActive == true) return
        val (connection, editor) = targetProvider?.invoke() ?: return
        if (connection == null || editor == null) return
        val session = sessionProvider?.invoke()
        sending = scope.launch {
            tile.alpha = 0.4f
            try {
                val file = Klipy.file(context, gif.toSend(GifInserter.formats(editor, gif.kind)) ?: return@launch)
                if (sessionProvider?.invoke() != session) return@launch // another field meanwhile
                if (GifInserter.commit(context, file, connection, editor, gif.kind)) GifRecentManager.addRecent(context, gif)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                GifInserter.toast(context, R.string.gif_error_offline)
            } finally {
                tile.alpha = 1f
            }
        }
    }

    // ---- pictures ----

    private inner class Tiles : RecyclerView.Adapter<Tile>() {
        private val gifs = ArrayList<Gif>()

        @SuppressLint("NotifyDataSetChanged")
        fun show(new: List<Gif>) {
            gifs.clear()
            gifs.addAll(new)
            notifyDataSetChanged()
        }

        fun add(new: List<Gif>) {
            val known = gifs.mapTo(HashSet()) { it.id }
            val added = new.filter { it.id !in known }
            gifs.addAll(added)
            notifyItemRangeInserted(gifs.size - added.size, added.size)
        }

        override fun getItemCount() = gifs.size

        override fun getItemViewType(position: Int) = if (searching) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Tile(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, 10f.dp)
            }
            setBackgroundColor(colors.get(ColorType.KEY_BACKGROUND))
        })

        override fun onBindViewHolder(holder: Tile, position: Int) = holder.bind(gifs[position])
        override fun onViewAttachedToWindow(holder: Tile) = holder.play()
        override fun onViewDetachedFromWindow(holder: Tile) = holder.stop()
        override fun onViewRecycled(holder: Tile) = holder.clear()
    }

    /** Only the pictures on screen move, the others cost nothing. */
    private inner class Tile(private val image: ImageView) : RecyclerView.ViewHolder(image) {
        private var gif: Gif? = null
        private var job: Job? = null

        fun bind(new: Gif) {
            clear()
            gif = new
            val ratio = (new.width.toFloat() / new.height).coerceIn(0.5f, 2.2f)
            val row = list?.layoutManager is LinearLayoutManager
            val size = if (row) RecyclerView.LayoutParams((98.dp * ratio).toInt(), 98.dp) else {
                val manager = list?.layoutManager as? StaggeredGridLayoutManager
                val width = ((list?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - 10.dp) / (manager?.spanCount ?: 3)
                StaggeredGridLayoutManager.LayoutParams(MATCH, ((width - 6.dp) / ratio).toInt())
            }
            image.layoutParams = size.apply { setMargins(3.dp, 3.dp, 3.dp, 3.dp) }
            image.contentDescription = new.title
            image.onTap { send(new, image) }
            if (image.isAttachedToWindow) play()
        }

        fun play() {
            val shown = gif ?: return
            (image.drawable as? AnimatedImageDrawable)?.let { return it.start() }
            if (image.drawable != null || job?.isActive == true) return
            job = scope.launch {
                val picture = try {
                    val file = Klipy.file(context, shown.preview)
                    withContext(Dispatchers.IO) { ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@launch // the tile stays empty
                }
                show(picture)
            }
        }

        private fun show(picture: Drawable) {
            image.setImageDrawable(picture)
            image.setBackgroundColor(Color.TRANSPARENT)
            (picture as? AnimatedImageDrawable)?.start()
            val duration = Settings.getAnimationDuration(120)
            if (duration > 0L) picture.alpha = 0
            if (duration > 0L) android.animation.ObjectAnimator.ofInt(picture, "alpha", 0, 255).setDuration(duration).start()
        }

        fun stop() {
            job?.cancel()
            (image.drawable as? AnimatedImageDrawable)?.stop()
        }

        fun clear() {
            stop()
            gif = null
            image.setImageDrawable(null)
            image.setBackgroundColor(colors.get(ColorType.KEY_BACKGROUND))
        }
    }

    // ---- looks ----

    private fun label(text: String, size: Float, color: Int) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        Settings.getInstance().customTypeface?.let { typeface = it }
    }

    private fun icon(picture: Int, description: Int, action: () -> Unit) = ImageView(context).apply {
        setImageResource(picture)
        setColorFilter(ink)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(9.dp, 9.dp, 9.dp, 9.dp)
        contentDescription = context.getString(description)
        background = pressable(pill(Color.TRANSPARENT))
        onTap(action)
    }

    private fun View.onTap(action: () -> Unit) {
        isHapticFeedbackEnabled = false
        isSoundEffectsEnabled = false
        setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            action()
        }
    }

    private fun pill(color: Int) = GradientDrawable().apply {
        cornerRadius = 100f.dp
        setColor(color)
    }

    private fun pressable(shape: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 0x30)), shape, pill(Color.WHITE))

    private val Int.dp get() = dpToPx(resources)
    private val Float.dp get() = this * resources.displayMetrics.density

    private companion object {
        const val MATCH = LayoutParams.MATCH_PARENT
        const val WRAP = LayoutParams.WRAP_CONTENT
        const val MAX_QUERY = 60
        const val TYPING_PAUSE = 650L // each search counts against the hour's limit
    }
}
