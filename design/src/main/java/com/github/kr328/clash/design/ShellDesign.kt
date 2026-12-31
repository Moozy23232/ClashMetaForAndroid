package com.github.kr328.clash.design

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.ViewOutlineProvider
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.design.databinding.DesignShellBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.design.view.DashboardList
import com.github.kr328.clash.design.view.NavSlider
import com.github.kr328.clash.design.view.StatusCardLayout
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

    fun setUpdateAvailable(available: Boolean) {
        binding.navUpdateBadge.visibility = if (available) View.VISIBLE else View.GONE
    }

    /** Emits the selected tab index whenever it changes (tap or swipe). */
    val tabChanges = Channel<Int>(Channel.UNLIMITED)

    val currentTab: Int
        get() = binding.shellPages.currentItem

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

    private var dashboardList: DashboardList? = null
    private var selectedTab = RecyclerView.NO_POSITION
    private val slider = NavSlider(
        binding.navRow, binding.navIndicator, navItems.map { it.container }
    ) { selectTab(it) }

    init {
        binding.self = this
        navItems.forEachIndexed { index, item -> slider.bind(index, item.icon, item.text) }

        // Reserve the wider selected typeface even while unselected. Changing tabs
        // should never make the label jump between its long and short forms.
        val title = context.getString(R.string.dashboard)
        val home = context.getString(R.string.dash_home_short)
        val titlePaint = android.graphics.Paint(binding.navDashboardText.paint).apply { typeface = selectedLabel }
        binding.navDashboardText.addOnLayoutChangeListener { view, left, _, right, _, _, _, _, _ ->
            val usable = right - left - view.paddingLeft - view.paddingRight
            val compact = usable > 0 && titlePaint.measureText(title) > usable
            val label = if (compact) home else title
            if (binding.navDashboardText.text != label) {
                binding.navDashboardText.text = label
                view.contentDescription = if (compact) title else null
            }
        }

        binding.shellPages.apply {
            adapter = PageAdapter()
            // Keep neighbouring pages alive so swiping is instant; pages
            // only refresh while selected (activity drives that).
            offscreenPageLimit = TAB_COUNT - 1
            var reported = RecyclerView.NO_POSITION
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    if (position != currentItem || position == reported) return
                    reported = position
                    updateNavSelection(position)
                    tabChanges.trySend(position)
                }

                override fun onPageScrollStateChanged(state: Int) {
                    if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                        slider.cancel()
                        binding.shellSlide.settle()
                    } else if (state == ViewPager2.SCROLL_STATE_IDLE) {
                        updateVisibleStatus()
                    }
                }
            })
        }

        binding.bottomNav.layoutParams = binding.bottomNav.layoutParams.apply {
            height = navHeight(context)
        }
        updateNavSelection(0)
        setupGlassNav()
        bindSnackbars(this)
    }

    // Every embedded page uses the fixed shell and the entire nav overlay
    // as the snackbar host/anchor, including after the proxy page is rebuilt.
    fun bindSnackbars(vararg pages: Design<*>) {
        pages.forEach { it.setToastHost(binding.root, binding.bottomNavOverlay) }
    }

    // ---- Liquid-glass bottom nav -------------------------------------
    // API 31+ shares the page's hardware display list with a separate,
    // cropped blur node. Older Android keeps the same translucent tint
    // while moving or idle; neither path has a scroll-time alpha switch.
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
                    val radius = minOf(view.width, view.height) / 2f
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
            elevation = 3f * density
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.navBlur.bind(binding.glassSource, bg)
            binding.navBlur.visibility = View.VISIBLE
            binding.navTint.setBackgroundResource(R.drawable.bg_dash_nav_glass)
        }
    }

    fun setPageView(index: Int, view: View) {
        val container = pageContainers[index]
        if (container.childCount == 1 && container.getChildAt(0) === view) return

        if (index == TAB_DASHBOARD) {
            dashboardList = view.findViewById(R.id.dashboard_list)
            dashboardList?.pageSelected = selectedTab == TAB_DASHBOARD
        }
        (view.parent as? ViewGroup)?.removeView(view)
        container.removeAllViews()
        container.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    // @JvmOverloads: layout expressions call selectTab(index) from
    // data-binding generated Java, which cannot see Kotlin defaults.
    @JvmOverloads
    fun selectTab(index: Int, animate: Boolean = true) {
        if (index !in 0 until TAB_COUNT || index == currentTab) return
        updateNavSelection(index)
        binding.shellSlide.select(binding.shellPages, index, animate)
    }

    private fun updateVisibleStatus() {
        dashboardList?.takeIf { it.pageSelected }
            ?.findViewById<StatusCardLayout>(R.id.status_card)?.motion?.updateVisibility()
    }

    private fun updateNavSelection(selected: Int) {
        if (selectedTab == selected) return
        selectedTab = selected
        dashboardList?.pageSelected = selected == TAB_DASHBOARD
        // A tap selects the dashboard before its retained pager child is moved
        // on screen. Recheck once after layout. Swipes also settle through IDLE.
        if (selected == TAB_DASHBOARD && dashboardList != null) {
            binding.shellPages.doOnPreDraw { updateVisibleStatus() }
        }
        val accent = context.resolveThemedColor(R.attr.dashAccentInk)
        val secondary = context.resolveThemedColor(R.attr.dashTextSecondary)

        navItems.forEachIndexed { index, item ->
            val isSelected = index == selected
            item.container.isSelected = isSelected
            item.icon.setBackgroundResource(
                if (isSelected) item.iconSelected else item.iconUnselected
            )
            item.text.setTextColor(if (isSelected) accent else secondary)
            item.text.typeface = if (isSelected) selectedLabel else Typeface.DEFAULT
        }
        slider.selected(selected)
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
        private val selectedLabel = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        const val TAB_DASHBOARD = 0
        const val TAB_PROXY = 1
        const val TAB_PROFILES = 2
        const val TAB_TOOLS = 3
        const val TAB_COUNT = 4

        // Keep a fixed measured height (the match_parent glass layers must
        // not size the pill), but give the label more room at large fonts.
        private fun navExtraHeight(context: Context): Int =
            ((context.resources.configuration.fontScale - 1f).coerceAtLeast(0f) *
                16f * context.resources.displayMetrics.density).toInt()

        internal fun navHeight(context: Context): Int =
            context.resources.getDimensionPixelSize(R.dimen.dash_bottom_nav_height) +
                navExtraHeight(context)

        fun bottomOverlayHeight(context: Context): Int =
            navHeight(context) +
                context.resources.getDimensionPixelSize(R.dimen.dash_bottom_nav_top) +
                context.resources.getDimensionPixelSize(R.dimen.dash_bottom_nav_bottom)
    }
}
