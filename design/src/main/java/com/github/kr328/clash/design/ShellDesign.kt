package com.github.kr328.clash.design

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.design.databinding.DesignShellBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.channels.Channel

/**
 * Single-activity shell: dashboard / proxy / profiles / tools as swipeable
 * tab pages (FlClash style) with a floating bottom navigation bar.
 * Page views are supplied by the activity, which keeps owning each page's
 * design object and data flow.
 */
class ShellDesign(context: Context) : Design<Int>(context) {
    private val binding = DesignShellBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    /** Emits the selected tab index whenever it changes (tap or swipe). */
    val tabChanges = Channel<Int>(Channel.UNLIMITED)

    val currentTab: Int
        get() = binding.shellPages.currentItem

    // Page whose onPageSelected must be swallowed: the invisible
    // non-animated jump to the target's neighbour during a far tab switch.
    private var suppressedPage = NO_SUPPRESSED_PAGE

    // Destination of an in-flight far switch, or -1. Used to ignore stray
    // callbacks mid-switch and to force alignment once scrolling settles.
    private var pendingTarget = NO_SUPPRESSED_PAGE
    private var pendingEmitted = false
    private var pendingSlideStarted = false

    // Invalidates a deferred slide when a newer selectTab supersedes it.
    private var switchGeneration = 0

    private val pageContainers = List(TAB_COUNT) {
        FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    private data class NavItem(
        val container: LinearLayout,
        val icon: View,
        val text: TextView,
        val iconSelected: Int,
        val iconUnselected: Int,
    )

    private val navItems: List<NavItem> by lazy {
        listOf(
            NavItem(
                binding.navDashboard, binding.navDashboardIcon, binding.navDashboardText,
                R.drawable.ic_dash_dashboard, R.drawable.ic_dash_nav_dashboard
            ),
            NavItem(
                binding.navProxy, binding.navProxyIcon, binding.navProxyText,
                R.drawable.ic_dash_nav_proxy_selected, R.drawable.ic_dash_nav_proxy
            ),
            NavItem(
                binding.navProfiles, binding.navProfilesIcon, binding.navProfilesText,
                R.drawable.ic_dash_nav_profile_selected, R.drawable.ic_dash_nav_profile
            ),
            NavItem(
                binding.navTools, binding.navToolsIcon, binding.navToolsText,
                R.drawable.ic_dash_nav_tools_selected, R.drawable.ic_dash_nav_tools
            ),
        )
    }

    // Initialize state before init calls setupGlassNav().
    private var selectedTab = NO_SUPPRESSED_PAGE
    private var navBlurBitmap: Bitmap? = null
    private var navBlurEnabled = false
    private var navBlurShown = false
    private var indicatorTargetX = Float.NaN
    private var indicatorTargetY = Float.NaN
    private var navScrollObserver: ViewTreeObserver? = null
    private val captureAfterMotion = Runnable { captureNavBackdrop() }
    private val navScrollListener = ViewTreeObserver.OnScrollChangedListener {
        onBackdropChanged()
    }

    init {
        binding.self = this

        binding.shellPages.apply {
            adapter = PageAdapter()
            // Keep neighbouring pages alive so swiping is instant; pages
            // only refresh while selected (activity drives that).
            offscreenPageLimit = TAB_COUNT - 1
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrolled(
                    position: Int,
                    positionOffset: Float,
                    positionOffsetPixels: Int
                ) {
                    onBackdropChanged()
                }

                override fun onPageSelected(position: Int) {
                    if (position == suppressedPage) {
                        suppressedPage = NO_SUPPRESSED_PAGE
                        return
                    }
                    if (pendingTarget != NO_SUPPRESSED_PAGE) {
                        // Mid far-switch only the destination counts; any
                        // other callback is a leftover from the jump/slide
                        // mechanics and must not move nav state or trigger
                        // page refreshes (e.g. proxy rebuild) for a page
                        // the user never asked for.
                        if (position != pendingTarget || pendingEmitted) return
                        pendingEmitted = true
                        updateNavSelection(position)
                        tabChanges.trySend(position)
                        return
                    }
                    updateNavSelection(position)
                    tabChanges.trySend(position)
                }

                override fun onPageScrollStateChanged(state: Int) {
                    onBackdropChanged()
                    when (state) {
                        // User grabbed the pager: abandon any pending
                        // far-switch correction so we never fight a swipe.
                        ViewPager2.SCROLL_STATE_DRAGGING -> {
                            switchGeneration++
                            pendingTarget = NO_SUPPRESSED_PAGE
                            suppressedPage = NO_SUPPRESSED_PAGE
                        }
                        ViewPager2.SCROLL_STATE_IDLE -> {
                            val target = pendingTarget
                            // Ignore IDLE noise from the non-animated jump
                            // itself; only correct after the slide ran.
                            if (target == NO_SUPPRESSED_PAGE || !pendingSlideStarted) return
                            pendingTarget = NO_SUPPRESSED_PAGE
                            suppressedPage = NO_SUPPRESSED_PAGE
                            if (binding.shellPages.currentItem != target) {
                                // Slide landed on the wrong page (known
                                // ViewPager2 same-frame jump+smooth race):
                                // snap to the destination; swallow the
                                // callback it fires, we report it below.
                                suppressedPage = target
                                binding.shellPages.setCurrentItem(target, false)
                                suppressedPage = NO_SUPPRESSED_PAGE
                            }
                            updateNavSelection(target)
                            if (!pendingEmitted) {
                                pendingEmitted = true
                                tabChanges.trySend(target)
                            }
                        }
                    }
                }
            })
        }

        binding.bottomNav.layoutParams = binding.bottomNav.layoutParams.apply {
            height = navHeight(context)
        }
        binding.navRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            positionNavIndicator(animate = false)
        }
        updateNavSelection(0)
        setupGlassNav()
    }

    // ---- Liquid-glass bottom nav -------------------------------------
    //
    // RenderEffect blurs its own view, not the pixels behind it. Repeated
    // pager.draw() snapshots on the UI thread during scrolling both cost
    // frames and lag behind the live content. Keep a translucent glass
    // tint while content moves. Once motion settles, capture ONE small
    // backdrop and fade it in. The live content remains visible during
    // movement, without a stale bitmap following it.
    private fun setupGlassNav() {
        val density = context.resources.displayMetrics.density
        val bg = context.resolveThemedColor(R.attr.dashBackground)
        binding.bottomNavOverlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb(0, Color.red(bg), Color.green(bg), Color.blue(bg)),
                Color.argb(160, Color.red(bg), Color.green(bg), Color.blue(bg))
            )
        )
        binding.bottomNav.apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(
                        0, 0, view.width, view.height, 32f * density
                    )
                }
            }
            clipToOutline = true
            elevation = 3f * density
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        navBlurEnabled = true
        binding.navBlur.apply {
            alpha = 0f
            visibility = View.VISIBLE
            val radius = 18f * density
            setRenderEffect(
                RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
            )
        }
        binding.navTint.setBackgroundResource(R.drawable.bg_dash_nav_glass)

        // The global scroll listener sees both the outer pager and the
        // inner proxy/list scrollers. Remove it when the shell detaches.
        binding.root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (!navBlurEnabled) return
                navScrollObserver = v.viewTreeObserver.also {
                    it.addOnScrollChangedListener(navScrollListener)
                }
                onBackdropChanged()
            }

            override fun onViewDetachedFromWindow(v: View) {
                removeNavScrollObserver()
                v.removeCallbacks(captureAfterMotion)
                hideNavSnapshot()
                binding.navBlur.setImageDrawable(null)
                navBlurBitmap = null
            }
        })
        binding.bottomNav.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) onBackdropChanged()
        }
        if (binding.root.isAttachedToWindow) {
            navScrollObserver = binding.root.viewTreeObserver.also {
                it.addOnScrollChangedListener(navScrollListener)
            }
            onBackdropChanged()
        }
    }

    private fun removeNavScrollObserver() {
        navScrollObserver?.takeIf { it.isAlive }
            ?.removeOnScrollChangedListener(navScrollListener)
        navScrollObserver = null
    }

    private fun onBackdropChanged() {
        if (!navBlurEnabled || !binding.root.isAttachedToWindow) return

        // Hide a stale snapshot immediately on motion, and coalesce all
        // subsequent events into one post-idle capture. Do not animate or
        // invalidate the bitmap on each scroll event.
        hideNavSnapshot()
        binding.root.removeCallbacks(captureAfterMotion)
        binding.root.postDelayed(captureAfterMotion, NAV_BLUR_SETTLE_MS)
    }

    private fun hideNavSnapshot() {
        if (!navBlurShown) return
        navBlurShown = false
        binding.navBlur.animate().cancel()
        binding.navBlur.alpha = 0f
    }

    private fun captureNavBackdrop() {
        if (!navBlurEnabled || !binding.root.isAttachedToWindow) return
        val pager = binding.shellPages
        val nav = binding.bottomNav
        if (pager.scrollState != ViewPager2.SCROLL_STATE_IDLE ||
            pager.width == 0 || nav.width == 0 || nav.height == 0
        ) return
        try {
            val pagerLoc = IntArray(2)
            val navLoc = IntArray(2)
            pager.getLocationOnScreen(pagerLoc)
            nav.getLocationOnScreen(navLoc)
            val left = navLoc[0] - pagerLoc[0]
            val top = navLoc[1] - pagerLoc[1]
            val scale = NAV_BLUR_DOWNSCALE
            val width = (nav.width / scale).coerceAtLeast(1)
            val height = (nav.height / scale).coerceAtLeast(1)
            val bitmap = navBlurBitmap?.takeIf {
                it.width == width && it.height == height
            } ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                .also { navBlurBitmap = it }
            val canvas = Canvas(bitmap)
            canvas.drawColor(context.resolveThemedColor(R.attr.dashBackground))
            canvas.scale(width.toFloat() / nav.width, height.toFloat() / nav.height)
            canvas.translate(-left.toFloat(), -top.toFloat())
            pager.draw(canvas)

            binding.navBlur.setImageBitmap(bitmap)
            binding.navBlur.invalidate()
            navBlurShown = true
            binding.navBlur.animate()
                .alpha(1f)
                .setDuration(140L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } catch (_: Exception) {
            // A software snapshot can fail for a hardware-only child.
            // Keep the glass tint and never let it break navigation.
            navBlurEnabled = false
            removeNavScrollObserver()
            binding.root.removeCallbacks(captureAfterMotion)
            hideNavSnapshot()
            binding.navBlur.visibility = View.GONE
            binding.navBlur.setImageDrawable(null)
            navBlurBitmap = null
            binding.navTint.setBackgroundResource(R.drawable.bg_dash_nav)
        }
    }

    fun setPageView(index: Int, view: View) {
        val container = pageContainers[index]
        if (container.childCount == 1 && container.getChildAt(0) === view) return

        (view.parent as? ViewGroup)?.removeView(view)
        container.removeAllViews()
        container.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        onBackdropChanged()
    }

    // @JvmOverloads: layout expressions call selectTab(index) from
    // data-binding generated Java, which cannot see Kotlin defaults.
    @JvmOverloads
    fun selectTab(index: Int, animate: Boolean = true) {
        val pages = binding.shellPages
        // A pending far switch already owns the destination; re-tapping
        // the same tab is a no-op, tapping another supersedes it below.
        if (index == pendingTarget) return
        val current = pages.currentItem
        if (index == current && pendingTarget == NO_SUPPRESSED_PAGE) return

        val generation = ++switchGeneration
        val distance = index - current
        if (!animate || abs(distance) <= 1) {
            pendingTarget = NO_SUPPRESSED_PAGE
            suppressedPage = NO_SUPPRESSED_PAGE
            updateNavSelection(index)
            pages.setCurrentItem(index, animate)
            return
        }

        // FlClash-style far switch: jump invisibly to the page next to the
        // target, then slide a single page into it, instead of scrolling
        // through every page in between. Direction follows the target's
        // relative position.
        //
        // The slide MUST start only after the jump's layout has landed:
        // RecyclerView.scrollToPosition is deferred to the next layout,
        // so a smooth scroll issued in the same frame measures its travel
        // from the pre-jump page and then overshoots by the jump distance
        // after the jump applies (3 -> 1 used to land on 0 with the proxy
        // tab highlighted). Deferring to the next layout makes the slide
        // exactly one page. The neighbour's onPageSelected is swallowed
        // and, while pendingTarget is set, only the destination callback
        // is honoured, so nav state and tabChanges never see a page the
        // user did not ask for. An IDLE correction in the page-change
        // callback force-aligns the pager if anything still lands wrong.
        val neighbour = index - distance.sign
        suppressedPage = neighbour
        pendingTarget = index
        pendingEmitted = false
        pendingSlideStarted = false
        updateNavSelection(index)
        pages.setCurrentItem(neighbour, false)
        // OnGlobalLayoutListener (not OnLayoutChangeListener, which only
        // fires when bounds change) runs after the layout traversal that
        // applies the jump, so the slide starts from the neighbour page.
        val observer = pages.viewTreeObserver
        observer.addOnGlobalLayoutListener(object :
            android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (observer.isAlive) observer.removeOnGlobalLayoutListener(this)
                if (generation != switchGeneration || pendingTarget != index) return
                pendingSlideStarted = true
                pages.setCurrentItem(index, true)
            }
        })
        // Ensure a layout pass happens even if the jump requested none.
        pages.requestLayout()
    }

    private fun updateNavSelection(selected: Int) {
        if (selectedTab == selected) return
        val animate = selectedTab != NO_SUPPRESSED_PAGE
        selectedTab = selected
        val accent = context.resolveThemedColor(R.attr.dashAccent)
        val secondary = context.resolveThemedColor(R.attr.dashTextSecondary)

        navItems.forEachIndexed { index, item ->
            val isSelected = index == selected
            item.container.isSelected = isSelected
            item.icon.setBackgroundResource(
                if (isSelected) item.iconSelected else item.iconUnselected
            )
            item.text.setTextColor(if (isSelected) accent else secondary)
            item.text.setTypeface(
                null,
                if (isSelected) Typeface.BOLD else Typeface.NORMAL
            )
        }
        positionNavIndicator(animate)
    }

    // One shared layer, behind all four items. Animate only the transform
    // (no layout work per frame), including when a tap skips distant tabs.
    private fun positionNavIndicator(animate: Boolean) {
        val item = navItems.getOrNull(selectedTab)?.container ?: return
        if (item.width == 0 || item.height == 0) return
        val indicator = binding.navIndicator
        val x = (binding.navRow.left + item.left).toFloat()
        val y = (binding.navRow.top + item.top).toFloat()
        val wasVisible = indicator.visibility == View.VISIBLE
        val sizeChanged = indicator.layoutParams.width != item.width ||
            indicator.layoutParams.height != item.height

        // Font/typeface changes can request another layout with identical
        // bounds. Do not cancel an in-flight selection animation for it.
        if (wasVisible && !sizeChanged &&
            x == indicatorTargetX && y == indicatorTargetY
        ) return
        indicatorTargetX = x
        indicatorTargetY = y
        if (sizeChanged) {
            indicator.layoutParams = indicator.layoutParams.apply {
                width = item.width
                height = item.height
            }
        }
        indicator.animate().cancel()
        indicator.translationY = y
        if (animate && wasVisible) {
            indicator.animate()
                .translationX(x)
                .setDuration(210L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            indicator.translationX = x
        }
        indicator.visibility = View.VISIBLE
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageAdapter.Holder>() {
        inner class Holder(val container: FrameLayout) :
            RecyclerView.ViewHolder(container)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            // Containers are created up-front; the holder wraps a placeholder
            // that is swapped in onBindViewHolder via the container itself.
            return Holder(FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            })
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val container = pageContainers[position]
            val itemView = holder.itemView as FrameLayout
            if (itemView.childCount == 1 && itemView.getChildAt(0) === container) return

            (container.parent as? ViewGroup)?.removeView(container)
            itemView.removeAllViews()
            itemView.addView(
                container,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }

        override fun getItemCount(): Int = TAB_COUNT
    }

    companion object {
        const val TAB_DASHBOARD = 0
        const val TAB_PROXY = 1
        const val TAB_PROFILES = 2
        const val TAB_TOOLS = 3
        const val TAB_COUNT = 4
        private const val NO_SUPPRESSED_PAGE = -1
        private const val NAV_BLUR_DOWNSCALE = 8
        private const val NAV_BLUR_SETTLE_MS = 140L

        // Keep a fixed measured height (the match_parent glass layers must
        // not size the pill), but give the label more room at large fonts.
        private fun navExtraHeight(context: Context): Int =
            ((context.resources.configuration.fontScale - 1f).coerceAtLeast(0f) *
                16f * context.resources.displayMetrics.density).toInt()

        private fun navHeight(context: Context): Int =
            context.resources.getDimensionPixelSize(R.dimen.dash_bottom_nav_height) +
                navExtraHeight(context)

        fun bottomOverlayHeight(context: Context): Int =
            context.resources.getDimensionPixelSize(R.dimen.dash_bottom_nav_overlay) +
                navExtraHeight(context)
    }
}
