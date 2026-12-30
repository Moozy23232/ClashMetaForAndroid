package com.github.kr328.clash.design

import android.content.Context
import android.graphics.Typeface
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

    private val navItems: List<NavItem>
        get() = listOf(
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

    init {
        binding.self = this

        binding.shellPages.apply {
            adapter = PageAdapter()
            // Keep neighbouring pages alive so swiping is instant; pages
            // only refresh while selected (activity drives that).
            offscreenPageLimit = TAB_COUNT - 1
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    if (position == suppressedPage) {
                        suppressedPage = NO_SUPPRESSED_PAGE
                        return
                    }
                    updateNavSelection(position)
                    tabChanges.trySend(position)
                }
            })
        }

        updateNavSelection(0)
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
    }

    // @JvmOverloads: layout expressions call selectTab(index) from
    // data-binding generated Java, which cannot see Kotlin defaults.
    @JvmOverloads
    fun selectTab(index: Int, animate: Boolean = true) {
        val pages = binding.shellPages
        val current = pages.currentItem
        if (index == current) return

        val distance = index - current
        if (!animate || abs(distance) <= 1) {
            suppressedPage = NO_SUPPRESSED_PAGE
            pages.setCurrentItem(index, animate)
            return
        }

        // FlClash-style far switch: jump invisibly to the page next to the
        // target, then slide a single page into it, instead of scrolling
        // through every page in between. Direction follows the target's
        // relative position. The neighbour's onPageSelected is swallowed
        // so nav state and tabChanges only ever see the target; selecting
        // the target up-front also keeps rapid re-taps consistent, since
        // ViewPager2.currentItem already reports the destination.
        val neighbour = index - distance.sign
        suppressedPage = neighbour
        pages.setCurrentItem(neighbour, false)
        updateNavSelection(index)
        pages.setCurrentItem(index, true)
    }

    private fun updateNavSelection(selected: Int) {
        val accent = context.resolveThemedColor(R.attr.dashAccent)
        val secondary = context.resolveThemedColor(R.attr.dashTextSecondary)

        navItems.forEachIndexed { index, item ->
            val isSelected = index == selected
            item.container.setBackgroundResource(
                if (isSelected) R.drawable.bg_dash_nav_selected else 0
            )
            item.icon.setBackgroundResource(
                if (isSelected) item.iconSelected else item.iconUnselected
            )
            item.text.setTextColor(if (isSelected) accent else secondary)
            item.text.setTypeface(
                null,
                if (isSelected) Typeface.BOLD else Typeface.NORMAL
            )
        }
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
    }
}
