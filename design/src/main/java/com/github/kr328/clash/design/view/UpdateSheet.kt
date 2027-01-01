package com.github.kr328.clash.design.view

import android.animation.AnimatorInflater
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor

/** The update decision and install lifecycle stay in AppUpdater. Only public text is rendered. */
class UpdateSheet(
    context: Context,
    current: Long,
    latest: Long,
    published: String,
    size: String,
    entries: List<Change>,
    partial: Boolean,
    close: () -> Unit,
    download: () -> Unit,
    skip: () -> Unit,
) : DashboardSheet(context, context.getString(R.string.update_heading), close, headerGapDp = 6) {
    data class Change(val sequence: Long, val title: String)

    private val body = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        val accent = context.resolveThemedColor(R.attr.dashAccentInk)
        val inset = context.dp(16)
        val summary = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundResource(R.drawable.bg_dash_card_inner)
            setPadding(inset, context.dp(14), inset, context.dp(14))
            addView(context.widgetText(20, true).apply {
                textDirection = View.TEXT_DIRECTION_LTR
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                text = "Alpha $current  →  Alpha $latest"
                setTextColor(accent)
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(context.widgetText(14).apply {
                text = "$published   ·   $size"
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(4) })
        }
        body.addView(summary, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(context.widgetText(16, true).apply {
            setText(R.string.update_changes)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, line(18))
        if (entries.isEmpty() || partial) {
            body.addView(context.widgetText(14).apply {
                setText(if (entries.isEmpty()) R.string.update_no_notes else R.string.update_partial_notes)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, line(6))
        }
        entries.forEach { entry ->
            body.addView(context.widgetText(13, true).apply {
                text = "Alpha " + entry.sequence
                setTextColor(accent)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, line(12))
            body.addView(context.widgetText(15).apply {
                text = entry.title
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setTextColor(context.resolveThemedColor(R.attr.dashTextPrimary))
                setLineSpacing(context.dp(2).toFloat(), 1f)
            }, line(3))
        }
        body.setPadding(0, 0, 0, context.dp(12))
        addView(NestedScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(context.dp(12))
            addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))

        // On short landscape windows, reserve the viewport for scrolling instead of
        // using up all the space above the fold with a fixed, multi-line footer.
        val footer = if (resources.configuration.screenHeightDp < 420) body else this
        footer.addView(action(R.string.update_download_install, true, download),
            LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
        footer.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(action(R.string.update_later, false, close), LayoutParams(0, WRAP_CONTENT, 1f))
            addView(action(R.string.update_skip, false, skip), LayoutParams(0, WRAP_CONTENT, 1f))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(4) })
    }

    private fun line(top: Int) = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(8)
        marginEnd = context.dp(8)
    }

    private fun action(label: Int, primary: Boolean, click: () -> Unit) = Button(context).apply {
        isAllCaps = false
        setSingleLine(false)
        gravity = Gravity.CENTER
        textSize = if (primary) 16f else 14f
        setTypeface(typeface, if (primary) Typeface.BOLD else Typeface.NORMAL)
        minimumHeight = context.dp(48)
        setPadding(context.dp(8), context.dp(10), context.dp(8), context.dp(10))
        setText(label)
        setTextColor(context.resolveThemedColor(if (primary) R.attr.dashOnAccentColor else R.attr.dashTextSecondary))
        val shape = GradientDrawable().apply {
            cornerRadius = context.dp(24).toFloat()
            setColor(context.resolveThemedColor(R.attr.dashAccent))
        }
        backgroundTintList = null
        background = RippleDrawable(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.dash_press_overlay)),
            shape.takeIf { primary }, shape.takeUnless { primary })
        stateListAnimator = AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_scale)
        setOnClickListener { click() }
    }
}
