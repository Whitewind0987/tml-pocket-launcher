package app.com.tmlpocket.feature.game

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import app.com.tmlpocket.R
import app.com.tmlpocket.core.platform.AndroidBridge
import app.com.tmlpocket.core.platform.NativeCoreClr
import app.com.tmlpocket.feature.settings.LauncherSettings
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Only the ball and its open panel receive touches. The surrounding game stays interactive. */
internal class GameToolsOverlay(private val activity: GameHostActivity) : FrameLayout(activity) {
    private val strings = LauncherSettings(activity).localizedContext()
    private val preferences = activity.gameToolsPreferences
    private var horizontal = preferences.getFloat("x", 1f).coerceIn(0f, 1f)
    private var vertical = preferences.getFloat("y", .25f).coerceIn(0f, 1f)
    private var sharing = false
    private val control = ImageButton(context)
    private val panel = GameToolsPanel(
        strings, { closeMenu() }, ::runAction,
        activity.hideSystemMousePointer(), activity::setHideSystemMousePointer,
    )
    private val openPanel get() = panel.takeIf { it.visibility == VISIBLE }
    private val pointer = Path()
    private val pointerPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        visibility = GONE
        control.apply {
            contentDescription = strings.getString(R.string.game_tools)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xcf142137.toInt())
                setStroke(dp(1), 0x669bb7df)
            }
            val customIcon = app.com.tmlpocket.feature.settings.LauncherAppIcon.loadCustomBitmap(context)
            if (customIcon != null) {
                setImageBitmap(customIcon)
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                setPadding(dp(2), dp(2), dp(2), dp(2))
                clipToOutline = true
            } else {
                val preset = app.com.tmlpocket.feature.settings.LauncherAppIcon.readSavedPreset(context)
                setImageResource(app.com.tmlpocket.feature.settings.LauncherAppIcon.foregroundDrawableRes(preset))
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            visibility = GONE
            setOnClickListener { if (!closeMenu()) showTools() }
        }
        installDragGesture()
        addView(control, LayoutParams(dp(44), dp(44)))
        panel.visibility = GONE
        addView(panel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun showTools() {
        panel.visibility = VISIBLE
    }

    fun toggleVisibility() {
        closeMenu()
        control.visibility = if (control.visibility == VISIBLE) GONE else VISIBLE
    }

    fun closeMenu(): Boolean {
        val wasOpen = openPanel != null
        panel.visibility = GONE
        return wasOpen
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) closeMenu()
    }

    @SuppressLint("ClickableViewAccessibility") // Taps call performClick, which also supports accessibility actions.
    private fun installDragGesture() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var dragging = false
        control.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = view.left
                    originY = view.top
                    dragging = false
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (hypot(dx, dy) > slop) dragging = true
                    if (dragging) {
                        closeMenu()
                        horizontal = ((originX + dx - leftLimit) / travelX.coerceAtLeast(1)).coerceIn(0f, 1f)
                        vertical = ((originY + dy - topLimit) / travelY.coerceAtLeast(1)).coerceIn(0f, 1f)
                        requestLayout()
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (dragging) {
                            preferences.edit().putFloat("x", horizontal).putFloat("y", vertical).apply()
                        } else view.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> if (dragging) {
                    horizontal = preferences.getFloat("x", 1f)
                    vertical = preferences.getFloat("y", .25f)
                    requestLayout()
                }
            }
            true
        }
    }

    private val cutout
        get() = if (Build.VERSION.SDK_INT >= 28) rootWindowInsets?.displayCutout else null
    private val leftLimit get() = dp(6) + (cutout?.safeInsetLeft ?: 0)
    private val topLimit get() = dp(6) + (cutout?.safeInsetTop ?: 0)
    private val rightInset get() = dp(6) + (cutout?.safeInsetRight ?: 0)
    private val bottomInset get() = dp(6) + (cutout?.safeInsetBottom ?: 0)
    private val travelX get() = (width - rightInset - leftLimit - control.measuredWidth).coerceAtLeast(0)
    private val travelY get() = (height - bottomInset - topLimit - control.measuredHeight).coerceAtLeast(0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val panel = openPanel ?: return
        val availableWidth = (measuredWidth - leftLimit - rightInset).coerceAtLeast(1)
        val availableHeight = (measuredHeight - topLimit - bottomInset).coerceAtLeast(1)
        panel.measure(
            MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(availableHeight, MeasureSpec.AT_MOST),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (control.visibility != VISIBLE) return
        val x = leftLimit + (travelX * horizontal).roundToInt()
        val y = topLimit + (travelY * vertical).roundToInt()
        control.layout(x, y, x + control.measuredWidth, y + control.measuredHeight)
        val panel = openPanel ?: return
        val w = panel.measuredWidth
        val h = panel.measuredHeight
        val gap = dp(7)
        val rightLimit = width - rightInset
        val bottomLimit = height - bottomInset
        val roomLeft = x - leftLimit
        val roomRight = rightLimit - control.right
        val beside = maxOf(roomLeft, roomRight) >= w + gap
        val panelX = when {
            !beside -> x + (control.width - w) / 2
            roomLeft >= roomRight -> x - gap - w
            else -> control.right + gap
        }.coerceIn(leftLimit, (rightLimit - w).coerceAtLeast(leftLimit))
        val panelY = when {
            beside -> y - dp(3)
            bottomLimit - control.bottom >= y - topLimit -> control.bottom + gap
            else -> y - gap - h
        }.coerceIn(topLimit, (bottomLimit - h).coerceAtLeast(topLimit))
        panel.layout(panelX, panelY, panelX + w, panelY + h)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val panel = openPanel ?: return
        if (panel.height < dp(28)) return
        val direction = when {
            panel.right <= control.left -> 1
            panel.left >= control.right -> -1
            else -> return
        }
        val tipY = (control.top + control.height / 2).coerceIn(panel.top + dp(14), panel.bottom - dp(14)).toFloat()
        val edgeX = (if (direction == 1) panel.right else panel.left).toFloat() - direction * dp(1)
        pointer.reset()
        pointer.moveTo(edgeX, tipY - dp(5))
        pointer.lineTo(edgeX + direction * dp(6), tipY)
        pointer.lineTo(edgeX, tipY + dp(5))
        pointerPaint.color = 0xff192735.toInt()
        pointerPaint.style = Paint.Style.FILL
        canvas.drawPath(pointer, pointerPaint)
        pointerPaint.color = 0xff8496a3.toInt()
        pointerPaint.style = Paint.Style.STROKE
        pointerPaint.strokeWidth = dp(1).toFloat()
        canvas.drawPath(pointer, pointerPaint)
    }

    private fun runAction(action: GameToolsPanel.Action) {
        closeMenu()
        when (action) {
            GameToolsPanel.Action.CONTROLS -> editLayout(GameLayoutEditor.CONTROLS)
            GameToolsPanel.Action.INVENTORY -> editLayout(GameLayoutEditor.INVENTORY)
            GameToolsPanel.Action.HUD -> editLayout(GameLayoutEditor.HUD)
            GameToolsPanel.Action.TITLE -> editLayout(GameLayoutEditor.TITLE)
            GameToolsPanel.Action.KEYBOARD -> AndroidBridge.postKeyboardRequest()
            GameToolsPanel.Action.SHARE -> shareDiagnostics()
        }
    }

    private fun editLayout(editor: GameLayoutEditor) {
        if (!NativeCoreClr.nativeRequestControlEditor(editor.code, false)) {
            activity.showNotice(
                strings.getString(
                    if (editor == GameLayoutEditor.TITLE) R.string.game_tools_edit_title_unavailable
                    else R.string.game_tools_edit_controls_unavailable
                ),
                false,
            )
        }
    }

    private fun shareDiagnostics() {
        if (sharing) return
        sharing = true
        activity.showNotice(strings.getString(R.string.game_tools_preparing), false)
        kotlin.concurrent.thread(name = "game-diagnostics") {
            val archive = runCatching { GameCrashReports.shareRun(activity.applicationContext) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                sharing = false
                archive
                    .mapCatching {
                        activity.startActivity(
                            GameCrashReports.shareIntent(it, strings.getString(R.string.share))
                        )
                    }
                    .onFailure {
                        android.util.Log.e("tMLPocketLauncher", "Game diagnostics export failed", it)
                        activity.showNotice(strings.getString(R.string.game_tools_share_failed), true)
                    }
            }
        }
    }
}
