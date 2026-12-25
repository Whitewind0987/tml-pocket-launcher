package app.com.tmlpocket.feature.game

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import app.com.tmlpocket.R
import kotlin.math.roundToInt

/** Pass the launcher's localized context. The host positions and dismisses this view. */
internal class GameToolsPanel(
    context: Context,
    onClose: () -> Unit,
    onAction: (Action) -> Unit,
    hideSystemPointer: Boolean,
    onHideSystemPointerChanged: (Boolean) -> Unit,
) : LinearLayout(context) {
    enum class Action(internal val label: Int, internal val icon: Int) {
        CONTROLS(R.string.game_tools_edit_controls, R.drawable.game_tools_controls),
        INVENTORY(R.string.game_tools_edit_inventory, R.drawable.game_tools_inventory),
        HUD(R.string.game_tools_edit_hud, R.drawable.game_tools_hud),
        TITLE(R.string.game_tools_edit_title, R.drawable.game_tools_title),
        KEYBOARD(R.string.game_tools_keyboard, R.drawable.game_tools_keyboard),
        SHARE(R.string.game_tools_share, R.drawable.game_tools_share),
    }

    private companion object {
        val panelColor = 0xff192735.toInt()
        val outlineColor = 0xff8496a3.toInt()
        val tileColor = 0xff293b4b.toInt()
        val tileStrokeColor = 0xff435a6b.toInt()
        val textColor = 0xfff3f7fa.toInt()
        val hintColor = 0xffc1d1da.toInt()
    }

    init {
        orientation = VERTICAL
        setPadding(dp(10), 0, dp(10), dp(5))
        background = rounded(panelColor, 12, outlineColor)
        // Consume taps in the gutters before they can reach the game surface underneath.
        isClickable = true
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(R.string.game_tools, 16f).apply {
            setPadding(dp(3), 0, 0, 0)
            maxLines = 1
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        val close = object : FrameLayout(context) {
            override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
        }.apply {
            contentDescription = context.getString(R.string.close)
            isFocusable = true
            setOnClickListener { onClose() }
            background = ripple(rounded(0x00000000, 22))
            addView(icon(R.drawable.launcher_close).apply {
                setPadding(dp(3), dp(3), dp(3), dp(3))
                setColorFilter(textColor)
                background = rounded(0xff324558.toInt(), 12)
            }, FrameLayout.LayoutParams(dp(21), dp(21), Gravity.END or Gravity.CENTER_VERTICAL))
        }
        header.addView(close, LayoutParams(dp(48), MATCH_PARENT))
        addView(header, LayoutParams(MATCH_PARENT, dp(48)))

        for ((rowIndex, actions) in Action.values().toList().chunked(3).withIndex()) {
            val row = LinearLayout(context).apply { isBaselineAligned = false }
            for ((column, action) in actions.withIndex()) {
                row.addView(tile(action, onAction), LayoutParams(0, MATCH_PARENT, 1f).apply {
                    if (column != 0) marginStart = dp(4)
                })
            }
            addView(row, LayoutParams(MATCH_PARENT, 0, 1f).apply {
                if (rowIndex != 0) topMargin = dp(4)
            })
        }

        addView(Switch(context).apply {
            setText(R.string.game_tools_hide_system_mouse_pointer)
            textSize = 12f
            setTextColor(textColor)
            setPadding(dp(3), dp(2), dp(3), dp(2))
            minimumHeight = dp(40)
            isChecked = hideSystemPointer
            showText = false
            setOnCheckedChangeListener { _, checked -> onHideSystemPointerChanged(checked) }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })

        addView(View(context).apply { setBackgroundColor(tileStrokeColor) },
            LayoutParams(MATCH_PARENT, dp(0.6f).coerceAtLeast(1)).apply { topMargin = dp(6) })
        val footer = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(22)
            setPadding(dp(2), dp(2), dp(2), 0)
        }
        footer.addView(icon(R.drawable.launcher_arrow).apply {
            rotation = 180f
            setColorFilter(hintColor)
        }, LayoutParams(dp(15), dp(15)))
        footer.addView(label(R.string.game_tools_back_hint, 10f).apply {
            setTextColor(hintColor)
        }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        addView(footer, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun tile(action: Action, onAction: (Action) -> Unit): View {
        val tile = object : LinearLayout(context) {
            override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
        }.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = ripple(rounded(tileColor, 6, tileStrokeColor))
            setPadding(dp(2), 0, dp(2), 0)
            contentDescription = context.getString(action.label)
            isFocusable = true
            setOnClickListener { onAction(action) }
        }
        tile.addView(icon(action.icon), LayoutParams(dp(20), dp(20)))
        tile.addView(label(action.label, 11f).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
        return tile
    }

    private fun label(resource: Int, sizeSp: Float) = TextView(context).apply {
        setText(resource)
        textSize = sizeSp
        setTextColor(textColor)
        includeFontPadding = false
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun icon(resource: Int) = ImageView(context).apply {
        setImageResource(resource)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(0.7f).coerceAtLeast(1), stroke)
    }

    private fun ripple(shape: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(0x4487d8bd), shape, null)

    private fun dp(value: Int) = dp(value.toFloat())
    private fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // WRAP_CONTENT has a useful size even inside a full-screen FrameLayout. Explicit sizes
        // and tighter landscape bounds from the host still take precedence.
        val fontScale = resources.configuration.fontScale.coerceAtLeast(1f)
        val width = View.resolveSize(dp(288), widthMeasureSpec)
        val height = View.resolveSize(dp(240 + (fontScale - 1) * 72), heightMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }
}
