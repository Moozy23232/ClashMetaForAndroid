package com.github.kr328.clash.design.component

import android.graphics.Color
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.ProxyState
import kotlin.math.absoluteValue
import kotlin.math.max

class ProxyViewState(
    val config: ProxyViewConfig,
    val proxy: Proxy,
    private val parent: ProxyState,
    private val link: ProxyState?
) {
    // A same-name group can be recreated after a profile change. Keep the actual live
    // selection objects, not equal values from an old group or a search result.
    private val wasGroup = proxy.isGroup
    internal fun matches(value: Proxy, owner: ProxyState, linked: ProxyState?) =
        parent === owner && link === linked && wasGroup == value.isGroup && proxy == value

    val title: String = if (proxy.isGroup) proxy.name else proxy.title
    var subtitle: String = if (proxy.isGroup) proxy.type else proxy.subtitle
        private set
    val delay: Int = proxy.delay
    // The bridge separates missing history (0) and a real failed sample (65535).
    val measured = delay in 1..65534
    val failed = delay == 65535
    val untested get() = !testing && !failed && !measured
    private val measuredDelayText = when {
        measured -> "$delay ms"
        failed -> "!"
        else -> "\u2014"
    }
    val delayDescription: String
        get() = when {
            testing -> config.context.getString(R.string.sheet_testing)
            failed -> config.context.getString(R.string.delay_failed)
            measured -> config.context.getString(R.string.sheet_ms, delay)
            else -> config.context.getString(R.string.delay_unmeasured)
        }
    var delayText: String = measuredDelayText
        private set
    var background: Int = config.unselectedBackground
    var controls: Int = config.unselectedControl

    /** Single-node or group delay test in flight; latency label shows an ellipsis. */
    var testing: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                delayText = if (value) "\u2026" else measuredDelayText
            }
        }
    var selected: Boolean = false
        private set
    private var parentNow: String? = null
    private var linkNow: String? = null

    private var lastFrameTime = SystemClock.uptimeMillis()

    fun update(snap: Boolean): Boolean {
        val frameTime = SystemClock.uptimeMillis()
        var invalidate = false

        if (proxy.isGroup && link != null && linkNow != link.now) {
            linkNow = link.now
            subtitle = "${proxy.type}(${link.now.ifEmpty { "*" }})"
        }

        if (parentNow != parent.now) {
            parentNow = parent.now
            selected = parent.now.isNotEmpty() && proxy.name == parent.now
        }

        if (snap) {
            background = if (selected) config.selectedBackground else config.unselectedBackground
        } else {
            val target = if (selected) config.selectedBackground else config.unselectedBackground

            if (background != target) {
                val sa = Color.alpha(background)
                val sr = Color.red(background)
                val sg = Color.green(background)
                val sb = Color.blue(background)

                val ta = Color.alpha(target)
                val tr = Color.red(target)
                val tg = Color.green(target)
                val tb = Color.blue(target)

                val da = ta - sa
                val dr = tr - sr
                val dg = tg - sg
                val db = tb - sb

                val max = max(
                    da.absoluteValue,
                    max(
                        dr.absoluteValue,
                        max(
                            dg.absoluteValue,
                            db.absoluteValue
                        )
                    )
                )

                val frameOffset = (frameTime - lastFrameTime).coerceIn(1L, 32L)

                val colorOffset = (frameOffset / max.toFloat().coerceAtLeast(0.001f))
                    .coerceIn(0.0f, 1.0f)

                background = if (colorOffset > 0.999f) {
                    target
                } else {
                    Color.argb(
                        (sa + da * colorOffset).toInt(),
                        (sr + dr * colorOffset).toInt(),
                        (sg + dg * colorOffset).toInt(),
                        (sb + db * colorOffset).toInt()
                    )
                }

                invalidate = background != target
            }
        }

        // The red fill animates through mid-tones. Keep the ink legible
        // before switching to the selected or unselected endpoint colors.
        controls = when {
            invalidate -> if (ColorUtils.calculateLuminance(background) > 0.179) Color.BLACK else Color.WHITE
            selected -> config.selectedControl
            else -> config.unselectedControl
        }
        lastFrameTime = frameTime

        return invalidate
    }
}
