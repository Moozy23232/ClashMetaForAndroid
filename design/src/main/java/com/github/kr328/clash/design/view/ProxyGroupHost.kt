package com.github.kr328.clash.design.view

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.core.view.OneShotPreDrawListener
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout

/** Keep the live group and chip together until the requested group has actually loaded. */
internal class ProxyGroupHost @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : PageSlideHost(context, attrs) {
    private lateinit var loaded: BooleanArray
    private var pending = -1
    private var commit: ((Int) -> Unit)? = null
    private val expire = Runnable { pending = -1 }

    fun bind(pager: ViewPager2, tabs: TabLayout, initial: Int, selected: (Int) -> Unit) {
        loaded = BooleanArray(tabs.tabCount)
        pager.setCurrentItem(initial, false)
        tabs.selectTab(tabs.getTabAt(initial))
        OneShotPreDrawListener.add(tabs) {
            if (pager.currentItem == initial) tabs.setScrollPosition(initial, 0f, true)
        }

        var syncing = false
        var swiping = false
        var reported = initial
        fun alignChip(index: Int) {
            if (index == tabs.selectedTabPosition) return
            syncing = true
            try {
                tabs.selectTab(tabs.getTabAt(index), !swiping)
            } finally {
                syncing = false
            }
        }

        commit = { index ->
            cancelPending()
            swiping = false
            select(pager, index)
            alignChip(index)
        }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                    cancelPending()
                    settle()
                    swiping = true
                } else if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    swiping = false
                }
            }

            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                if (swiping) tabs.setScrollPosition(position, positionOffset, true)
            }

            override fun onPageSelected(position: Int) {
                if (position != pager.currentItem) return
                alignChip(position)
                // Remapping stable IDs can make ViewPager2 report the same item again.
                if (reported != position) {
                    reported = position
                    selected(position)
                }
            }
        })
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (syncing) return
                cancelPending()
                val index = tab.position
                if (index == pager.currentItem) return
                if (loaded[index]) {
                    commit?.invoke(index)
                } else {
                    pending = index
                    alignChip(pager.currentItem)
                    // Do not navigate long after the user's last interaction on a failed load.
                    postDelayed(expire, 1_000L)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (!syncing) cancelPending()
            }
        })
    }

    fun groupLoaded(index: Int) {
        loaded[index] = true
        if (pending == index) commit?.invoke(index)
    }

    private fun cancelPending() {
        pending = -1
        removeCallbacks(expire)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelPending()
        return super.dispatchTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        cancelPending()
        super.onDetachedFromWindow()
    }
}
