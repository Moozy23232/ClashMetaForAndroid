package com.github.kr328.clash.design.view

import android.animation.AnimatorInflater
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.ConfigurationCompat
import androidx.core.widget.NestedScrollView
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.resolveThemedColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One sheet for a manual check. It never owns an Activity job, a URL or an APK. */
class UpdateSheet(
    context: Context,
    private val current: String,
    private val build: String,
    private val dispatch: (Action) -> Unit,
) : DashboardSheet(context, context.getString(R.string.update_heading), { dispatch(Action.Close) }, headerGapDp = 6) {
    enum class Action { Close, Check, Releases, Download, Skip, Settings, Install }
    data class Change(
        val sequence: Long,
        val title: String,
        val zh: String? = null,
        val en: String? = null,
    )
    data class Release(
        val sequence: Long, val builtAt: Long, val size: Long,
        val entries: List<Change>, val partial: Boolean,
    )

    sealed interface Step {
        object CheckAgain : Step
        object Checking : Step
        object Current : Step
        data class Available(val release: Release) : Step
        data class Permission(val release: Release, val settingsFailed: Boolean = false) : Step
        data class Downloading(val release: Release, val bytes: Long) : Step
        data class Verified(val release: Release) : Step
        data class Handoff(val release: Release, val failed: Boolean, val browserMissing: Boolean = false) : Step
        data class Notice(val message: Int, val retry: Boolean, val releases: Boolean = true) : Step
    }

    private val accent = context.resolveThemedColor(R.attr.dashAccentInk)
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val controls = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = NestedScrollView(context).apply {
        isVerticalScrollBarEnabled = true
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(context.dp(12))
        addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(context.resolveThemedColor(R.attr.dashAccent))
        progressBackgroundTintList = ColorStateList.valueOf(context.resolveThemedColor(R.attr.dashCardStroke))
        isIndeterminate = false
    }
    private val count = context.widgetText(15, true).apply {
        textDirection = View.TEXT_DIRECTION_LTR
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setTextColor(accent)
    }
    private val shortWindow get() = resources.configuration.screenHeightDp < 420
    private var shown: Step? = null

    init {
        addView(scroll, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
    }

    fun render(step: Step) {
        val previous = shown
        if (previous == step) return
        shown = step
        if (step is Step.Downloading && previous is Step.Downloading && step.release == previous.release) {
            updateProgress(step, true)
            return
        }
        // Only a state transition changes the hierarchy. A progress event updates two views.
        (controls.parent as? LinearLayout)?.removeView(controls)
        (progress.parent as? LinearLayout)?.removeView(progress)
        (count.parent as? LinearLayout)?.removeView(count)
        controls.removeAllViews()
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        when (step) {
            Step.CheckAgain -> {
                summary(R.string.update_recheck)
                button(R.string.check_update, Action.Check)
            }
            Step.Checking -> {
                summary(R.string.update_checking, busy = true)
                button(android.R.string.cancel, Action.Close, false)
            }
            Step.Current -> {
                summary(R.string.update_up_to_date, icon = R.drawable.ic_outline_check_circle)
                button(R.string.ok, Action.Close)
            }
            is Step.Available -> {
                summary(R.string.update_available_title, step.release)
                notes(step.release)
                button(R.string.update_download_install, Action.Download)
                controls.addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(action(R.string.update_later, false) { dispatch(Action.Close) }, LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(action(R.string.update_skip, false) { dispatch(Action.Skip) }, LayoutParams(0, WRAP_CONTENT, 1f))
                }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(4) })
            }
            is Step.Permission -> {
                summary(R.string.update_install_permission_title, step.release, R.drawable.ic_outline_info)
                description(if (step.settingsFailed) R.string.update_settings_failed else R.string.update_permission_hint)
                button(R.string.update_open_settings, Action.Settings)
                button(android.R.string.cancel, Action.Close, false)
            }
            is Step.Downloading -> {
                summary(R.string.update_downloading, step.release)
                body.addView(count, line(if (shortWindow) 6 else 12))
                body.addView(progress, line(4))
                if (shortWindow) buildLabel()
                updateProgress(step, false)
                button(R.string.update_cancel_download, Action.Close, false)
            }
            is Step.Verified -> {
                summary(R.string.update_ready, step.release, R.drawable.ic_outline_check_circle)
                button(R.string.update_install, Action.Install)
            }
            is Step.Handoff -> {
                summary(if (step.failed) R.string.update_ready else R.string.update_sent,
                    step.release, R.drawable.ic_outline_check_circle)
                description(when {
                    step.browserMissing -> R.string.update_link_failed
                    step.failed -> R.string.update_install_failed
                    else -> R.string.update_sent_help
                })
                button(R.string.update_install, Action.Install)
                if (step.failed && !step.browserMissing) button(R.string.update_open_release, Action.Releases, false)
                else button(R.string.close, Action.Close, false)
            }
            is Step.Notice -> {
                summary(R.string.check_update, icon = R.drawable.ic_outline_info)
                description(step.message)
                if (step.retry) button(R.string.update_retry, Action.Check)
                if (step.releases) button(R.string.update_open_release, Action.Releases, !step.retry)
                if (!step.retry) button(R.string.close, Action.Close, !step.releases)
            }
        }
        // At large font scales in short windows, the actions must scroll with the content.
        val footer = if (shortWindow) body else this
        footer.addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun updateProgress(step: Step.Downloading, animate: Boolean) {
        val size = step.release.size
        val bytes = step.bytes.coerceIn(0, size)
        val percent = (bytes * 100 / size).toInt()
        if (animate && isShown && Build.VERSION.SDK_INT >= 24) progress.setProgress(percent, true)
        else progress.progress = percent
        count.text = "$percent%    ${amount(bytes)} / ${amount(size)}".replace(" MiB", "\u00a0MiB")
    }

    private fun amount(bytes: Long): String = String.format(Locale.getDefault(), "%.1f MiB", bytes / 1048576.0)

    private fun summary(label: Int, release: Release? = null, icon: Int = R.drawable.ic_baseline_cloud_download,
                        busy: Boolean = false) {
        val inset = context.dp(16)
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundResource(R.drawable.bg_dash_card_inner)
            setPadding(inset, context.dp(14), inset, context.dp(14))
        }
        val title = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val mark = if (busy) ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = ColorStateList.valueOf(accent)
        } else ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(accent)
        }
        title.addView(mark, LayoutParams(context.dp(22), context.dp(22)).apply { marginEnd = context.dp(8) })
        title.addView(context.widgetText(17, true).apply {
            setText(label)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.addView(context.widgetText(18, true).apply {
            textDirection = View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            text = if (release == null) current else "$current  →  Alpha ${release.sequence}"
            setTextColor(accent)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(10) })
        if (release != null && shown is Step.Available) {
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(release.builtAt))
            box.addView(context.widgetText(14).apply {
                text = "$date   ·   ${amount(release.size)}"
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(4) })
        }
        body.addView(box, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (!shortWindow || shown !is Step.Downloading) buildLabel()
    }

    private fun buildLabel() {
        body.addView(context.widgetText(13).apply {
            text = build
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, line(8))
    }

    private fun description(message: Int) {
        body.addView(context.widgetText(15).apply {
            setText(message)
            setTextColor(context.resolveThemedColor(R.attr.dashTextPrimary))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, line(12))
    }

    private fun button(label: Int, command: Action, primary: Boolean = true) {
        controls.addView(action(label, primary) { dispatch(command) },
            LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
    }

    private fun notes(release: Release) {
        val entries = release.entries
        val partial = release.partial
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
        val chinese = ConfigurationCompat.getLocales(context.resources.configuration)[0]?.language == "zh"
        entries.forEach { entry ->
            body.addView(context.widgetText(13, true).apply {
                text = "Alpha " + entry.sequence
                setTextColor(accent)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, line(12))
            body.addView(context.widgetText(15).apply {
                val translated = if (chinese) entry.zh else entry.en
                text = translated ?: context.getString(R.string.update_original_note, entry.title)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setTextColor(context.resolveThemedColor(R.attr.dashTextPrimary))
                setLineSpacing(context.dp(2).toFloat(), 1f)
            }, line(3))
        }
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
