package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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

    private var fadeBottom = 0f
    private val tintPaint = Paint()
    private val fallbackPaint = Paint()
    private val maskPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    /** Header-only soft bottom transition. Bottom navigation uses the original pill rendering. */
    fun setHeaderFade(dp: Float) {
        fadeBottom = dp * resources.displayMetrics.density
        rebuildFade()
        invalidate()
    }

    private fun rebuildFade() {
        if (fadeBottom <= 0 || height <= 0) return
        val start = (height - fadeBottom).coerceAtLeast(0f)
        fallbackPaint.shader = LinearGradient(0f, start, 0f, height.toFloat(),
            (clearColor and 0x00FFFFFF) or 0xFA000000.toInt(),
            clearColor and 0x00FFFFFF, Shader.TileMode.CLAMP)
        maskPaint.shader = LinearGradient(0f, start, 0f, height.toFloat(),
            Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildFade()
    }

    private var source: GlassBackdropSource? = null
    private var clearColor: Int = 0
    private val sourceLocation = IntArray(2)
    private val backdropLocation = IntArray(2)
    private var offsetX = Int.MIN_VALUE
    private var offsetY = Int.MIN_VALUE
    private var positionObserver: ViewTreeObserver? = null
    private val positionListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (isShown && width > 0 && height > 0 && updatePosition()) invalidate()
    }

    fun bind(source: GlassBackdropSource, backgroundColor: Int) {
        this.source?.onContentAvailable = null
        this.source = source
        clearColor = backgroundColor
        rebuildFade()
        if (isAttachedToWindow) observePosition()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) observePosition()
    }

    override fun onDetachedFromWindow() {
        positionObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(positionListener)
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
            it.addOnGlobalLayoutListener(positionListener)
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
        if (width <= 0 || height <= 0) return
        if (fadeBottom > 0) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !canvas.isHardwareAccelerated) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackPaint)
                return
            }
            // The only intermediate layer is the short header rectangle.
            // Both the blur and tint fade together, including pre-31 fallback.
            val save = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
            val blurred = drawBackdrop(canvas)
            tintPaint.color = (clearColor and 0x00FFFFFF) or
                (if (blurred) 0xD0000000.toInt() else 0xFA000000.toInt())
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), tintPaint)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), maskPaint)
            canvas.restoreToCount(save)
        } else {
            drawBackdrop(canvas)
        }
    }

    private fun drawBackdrop(canvas: Canvas): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !canvas.isHardwareAccelerated) return false
        val content = source?.hardware?.node ?: return false
        if (!content.hasDisplayList()) return false
        if (offsetX == Int.MIN_VALUE || offsetY == Int.MIN_VALUE) updatePosition()
        if (offsetX == Int.MIN_VALUE || offsetY == Int.MIN_VALUE) return false
        renderer?.draw(canvas, content, width, height, offsetX, offsetY, clearColor)
        return true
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
