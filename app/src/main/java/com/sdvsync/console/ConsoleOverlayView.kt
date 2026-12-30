package com.sdvsync.console

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.text.InputFilter
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.*
import android.annotation.SuppressLint
import com.sdvsync.ui.screens.LogLevel
import com.sdvsync.ui.screens.logLevel
import kotlin.math.abs
import androidx.compose.ui.graphics.toArgb
import com.sdvsync.ui.theme.CinderboxPalette
import com.sdvsync.ui.theme.cinderboxColorScheme

/** Native overlay uses the IME only during explicit command entry. */
@SuppressLint("AppCompatCustomView") // Standalone WindowManager overlay uses platform widgets.
internal class ConsoleOverlayView(
    context: Context, initialOpacity: Int,
    private val onOpacity: (Int) -> Unit,
    private val onPause: (Boolean) -> Unit,
    private val onMinimize: () -> Unit,
    private val onClose: () -> Unit,
    private val onMove: (Int, Int, Boolean) -> Unit,
    private val onResize: (Int, Int, Boolean) -> Unit,
    private val onCommandFocus: (Boolean) -> Unit = {},
    private val onCommand: (String) -> Boolean = { false }
) : FrameLayout(context) {
    private val palette = CinderboxPalette(cinderboxColorScheme(context))
    private val ink = palette.Ink.toArgb()
    private val muted = palette.Muted.toArgb()
    private val accent = palette.Forest.toArgb()
    private val panelColor = palette.Background.toArgb()
    private var opacity = initialOpacity.coerceIn(35, 100)
    private var minimized = false
    private var follow = true
    private var lastState = LiveConsoleState()
    private var shownSession: String? = null
    private var shownLines: List<String> = emptyList()
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val bubble = button("terminal", "Restore floating console", onMinimize)
    private val status = label("", 11f, muted)
    private val list = ListView(context).apply {
        divider = null
        dividerHeight = 0
        cacheColorHint = Color.TRANSPARENT
        isVerticalScrollBarEnabled = true
        setPadding(dp(9), 0, dp(9), 0)
    }
    private val rows = LineAdapter()
    private val commandFeedback = label("", 11f, muted)
    private val commandRow = horizontal()
    // This standalone WindowManager overlay intentionally uses platform widgets;
    // its context is not an AppCompat-themed Activity.
    private val commandInput = object : AutoCompleteTextView(context) {
        override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                finishCommandInput(); return true
            }
            return super.onKeyPreIme(keyCode, event)
        }
    }.apply {
        setSingleLine(true); setTextColor(ink); setHintTextColor(muted); hint = "SMAPI command"
        textSize = 13f; filters = arrayOf(InputFilter.LengthFilter(1024)); threshold = 1
        imeOptions = EditorInfo.IME_ACTION_SEND
        isFocusableInTouchMode = false
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP && isEnabled) {
                onCommandFocus(true); isFocusableInTouchMode = true; requestFocus()
                post { (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) }
            }
            false
        }
        setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_SEND) { submitCommand(); true } else false }
    }
    private val sendCommand = Button(context).apply {
        text = "Send"; textSize = 11f
        backgroundTintList = ColorStateList.valueOf(palette.Mint.toArgb())
        setTextColor(palette.OnMint.toArgb())
        setOnClickListener { submitCommand() }
    }
    private var completion = emptyList<String>()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { finishCommandInput(); return false }
        return super.dispatchTouchEvent(event)
    }

    private fun submitCommand() {
        if (onCommand(commandInput.text.toString())) { commandInput.setText(""); finishCommandInput() }
    }
    fun finishCommandInput() {
        if (commandInput.isFocusableInTouchMode) {
            commandInput.dismissDropDown()
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(commandInput.windowToken, 0)
            commandInput.clearFocus(); commandInput.isFocusableInTouchMode = false; onCommandFocus(false)
        }
    }
    fun renderCommands(state: CommandBridgeState) {
        commandRow.visibility = if (state.enabled) VISIBLE else GONE
        commandFeedback.visibility = if (state.enabled) VISIBLE else GONE
        val diagnostic = state.diagnostics
        commandFeedback.text = when {
            !state.connected -> "Waiting for bridge · see Companion diagnostics"
            diagnostic != null && !diagnostic.allowsCommands -> diagnostic.queueMessage
            else -> state.feedback
        }
        val ready = state.enabled && state.connected && state.ready && !state.busy
        if (!ready) finishCommandInput()
        commandInput.isEnabled = ready; sendCommand.isEnabled = ready
        val next = (state.history + state.suggestions.map { it.name }).distinct()
        if (next != completion) {
            completion = next
            commandInput.setDropDownBackgroundDrawable(GradientDrawable().apply { setColor(palette.Paper.toArgb()) })
            commandInput.setAdapter(object : ArrayAdapter<String>(context, android.R.layout.simple_dropdown_item_1line, next) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    super.getView(position, convertView, parent).also { (it as? TextView)?.setTextColor(ink) }
            })
        }
    }
    private val followButton = button("follow", "Stop following latest log") {
        setFollow(!follow)
        if (follow) scrollLatest()
    }
    private val opacityLabel = label("", 11f, muted)
    private val pauseButton = button("pause", "Pause live console") {
        onPause(lastState.status != ConsoleStatus.PAUSED)
    }

    init {
        clipToOutline = true
        refreshBackground()
        addView(column, LayoutParams(-1, -1))
        addView(bubble, LayoutParams(-1, -1))
        bubble.visibility = GONE
        drag(bubble, onMove, tap = onMinimize)

        val header = horizontal()
        val title = label("SMAPI", 14f, ink).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, 0, 0)
            contentDescription = "SMAPI console. Drag to move."
        }
        header.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
        drag(title, onMove)
        header.addView(pauseButton, square())
        header.addView(button("minimize", "Minimize console", onMinimize), square())
        header.addView(button("close", "Close console", onClose), square())
        column.addView(header, LinearLayout.LayoutParams(-1, dp(44)))

        status.setPadding(dp(10), 0, dp(10), dp(3))
        status.maxLines = 2
        column.addView(status, LinearLayout.LayoutParams(-1, -2))
        list.adapter = rows
        list.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_MOVE && follow) setFollow(false)
            false
        }
        column.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        commandRow.addView(commandInput, LinearLayout.LayoutParams(0, -1, 1f))
        commandRow.addView(sendCommand, LinearLayout.LayoutParams(-2, -1))
        column.addView(commandFeedback, LinearLayout.LayoutParams(-1, -2))
        column.addView(commandRow, LinearLayout.LayoutParams(-1, dp(44)))
        renderCommands(CommandBridgeState())
        val footer = horizontal()
        footer.addView(followButton, square())
        val opacityColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        opacityLabel.text = "Opacity $opacity%"
        opacityLabel.gravity = Gravity.CENTER
        opacityColumn.addView(opacityLabel, LinearLayout.LayoutParams(-1, -2))
        opacityColumn.addView(SeekBar(context).apply {
            max = 65; progress = opacity - 35
            contentDescription = "Console background opacity"
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    opacity = value + 35
                    opacityLabel.text = "Opacity $opacity%"
                    refreshBackground()
                    onOpacity(opacity)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) { onOpacity(opacity) }
            })
        }, LinearLayout.LayoutParams(-1, dp(28)))
        footer.addView(opacityColumn, LinearLayout.LayoutParams(0, -1, 1f))
        val resizeHandle = button("resize", "Drag to resize console") {}
        drag(resizeHandle, onResize, tap = {})
        footer.addView(resizeHandle, square())
        column.addView(footer, LinearLayout.LayoutParams(-1, dp(48)))
        setFollow(true)
        render(lastState)
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun square() = LinearLayout.LayoutParams(dp(48), -1)
    private fun horizontal() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    }
    private fun label(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); includeFontPadding = false
    }

    private fun button(icon: String, title: String, click: () -> Unit) = ImageButton(context).apply {
        setImageDrawable(ConsoleIcon(icon, ink))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = RippleDrawable(ColorStateList.valueOf(0x30ffffff), null,
            GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat() })
        contentDescription = title
        tooltipText = title
        setOnClickListener { click() }
    }

    private fun refreshBackground() {
        background = GradientDrawable().apply {
            cornerRadius = dp(if (minimized) 28 else 13).toFloat()
            // Transparency applies to the surface, preserving readable text and controls.
            setColor(Color.argb(if (minimized) 235 else opacity * 255 / 100, Color.red(panelColor), Color.green(panelColor), Color.blue(panelColor)))
        }
    }

    fun setMinimized(value: Boolean) {
        if (value) finishCommandInput()
        minimized = value
        column.visibility = if (value) GONE else VISIBLE
        bubble.visibility = if (value) VISIBLE else GONE
        refreshBackground()
        if (!value) render(lastState)
    }

    private fun setFollow(enabled: Boolean) {
        follow = enabled
        followButton.setImageDrawable(ConsoleIcon("follow", if (enabled) accent else muted))
        val title = if (enabled) "Stop following latest log" else "Follow latest log"
        followButton.contentDescription = title
        followButton.tooltipText = title
        followButton.isSelected = enabled
    }

    private fun scrollLatest() {
        if (rows.count > 0) list.setSelection(rows.count - 1)
    }

    fun render(state: LiveConsoleState) {
        lastState = state
        if (minimized) return
        status.text = when (state.status) {
            ConsoleStatus.WATCHING -> "${if (state.mode == ConsoleMode.DOCUMENT) "Selected document" else state.kind.filename} · ${state.provider ?: "Log"}"
            ConsoleStatus.PAUSED -> "Paused"
            ConsoleStatus.NO_LOG -> if (state.current == null) "Waiting for readable SMAPI log" else "Log unavailable · last output"
            else -> "Discovering SMAPI logs…"
        } + if ((state.current?.gaps ?: 0) > 0 || state.current?.trimmed == true) " · Earlier output omitted" else ""
        val paused = state.status == ConsoleStatus.PAUSED
        pauseButton.setImageDrawable(ConsoleIcon(if (paused) "play" else "pause", ink))
        val pauseLabel = if (paused) "Resume live console" else "Pause live console"
        pauseButton.contentDescription = pauseLabel
        pauseButton.tooltipText = pauseLabel
        val lines = state.current?.lines.orEmpty()
        val id = state.current?.id
        if (id == shownSession && lines == shownLines) return
        val sameSession = id == shownSession
        val position = list.firstVisiblePosition
        val top = list.getChildAt(0)?.top ?: 0
        val anchor = shownLines.getOrNull(position)
        shownSession = id; shownLines = lines
        var severity: LogLevel? = null
        rows.replace(lines.map { line ->
            logLevel(line)?.let { severity = it }
            line to severity
        })
        if (follow) scrollLatest()
        else if (sameSession && lines.isNotEmpty()) {
            // Preserve the visible line where possible, even after history trimming.
            val index = if (lines.getOrNull(position) == anchor) position else
                anchor?.let { lines.indexOf(it) }?.takeIf { it >= 0 } ?: position.coerceIn(0, lines.lastIndex)
            list.setSelectionFromTop(index, top)
        } else list.setSelection(0)
    }

    /** Use incremental raw motion (unaffected by the moving window); threshold retains taps/long press. */
    private fun drag(view: View, action: (Int, Int, Boolean) -> Unit, tap: (() -> Unit)? = null) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0f; var startY = 0f
        var lastX = 0f; var lastY = 0f
        var moving = false
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX; startY = e.rawY; lastX = startX; lastY = startY
                    moving = false
                    // Let the native button handle a tap or long-press tooltip.
                    if (tap == null) true else false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moving && (abs(e.rawX - startX) > slop || abs(e.rawY - startY) > slop)) {
                        moving = true; v.cancelLongPress(); v.isPressed = false
                    }
                    if (moving) {
                        val dx = (e.rawX - lastX).toInt(); val dy = (e.rawY - lastY).toInt()
                        lastX += dx; lastY += dy
                        action(dx, dy, false)
                    }
                    moving || tap == null
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moving) action(0, 0, true)
                    val handled = moving || tap == null
                    moving = false
                    handled
                }
                else -> moving || tap == null
            }
        }
    }

    private inner class LineAdapter : BaseAdapter() {
        private var data: List<Pair<String, LogLevel?>> = emptyList()
        fun replace(next: List<Pair<String, LogLevel?>>) { data = next; notifyDataSetChanged() }
        override fun getCount() = data.size
        override fun getItem(position: Int) = data[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun isEnabled(position: Int) = false
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? TextView ?: label("", 11f, ink).apply {
                typeface = Typeface.MONOSPACE; setPadding(0, dp(2), 0, dp(2))
            }
            val (line, severity) = getItem(position)
            row.text = line
            row.setTextColor(when (severity) {
                LogLevel.ERROR -> palette.Danger.toArgb()
                LogLevel.WARN -> palette.Warn.toArgb()
                LogLevel.DEBUG, LogLevel.TRACE -> muted
                else -> ink
            })
            return row
        }
    }
}

/** Small consistent line icons, no bitmap assets or decorative borders. */
private class ConsoleIcon(private val kind: String, color: Int) : Drawable() {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; strokeWidth = 1.8f; style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        val side = minOf(bounds.width(), bounds.height()) / 24f
        canvas.save()
        canvas.translate(bounds.exactCenterX() - 12 * side, bounds.exactCenterY() - 12 * side)
        canvas.scale(side, side)
        fun line(x: Float, y: Float, a: Float, b: Float) = canvas.drawLine(x, y, a, b, pen)
        when (kind) {
            "terminal" -> { line(5f, 6f, 11f, 12f); line(11f, 12f, 5f, 18f); line(13f, 18f, 20f, 18f) }
            "pause" -> { line(9f, 5f, 9f, 19f); line(15f, 5f, 15f, 19f) }
            "play" -> { line(8f, 5f, 19f, 12f); line(19f, 12f, 8f, 19f); line(8f, 19f, 8f, 5f) }
            "minimize" -> line(5f, 15f, 19f, 15f)
            "close" -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            "follow" -> { line(12f, 4f, 12f, 16f); line(7f, 11f, 12f, 16f); line(17f, 11f, 12f, 16f); line(5f, 20f, 19f, 20f) }
            "resize" -> { line(5f, 19f, 19f, 5f); line(12f, 19f, 19f, 12f); line(19f, 19f, 19.1f, 19f) }
        }
        canvas.restore()
    }
    override fun getIntrinsicWidth() = 24
    override fun getIntrinsicHeight() = 24
    override fun setAlpha(alpha: Int) { pen.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { pen.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
