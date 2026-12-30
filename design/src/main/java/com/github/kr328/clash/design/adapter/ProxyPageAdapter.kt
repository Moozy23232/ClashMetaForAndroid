package com.github.kr328.clash.design.adapter

import android.os.Parcelable
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.component.ProxyPageFactory
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState
import com.github.kr328.clash.design.model.ProxyPageState
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.ui.Surface
import com.github.kr328.clash.design.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProxyPageAdapter(
    private val surface: Surface,
    private val config: ProxyViewConfig,
    private val adapters: List<ProxyAdapter>,
    /** Extra top clearance, e.g. for the offline-preview notice line. */
    private val extraTopPx: Int = 0,
    private val stateChanged: (Int) -> Unit,
) : RecyclerView.Adapter<ProxyPageFactory.Holder>() {
    private val factory = ProxyPageFactory(config)
    private var parent: RecyclerView? = null

    val states = List(adapters.size) { ProxyPageState() }
    private val scrollPositions = arrayOfNulls<Parcelable>(adapters.size)

    suspend fun updateAdapter(
        position: Int,
        proxies: List<Proxy>,
        selectable: Boolean,
        parent: ProxyState,
        links: Map<String, ProxyState>
    ) {
        val states = withContext(Dispatchers.Default) {
            proxies.map {
                val link = if (it.isGroup) links[it.name] else null

                ProxyViewState(config, it, parent, link)
            }
        }

        withContext(Dispatchers.Main) {
            adapters[position].apply {
                this.selectable = selectable
                this.swapDataSet(this::states, states, false)
            }

            requestRedrawVisible()
        }
    }

    internal fun source(group: Int) = adapters[group]

    internal fun locate(group: Int, current: String): Boolean {
        val index = adapters[group].states.indexOfFirst { it.proxy.name == current }
        if (index < 0) return false
        val page = parent?.findViewHolderForAdapterPosition(group) as? ProxyPageFactory.Holder ?: return false
        (page.recyclerView.layoutManager as GridLayoutManager).scrollToPositionWithOffset(index, 0)
        return true
    }

    fun markNodeTesting(position: Int, name: String) {
        adapters.getOrNull(position)?.markNodeTesting(name)
    }

    fun requestRedrawVisible() {
        factory.fromRoot(parent?.firstVisibleView ?: return)
            .recyclerView.invalidateChildren()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProxyPageFactory.Holder {
        val holder = factory.newInstance()

        val toolbarHeight = config.context.getPixels(R.dimen.toolbar_height)
        val tabHeight = config.context.getPixels(R.dimen.tab_layout_height)

        holder.recyclerView.bindInsets(
            surface,
            toolbarHeight + tabHeight + extraTopPx,
            config.context.getPixels(R.dimen.dash_fab_clearance),
            config.context.getPixels(R.dimen.dash_page_padding)
        )
        holder.recyclerView.addScrolledToBottomObserver { view, bottom ->
            val position = view.position
            val state = states.getOrNull(position) ?: return@addScrolledToBottomObserver

            if (state.bottom != bottom) {
                state.bottom = bottom

                stateChanged(position)
            }
        }

        return holder
    }

    override fun onBindViewHolder(holder: ProxyPageFactory.Holder, position: Int) {
        val list = holder.recyclerView
        if (list.position == position && list.adapter === adapters[position]) return
        saveScroll(list)
        list.position = position
        list.swapAdapter(adapters[position], true)
        val manager = list.layoutManager as GridLayoutManager
        val saved = scrollPositions[position]
        if (saved != null) manager.onRestoreInstanceState(saved)
        else manager.scrollToPositionWithOffset(0, 0)
    }

    private fun saveScroll(list: RecyclerView) {
        if (list.position in scrollPositions.indices && list.childCount > 0) {
            scrollPositions[list.position] = list.layoutManager?.onSaveInstanceState()
        }
    }

    override fun onViewRecycled(holder: ProxyPageFactory.Holder) {
        saveScroll(holder.recyclerView)
        holder.recyclerView.position = RecyclerView.NO_POSITION
        holder.recyclerView.adapter = null
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int {
        return adapters.size
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        this.parent = recyclerView

        recyclerView.isFocusable = false
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        this.parent = null
    }


    private var RecyclerView.position: Int
        get() {
            return tag as? Int ?: -1
        }
        set(value) {
            tag = value
        }
}
