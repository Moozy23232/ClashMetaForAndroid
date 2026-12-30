package com.github.kr328.clash

import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.util.ProxyGroupReads
import com.github.kr328.clash.util.performDelayTest
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

class ProxyActivity : BaseActivity<ProxyDesign>() {
    private val groupReads = ProxyGroupReads(this)

    override fun onStop() {
        groupReads.stop()
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (design?.closeSearch() != true) super.onBackPressed()
    }

    override suspend fun main() {
        val mode = withClash { queryOverride(Clash.OverrideSlot.Session).mode }
        val names = withClash { queryProxyGroupNames(uiStore.proxyExcludeNotSelectable) }
        val states = List(names.size) { ProxyState("?") }
        val unorderedStates = names.indices.map { names[it] to states[it] }.toMap()

        val design = ProxyDesign(
            this,
            mode,
            names,
            uiStore
        )

        setContentDesign(design)

        design.requests.send(ProxyDesign.Request.ReloadAll)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ActivityStart -> if (activityStarted && groupReads.interrupted) {
                            design.requests.trySend(ProxyDesign.Request.ReloadAll)
                        }
                        Event.ClashStop, Event.ServiceRecreated -> {
                            groupReads.stop()
                            design.cancelTests()
                        }
                        Event.ProfileLoaded -> {
                            groupReads.stop()
                            design.cancelTests()
                            val newNames = withClash {
                                queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                            }

                            if (newNames != names) {
                                startActivity(ProxyActivity::class.intent)

                                finish()
                            } else design.requests.trySend(ProxyDesign.Request.ReloadAll)
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        ProxyDesign.Request.ReLaunch -> {
                            startActivity(ProxyActivity::class.intent)

                            finish()
                        }
                        ProxyDesign.Request.ReloadAll -> {
                            val sort = uiStore.proxySort
                            groupReads.refresh(states, visible = {
                                activityStarted && !isFinishing && clashRunning
                            }, query = { index ->
                                withClash { queryProxyGroup(names[index], sort) }
                            }) { index, group ->
                                design.updateGroup(index, group.proxies, group.type == "Selector",
                                    states[index], unorderedStates)
                            }
                        }
                        is ProxyDesign.Request.Select -> {
                            if (states[it.index].now == it.name) return@onReceive
                            if (withClash { patchSelector(names[it.index], it.name) }) {
                                groupReads.selected(it.index)
                                states[it.index].now = it.name
                            }

                            design.requestRedrawVisible()
                        }
                        is ProxyDesign.Request.UrlTest -> {
                            val request = it
                            if (request.index !in names.indices || !clashRunning) return@onReceive
                            launch {
                                design.performDelayTest(request, names[request.index], states[request.index],
                                    unorderedStates, uiStore) { !isFinishing && clashRunning }
                            }
                        }
                        is ProxyDesign.Request.PatchMode -> {
                            design.showModeSwitchTips()

                            withClash {
                                val o = queryOverride(Clash.OverrideSlot.Session)

                                o.mode = it.mode

                                patchOverride(Clash.OverrideSlot.Session, o)
                            }
                        }
                    }
                }
            }
        }
    }
}
