package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.elapsedIntervalString
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.toBytesString
import com.github.kr328.clash.design.util.toString
import com.github.kr328.clash.service.model.Profile
import java.text.DateFormat
import java.util.Date
import kotlin.math.ceil

internal fun Context.profileColumns(width: Int): Int {
    val minWidth = dp(300) * resources.configuration.fontScale.coerceAtLeast(1f)
    return (width / (minWidth + dp(12))).toInt().coerceIn(1, 3)
}

/** Never bind the subscription URL, credentials or local path to a view. */
class ProfileCard @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    companion object {
        private val TITLE_TYPEFACE: Typeface by lazy {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }

    private val accent = context.resolveThemedColor(R.attr.dashAccent)
    private val warning = context.resolveThemedColor(R.attr.dashDelayBad)
    private val chip = GradientDrawable().apply { cornerRadius = context.dp(16).toFloat() }
    private val date = DateFormat.getDateInstance(DateFormat.SHORT, resources.configuration.locale)
    private var updatedAt = 0L
    private var expiresAt = 0L
    private var lastTint = 0
    private var ageBucket = Long.MIN_VALUE
    private val title = context.widgetText(17, true).apply {
        typeface = TITLE_TYPEFACE
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val expiry = context.widgetText(12).apply {
        background = chip
        maxLines = 1
        setPadding(context.dp(8), context.dp(2), context.dp(8), context.dp(2))
    }
    private val subtitle = context.widgetText(13).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val elapsed = context.widgetText(12).apply { maxLines = 1 }
    private val metadata = context.widgetText(12).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val usage = UsageBarView(context)
    private val selectedMark = context.glyph(R.drawable.ic_dash_check).apply {
        setBackgroundResource(R.drawable.bg_dash_check_on)
        setColorFilter(context.resolveThemedColor(R.attr.dashOnAccentColor))
        val inset = context.dp(4)
        setPadding(inset, inset, inset, inset)
    }
    private val menu = ImageButton(context).apply {
        setImageResource(R.drawable.ic_baseline_more_vert)
        setColorFilter(context.resolveThemedColor(R.attr.dashTextSecondary))
        setBackgroundResource(R.drawable.bg_dash_tools_ripple)
        stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(context, R.animator.dash_press_button)
        val inset = context.dp(13)
        setPadding(inset, inset, inset, inset)
    }

    init {
        orientation = VERTICAL
        setPaddingRelative(context.dp(16), context.dp(12), context.dp(4), context.dp(12))
        minimumHeight = context.dp(76)
        val labels = LinearLayout(context).apply { orientation = VERTICAL }
        labels.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(expiry, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = context.dp(8) })
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        labels.addView(subtitle, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(3) })
        labels.addView(metadata, MATCH_PARENT, WRAP_CONTENT)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(labels, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(elapsed, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = context.dp(8) })
            addView(selectedMark, LayoutParams(context.dp(24), context.dp(24)).apply { marginStart = context.dp(8) })
            addView(menu, context.dp(48), context.dp(48))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        // Keep both ends 16dp from the card edges, independent of the controls above.
        addView(usage, LayoutParams(MATCH_PARENT, context.dp(10)).apply {
            marginEnd = context.dp(12)
            topMargin = context.dp(6)
        })
    }

    override fun onDetachedFromWindow() {
        isPressed = false
        menu.isPressed = false
        jumpDrawablesToCurrentState()
        super.onDetachedFromWindow()
    }

    internal fun bind(profile: Profile, select: () -> Unit, more: () -> Unit) {
        title.text = profile.name
        ageBucket = Long.MIN_VALUE
        updatedAt = profile.updatedAt
        expiresAt = profile.expire
        expiry.text = if (expiresAt > 0) date.format(Date(expiresAt)) else ""
        expiry.contentDescription = context.getString(R.string.sheet_expiry) + " " + expiry.text
        val type = when (profile.type) {
            Profile.Type.Url -> context.getString(R.string.profiles_remote)
            Profile.Type.File -> context.getString(R.string.profiles_local)
            Profile.Type.External -> profile.type.toString(context)
        }
        val used = if (profile.upload >= 0 && profile.download >= 0 &&
            profile.upload <= Long.MAX_VALUE - profile.download) profile.upload + profile.download else null
        val total = profile.total.takeIf { it > 1 }
        val amount = when {
            used == null -> null
            total != null -> used.toBytesString() + " / " + total.toBytesString()
            used > 1 -> used.toBytesString()
            else -> null
        }
        subtitle.text = when {
            profile.pending -> context.getString(R.string.format_type_unsaved, type)
            else -> amount ?: type
        }
        usage.visibility = if (total != null && used != null && !profile.pending) VISIBLE else GONE
        usage.usageProgress = if (total != null && used != null)
            (used * 1000.0 / total).toInt().coerceIn(0, 1000) else 0
        menu.contentDescription = context.getString(R.string.profiles_actions, profile.name)
        bindSelection(profile, select, more)
        requestLayout()
    }

    internal fun bindSelection(profile: Profile, select: () -> Unit, more: () -> Unit) {
        isSelected = profile.active
        selectedMark.visibility = if (profile.active) VISIBLE else GONE
        menu.setOnClickListener { more() }
        setOnClickListener { select() }
        setOnLongClickListener { more(); true }
        refresh(System.currentTimeMillis())
    }

    internal fun refresh(now: Long) {
        val ms = (now - updatedAt).coerceAtLeast(0L)
        val hours = java.util.concurrent.TimeUnit.MILLISECONDS.toHours(ms).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        // Rounded minutes, hours and days change at different boundaries. Expiry
        // is checked separately even if the elapsed label hasn't changed.
        val bucket = when {
            updatedAt <= 0 -> -1L
            hours >= 24 -> hours / 24 * 1440L
            hours >= 1 -> hours * 60L
            else -> ms / 60_000L
        }
        if (bucket != ageBucket) {
            ageBucket = bucket
            val age = when {
                updatedAt <= 0 -> ""
                hours >= 24 -> resources.getQuantityString(R.plurals.profiles_age_days, hours / 24, hours / 24)
                hours >= 1 -> resources.getQuantityString(R.plurals.profiles_age_hours, hours, hours)
                else -> ms.elapsedIntervalString(context)
            }
            if (elapsed.text != age) {
                elapsed.text = age
                requestLayout()
            }
        }
        val tint = if (expiresAt in 1..now) warning else accent
        if (lastTint != tint) {
            lastTint = tint
            val fill = ColorUtils.setAlphaComponent(tint, 36)
            chip.setColor(fill)
            val background = ColorUtils.compositeColors(fill, context.resolveThemedColor(R.attr.dashCard))
            val primary = context.resolveThemedColor(R.attr.dashTextPrimary)
            val text = (0..10).asSequence().map { ColorUtils.blendARGB(tint, primary, it / 10f) }
                .firstOrNull { ColorUtils.calculateContrast(it, background) >= 4.5 } ?: primary
            expiry.setTextColor(text)
        }
    }

    // Keep at least half the available title line for the name. On a narrow card,
    // move time information below usage rather than squeezing it into the trailing slot.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val space = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight -
            context.dp(if (isSelected) 80 else 48)
        val ageWidth = ceil(elapsed.paint.measureText(elapsed.text.toString())).toInt() + context.dp(8)
        val large = resources.configuration.fontScale > 1.25f
        val inlineAge = elapsed.text.isNotEmpty() && space - ageWidth >= context.dp(154) && !large
        val available = (space - if (inlineAge) ageWidth else 0).coerceAtLeast(0)
        val chipWidth = ceil(expiry.paint.measureText(expiry.text.toString())).toInt() + context.dp(24)
        val minLabel = minOf(available / 2, ceil(title.paint.measureText(title.text.toString())).toInt())
        val inlineDate = expiresAt > 0 && available - chipWidth >= minLabel
        val labelWidth = available - if (inlineDate) chipWidth else 0
        if (title.maxWidth != labelWidth) title.maxWidth = labelWidth
        val extra = listOfNotNull(expiry.text.takeIf { expiresAt > 0 && !inlineDate },
            elapsed.text.takeIf { it.isNotEmpty() && !inlineAge }).joinToString("  ·  ")
        if (metadata.text != extra) metadata.text = extra
        metadata.visibility = if (extra.isEmpty()) GONE else VISIBLE
        elapsed.visibility = if (inlineAge) VISIBLE else GONE
        expiry.visibility = if (inlineDate) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
