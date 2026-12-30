package com.github.kr328.clash.design

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyPageAdapter
import com.github.kr328.clash.design.component.ProxyMenu
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.databinding.DesignProxyBinding
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.getPixels
import com.github.kr328.clash.design.util.applyTabTitle
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProxyDesign(
    context: Context,
    overrideMode: TunnelState.Mode?,
    groupNames: List<String>,
    uiStore: UiStore,
    /** Offline preview while the core is stopped: read-only, no tests. */
    private val offline: Boolean = false,
) : Design<ProxyDesign.Request>(context) {
    sealed class Request {
        object ReloadAll : Request()
        object ReLaunch : Request()

        data class PatchMode(val mode: TunnelState.Mode?) : Request()
        data class Reload(val index: Int) : Request()
        data class Select(val index: Int, val name: String) : Request()
        data class UrlTest(val index: Int) : Request()
        data class UrlTestNode(val index: Int, val name: String) : Request()
    }

    private val binding = DesignProxyBinding
        .inflate(context.layoutInflater, context.root, false)

    private var config = ProxyViewConfig(context, uiStore.proxyLine)

    private val menu: ProxyMenu by lazy {
        ProxyMenu(context, binding.menuView, overrideMode, uiStore, requests) {
            config.proxyLine = uiStore.proxyLine
        }
    }

    private val adapter: ProxyPageAdapter
        get() = binding.pagesView.adapter!! as ProxyPageAdapter

    private var horizontalScrolling = false
    private val verticalBottomScrolled: Boolean
        get() = adapter.states[binding.pagesView.currentItem].bottom
    private var urlTesting: Boolean
        get() = adapter.states[binding.pagesView.currentItem].urlTesting
        set(value) {
            adapter.states[binding.pagesView.currentItem].urlTesting = value
        }

    override val root: View = binding.root

    suspend fun updateGroup(
        position: Int,
        proxies: List<Proxy>,
        selectable: Boolean,
        parent: ProxyState,
        links: Map<String, ProxyState>
    ) {
        adapter.updateAdapter(position, proxies, selectable, parent, links)

        adapter.states[position].urlTesting = false

        updateUrlTestButtonStatus()
    }

    suspend fun requestRedrawVisible() {
        withContext(Dispatchers.Main) {
            adapter.requestRedrawVisible()
        }
    }

    suspend fun showModeSwitchTips() {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, R.string.mode_switch_tips, Toast.LENGTH_LONG).show()
        }
    }

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)
        // Keep the group chips and offline notice legible while node cards
        // scroll behind them. A fading header let card text show through.
        binding.headerLayout.setBackgroundColor(
            context.resolveThemedColor(R.attr.dashBackground)
        )

        binding.menuView.setOnClickListener {
            menu.show()
        }

        if (offline && groupNames.isNotEmpty()) {
            binding.offlineView.visibility = View.VISIBLE
        }

        if (groupNames.isEmpty()) {
            binding.emptyView.visibility = View.VISIBLE

            binding.urlTestView.visibility = View.GONE
            binding.tabLayoutView.visibility = View.GONE
            binding.elevationView.visibility = View.GONE
            binding.pagesView.visibility = View.GONE
            binding.urlTestFloatView.visibility = View.GONE
        } else {
            binding.urlTestFloatView.supportImageTintList = ColorStateList.valueOf(
                context.resolveThemedColor(R.attr.dashOnAccentColor)
            )
            binding.urlTestFloatView.backgroundTintList = ColorStateList.valueOf(
                context.resolveThemedColor(R.attr.dashAccent)
            )
            // Group chips use a custom centered TextView (item_dash_tab)
            // instead of TabLayout's built-in tab text, whose alignment
            // inside the pill background was off-center.
            val chipTextColors = ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_selected),
                    intArrayOf()
                ),
                intArrayOf(
                    context.resolveThemedColor(R.attr.dashOnAccentColor),
                    context.resolveThemedColor(R.attr.dashTextSecondary)
                )
            )

            binding.pagesView.apply {
                adapter = ProxyPageAdapter(
                    surface,
                    config,
                    List(groupNames.size) { index ->
                        ProxyAdapter(
                            config,
                            clicked = { name ->
                                if (offline) showRequiresRunning()
                                else requests.trySend(Request.Select(index, name))
                            },
                            delayClicked = { name ->
                                if (offline) showRequiresRunning()
                                else requests.trySend(Request.UrlTestNode(index, name))
                            }
                        )
                    },
                    extraTopPx = if (offline)
                        context.getPixels(R.dimen.proxy_offline_notice_height)
                    else 0
                ) {
                    if (it == currentItem)
                        updateUrlTestButtonStatus()
                }
                registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageScrollStateChanged(state: Int) {
                        horizontalScrolling = state != ViewPager2.SCROLL_STATE_IDLE

                        updateUrlTestButtonStatus()
                    }

                    override fun onPageSelected(position: Int) {
                        uiStore.proxyLastGroup = groupNames[position]
                    }
                })
            }

            TabLayoutMediator(binding.tabLayoutView, binding.pagesView) { tab, index ->
                tab.text = groupNames[index]
                tab.customView = (context.layoutInflater.inflate(
                    R.layout.item_dash_tab, binding.tabLayoutView, false
                ) as TextView).apply {
                    text = groupNames[index]
                    setTextColor(chipTextColors)
                }
            }.attach()

            val initialPosition = groupNames.indexOf(uiStore.proxyLastGroup)

            binding.pagesView.post {
                if (initialPosition > 0)
                    binding.pagesView.setCurrentItem(initialPosition, false)
            }
        }
    }

    /** Embedded as a shell tab page: fixed title, no back arrow. */
    fun setTabTitle() {
        binding.activityBarLayout.applyTabTitle(context, R.string.proxy)
    }

    /**
     * Whether the inner horizontal scrollers (group chips / group pager)
     * can still consume a swipe starting at (x, y) in this page's
     * coordinates. Used by the shell to decide tab-swipe vs group-swipe.
     */
    fun canConsumeHorizontalSwipe(x: Float, y: Float, dx: Float): Boolean {
        if (binding.pagesView.visibility != View.VISIBLE) return false

        val tab = binding.tabLayoutView
        if (y >= tab.top && y <= tab.bottom) {
            return tab.canScrollHorizontally(if (dx > 0) -1 else 1)
        }

        val count = binding.pagesView.adapter?.itemCount ?: 0
        return if (dx > 0) {
            binding.pagesView.currentItem > 0
        } else {
            binding.pagesView.currentItem < count - 1
        }
    }

    /** Show the testing state on one node's delay pill. */
    suspend fun markNodeTesting(index: Int, name: String) {
        withContext(Dispatchers.Main) {
            adapter.markNodeTesting(index, name)
            adapter.requestRedrawVisible()
        }
    }

    private fun showRequiresRunning() {
        Toast.makeText(context, R.string.dash_requires_running, Toast.LENGTH_SHORT)
            .show()
    }

    fun requestUrlTesting() {
        if (offline) {
            showRequiresRunning()
            return
        }

        urlTesting = true

        requests.trySend(Request.UrlTest(binding.pagesView.currentItem))

        updateUrlTestButtonStatus()
    }

    private fun updateUrlTestButtonStatus() {
        if (verticalBottomScrolled || horizontalScrolling || urlTesting) {
            binding.urlTestFloatView.hide()
        } else {
            binding.urlTestFloatView.show()
        }

        if (urlTesting) {
            binding.urlTestView.visibility = View.GONE
            binding.urlTestProgressView.visibility = View.VISIBLE
        } else {
            binding.urlTestView.visibility = View.VISIBLE
            binding.urlTestProgressView.visibility = View.GONE
        }
    }
}