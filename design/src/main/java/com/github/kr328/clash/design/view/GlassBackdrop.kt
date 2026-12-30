package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import kotlin.math.ceil

/**
 * The page subtree is recorded into one hardware display list and drawn
 * normally. A sibling glass view can reference the same display list instead
 * of calling View.draw() into a software bitmap on every scroll.
 *
 * Display-list sharing follows the approach described by BlurView 3:
 * https://github.com/Dimezis/BlurView/blob/version-3.2.0/BlurView_3.0.md
 * This implementation only needs a fixed, in-window navigation backdrop.
 */
class GlassBackdropSource @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    internal val hardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        HardwareContent()
    } else null

    internal var onContentAvailable: (() -> Unit)? = null

    override fun dispatchDraw(canvas: Canvas) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !canvas.isHardwareAccelerated || width <= 0 || height <= 0
        ) {
            super.dispatchDraw(canvas)
            return
        }

        val node = checkNotNull(hardware).node
        val firstRecording = !node.hasDisplayList()
        node.setPosition(0, 0, width, height)
        val recorder = node.beginRecording()
        try {
            super.dispatchDraw(recorder)
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
        if (firstRecording) onContentAvailable?.invoke()
    }

    override fun onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hardware?.node?.discardDisplayList()
        }
        super.onDetachedFromWindow()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    internal class HardwareContent {
        val node = RenderNode("CMFA page content")
    }
}

/**
 * Renders the source through a RenderEffect restricted to the nav's padded
 * rectangle. Source scrolling and ViewPager animations stay on the normal
 * hardware path; there is no bitmap, polling or motion/idle alpha switch.
 * On older Android versions the caller leaves the normal glass tint in place.
 */
class GlassBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private val renderer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        HardwareBlur(14f * resources.displayMetrics.density)
    } else null

    private var source: GlassBackdropSource? = null
    private var clearColor: Int = 0
    private val sourceLocation = IntArray(2)
    private val backdropLocation = IntArray(2)
    private var offsetX = Int.MIN_VALUE
    private var offsetY = Int.MIN_VALUE
    private var positionObserver: ViewTreeObserver? = null
    private val positionListener = ViewTreeObserver.OnPreDrawListener {
        if (updatePosition()) invalidate()
        true
    }

    fun bind(source: GlassBackdropSource, backgroundColor: Int) {
        this.source?.onContentAvailable = null
        this.source = source
        clearColor = backgroundColor
        if (isAttachedToWindow) observePosition()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) observePosition()
    }

    override fun onDetachedFromWindow() {
        positionObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(positionListener)
        positionObserver = null
        source?.onContentAvailable = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) renderer?.release()
        offsetX = Int.MIN_VALUE
        offsetY = Int.MIN_VALUE
        super.onDetachedFromWindow()
    }

    private fun observePosition() {
        source?.onContentAvailable = { postInvalidateOnAnimation() }
        if (positionObserver?.isAlive == true) return
        positionObserver = viewTreeObserver.also {
            it.addOnPreDrawListener(positionListener)
        }
    }

    private fun updatePosition(): Boolean {
        val content = source ?: return false
        if (!content.isAttachedToWindow || !isAttachedToWindow) return false
        content.getLocationInWindow(sourceLocation)
        getLocationInWindow(backdropLocation)
        val x = backdropLocation[0] - sourceLocation[0]
        val y = backdropLocation[1] - sourceLocation[1]
        if (x == offsetX && y == offsetY) return false
        offsetX = x
        offsetY = y
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !canvas.isHardwareAccelerated || width <= 0 || height <= 0
        ) return
        val content = source?.hardware?.node ?: return
        // The source is drawn before this sibling. If it has not yet produced
        // its display list, the first-recording callback requests another draw.
        if (!content.hasDisplayList()) return
        updatePosition()
        if (offsetX == Int.MIN_VALUE || offsetY == Int.MIN_VALUE) return

        renderer?.draw(canvas, content, width, height, offsetX, offsetY, clearColor)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class HardwareBlur(radius: Float) {
        private val node = RenderNode("CMFA nav glass")
        private val effect = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
        // Capture a halo beyond the visible pill so blur samples neighbouring
        // pixels rather than repeating a hard edge at the nav boundary.
        private val halo = ceil(radius * 2.5f).toInt()

        fun draw(
            canvas: Canvas,
            content: RenderNode,
            width: Int,
            height: Int,
            offsetX: Int,
            offsetY: Int,
            clearColor: Int,
        ) {
            node.setPosition(-halo, -halo, width + halo, height + halo)
            val recorder = node.beginRecording()
            try {
                recorder.drawColor(clearColor)
                recorder.translate((halo - offsetX).toFloat(), (halo - offsetY).toFloat())
                recorder.drawRenderNode(content)
            } finally {
                node.endRecording()
            }
            node.setRenderEffect(effect)

            val saveCount = canvas.save()
            canvas.clipRect(0, 0, width, height)
            canvas.drawRenderNode(node)
            canvas.restoreToCount(saveCount)
        }

        fun release() {
            node.discardDisplayList()
        }
    }
}
