package com.github.kr328.clash.design.model

import com.github.kr328.clash.core.model.Proxy

/** A whitespace separated AND query. Each token may match a different field. */
internal class ProxyQuery(text: String) {
    private val terms = text.trim().split(spaces).filter { it.isNotEmpty() }.distinct()
    val isEmpty get() = terms.isEmpty()

    fun matches(proxy: Proxy) = terms.all { term ->
        proxy.name.contains(term, ignoreCase = true) || proxy.type.contains(term, ignoreCase = true) ||
            proxy.title.contains(term, ignoreCase = true) || proxy.subtitle.contains(term, ignoreCase = true)
    }

    private companion object {
        val spaces = Regex("[\\s\\p{Z}]+")
    }
}
