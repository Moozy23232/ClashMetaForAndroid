package com.github.kr328.clash.util

import com.github.kr328.clash.core.model.Proxy
import java.io.File

/**
 * Offline preview of the active profile's proxy groups, parsed directly
 * from its config.yaml while the Clash core is stopped (FlClash shows
 * nodes offline too). This is a deliberately minimal, tolerant YAML
 * reader: it only extracts `proxies:` name/type and `proxy-groups:`
 * name/type/proxies/use. Anything it cannot understand is skipped, and
 * any failure yields an empty list so the UI falls back to the normal
 * empty state instead of crashing. No delay/selection state is faked:
 * delay is 0 (untested) and nothing is marked selected.
 */
data class OfflineGroup(
    val name: String,
    val type: String,
    val members: List<Proxy>,
)

private class RawItem {
    var name: String? = null
    var type: String? = null
    val lists = mutableMapOf<String, MutableList<String>>()
}

private val BUILTINS = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE")
private const val MAX_CONFIG_BYTES = 8L * 1024 * 1024

/** Read + parse [file]; empty list on any problem (missing/encrypted/etc). */
fun loadOfflineGroups(file: File, providerHint: String): List<OfflineGroup> {
    return try {
        if (!file.isFile || file.length() == 0L || file.length() > MAX_CONFIG_BYTES)
            return emptyList()

        parseOfflineGroups(file.readText(Charsets.UTF_8), providerHint)
    } catch (e: Exception) {
        emptyList()
    }
}

fun parseOfflineGroups(text: String, providerHint: String): List<OfflineGroup> {
    val proxies = mutableListOf<RawItem>()
    val groups = mutableListOf<RawItem>()

    try {
        parseSections(text, proxies, groups)
    } catch (e: Exception) {
        return emptyList()
    }

    // Share the declared strings within this preview only. Each membership
    // still gets its own Proxy because isGroup is mutable.
    fun index(items: List<RawItem>): Map<String, RawItem> = buildMap {
        for (item in items) {
            val name = item.name
            if (!name.isNullOrEmpty()) put(name, item)
        }
    }
    val byName = index(proxies)
    val groupsByName = index(groups)

    fun member(name: String): Proxy {
        val group = groupsByName[name]
        val definition = group ?: byName[name]
        val title = definition?.name ?: name
        val type = if (definition != null) definition.type.orEmpty() else if (name in BUILTINS) name else ""
        return Proxy(title, title, type, type, delay = 0, isGroup = group != null)
    }

    val result = mutableListOf<OfflineGroup>()
    for (item in groups) {
        val name = item.name?.takeIf { it.isNotEmpty() } ?: continue
        val names = item.lists["proxies"].orEmpty()
        val members = ArrayList<Proxy>(names.size)
        for (entry in names) if (entry.isNotEmpty()) members.add(member(entry))

        val use = item.lists["use"].orEmpty().filter { it.isNotEmpty() }
        if (members.isEmpty() && use.isNotEmpty()) {
            // Provider nodes only exist once the core loads the provider;
            // show a placeholder instead of inventing node names.
            members += Proxy(
                name = providerHint, title = providerHint,
                subtitle = use.joinToString(", "),
                type = "", delay = 0, isGroup = false
            )
        }

        result += OfflineGroup(name, item.type.orEmpty(), members)
    }

    if (result.isEmpty() && byName.isNotEmpty()) {
        // Config without proxy-groups: the core would expose GLOBAL.
        val members = byName.keys.map { member(it) } + member("DIRECT")
        result += OfflineGroup("GLOBAL", "select", members)
    }

    return result
}

private fun parseSections(text: String, proxies: MutableList<RawItem>, groups: MutableList<RawItem>) {
    var section: String? = null
    var item: RawItem? = null
    var itemIndent = -1
    var fieldIndent = -1
    var listKey: String? = null

    fun target(): MutableList<RawItem>? = when (section) {
        "proxies" -> proxies
        "proxy-groups" -> groups
        else -> null
    }

    for (rawLine in logicalLines(text)) {
        // Indented values and sequence items can't open a new top-level section.
        // Skip rule lists without creating a trimmed copy of every rule.
        if (section == null && (rawLine.startsWith(' ') || rawLine.startsWith('\t') ||
            rawLine.startsWith('-'))) continue
        val line = stripComment(rawLine)
        if (line.isBlank()) continue

        var indent = 0
        for (c in line) {
            when (c) {
                ' ' -> indent++
                '\t' -> indent += 2
                else -> break
            }
        }
        val content = line.trim()

        if (indent == 0 && !content.startsWith("-")) {
            val field = splitField(content)
            if (field == null) {
                section = null
                item = null
                continue
            }
            val (key, value) = field
            section = key.takeIf { it == "proxies" || it == "proxy-groups" }
            item = null
            itemIndent = -1
            fieldIndent = -1
            listKey = null

            // Flow style on one line: proxies: [{name: a, type: ss}, ...]
            if (section != null && value.startsWith("[")) {
                for (entry in splitFlow(flowBody(value))) {
                    val parsed = parseFlowItem(entry) ?: continue
                    target()?.add(parsed)
                }
            }
            continue
        }

        val sink = target() ?: continue

        if (content == "-" || content.startsWith("- ")) {
            val rest = content.removePrefix("-").trim()

            // Nested scalar list entry (group members / use), which may be
            // indentless (same indent as the field, deeper than the item).
            if (item != null && listKey != null && indent > itemIndent &&
                !rest.startsWith("{") && splitField(rest) == null
            ) {
                val scalar = unquote(rest)
                if (scalar.isNotEmpty())
                    item.lists.getOrPut(listKey) { mutableListOf() } += scalar
                continue
            }

            if (itemIndent == -1 || indent <= itemIndent) {
                itemIndent = indent
                fieldIndent = indent + 2
                listKey = null
                item = RawItem().also { sink += it }

                when {
                    rest.isEmpty() -> Unit
                    rest.startsWith("{") -> parseFlowItem(rest)?.let {
                        item.name = it.name
                        item.type = it.type
                        item.lists.putAll(it.lists)
                    }
                    else -> listKey = applyField(item, rest)
                }
            }
            continue
        }

        // Regular field line inside the current item. Only the item's own
        // field level counts; deeper lines belong to nested maps
        // (ws-opts, health-check, ...) and must not overwrite name/type.
        val current = item ?: continue
        if (fieldIndent == -1) fieldIndent = indent
        if (indent != fieldIndent) continue

        listKey = applyField(current, content)
    }
}

/** Apply one `key: value` field; returns the list key awaiting entries. */
private fun applyField(item: RawItem, content: String): String? {
    val (key, rawValue) = splitField(content) ?: return null
    val value = rawValue.trim()

    if (key == "proxies" || key == "use") {
        if (value.startsWith("[")) {
            val entries = item.lists.getOrPut(key) { mutableListOf() }
            for (part in splitFlow(flowBody(value))) {
                val text = unquote(part)
                if (text.isNotEmpty()) entries.add(text)
            }
            return null
        }
        return key // block list entries follow
    }

    when (key) {
        "name" -> item.name = unquote(stripAnchor(value))
        "type" -> item.type = unquote(stripAnchor(value))
    }
    return null
}

/** Body of a flow list, tolerant of a missing closing bracket. */
private fun flowBody(value: String): String =
    value.trim().removePrefix("[").removeSuffix("]")

private fun parseFlowItem(entry: String): RawItem? {
    val body = entry.trim().removeSurrounding("{", "}").trim()
    if (body.isEmpty()) return null

    val item = RawItem()
    for (part in splitFlow(body)) {
        applyField(item, part.trim())
    }
    return item.takeIf { it.name != null || it.type != null || it.lists.isNotEmpty() }
}

/** Split `key: value` / `key:`; null when the text is not a field. */
private fun splitField(content: String): Pair<String, String>? {
    var inSingle = false
    var inDouble = false

    for (i in content.indices) {
        val c = content[i]
        when {
            c == '\'' && !inDouble -> inSingle = !inSingle
            c == '"' && !inSingle && (i == 0 || content[i - 1] != '\\') ->
                inDouble = !inDouble
            c == ':' && !inSingle && !inDouble &&
                (i == content.lastIndex || content[i + 1] == ' ') -> {
                val key = unquote(content.substring(0, i).trim())
                if (key.isEmpty() || key.contains(' ') && key != "proxy-groups")
                    return null
                return key to content.substring(i + 1).trim()
            }
        }
    }
    return null
}

/** Split a flow collection body on top-level commas. */
private fun splitFlow(body: String): List<String> {
    val parts = mutableListOf<String>()
    var depth = 0
    var inSingle = false
    var inDouble = false
    var start = 0

    fun addPart(begin: Int, end: Int) {
        var left = begin
        var right = end
        while (left < right && body[left].isWhitespace()) left++
        while (right > left && body[right - 1].isWhitespace()) right--
        if (left < right) parts.add(body.substring(left, right))
    }

    for (i in body.indices) {
        val c = body[i]
        when {
            c == '\'' && !inDouble -> inSingle = !inSingle
            c == '"' && !inSingle && (i == 0 || body[i - 1] != '\\') ->
                inDouble = !inDouble
            inSingle || inDouble -> Unit
            c == '{' || c == '[' -> depth++
            c == '}' || c == ']' -> depth--
            c == ',' && depth == 0 -> {
                addPart(start, i)
                start = i + 1
            }
        }
    }
    addPart(start, body.length)
    return parts
}

private fun stripAnchor(value: String): String {
    // `name: &anchor value` / `name: *alias` (alias value unknown offline)
    if (value.startsWith("*")) return ""
    if (value.startsWith("&")) return value.substringAfter(' ', "").trim()
    return value
}

private fun unquote(value: String): String {
    val v = value.trim()
    if (v.length >= 2 && v.first() == '\'' && v.last() == '\'')
        return v.substring(1, v.lastIndex).replace("''", "'")
    if (v.length >= 2 && v.first() == '"' && v.last() == '"')
        return v.substring(1, v.lastIndex)
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\t", "\t")
    return v
}

private fun stripComment(line: String): String {
    if ('#' !in line) return line
    var inSingle = false
    var inDouble = false

    for (i in line.indices) {
        val c = line[i]
        when {
            c == '\'' && !inDouble -> inSingle = !inSingle
            c == '"' && !inSingle && (i == 0 || line[i - 1] != '\\') ->
                inDouble = !inDouble
            c == '#' && !inSingle && !inDouble &&
                (i == 0 || line[i - 1] == ' ' || line[i - 1] == '\t') ->
                return line.substring(0, i).trimEnd()
        }
    }
    return line
}

/** Join lines while flow brackets are unbalanced (multi-line flow style). */
private fun logicalLines(text: String): Sequence<String> = sequence {
    var pending: StringBuilder? = null
    var joined = 0
    val brackets = FlowBalance()

    for (line in text.lineSequence()) {
        val current = pending
        if (current == null) {
            if (('[' in line || '{' in line) && brackets.scan(line) > 0) {
                pending = StringBuilder(line)
                joined = 0
            } else {
                yield(line)
            }
        } else {
            val offset = current.length
            current.append(' ').append(line.trim())
            joined++
            if (joined >= 50 || brackets.scan(current, offset) <= 0) {
                yield(current.toString())
                pending = null
            }
        }
    }
    pending?.let { yield(it.toString()) }
}

// A multiline group can occupy up to 50 continuation lines. Inspect only the
// suffix just appended, preserving quote state and the leading joining space.
private class FlowBalance {
    private var depth = 0
    private var inSingle = false
    private var inDouble = false

    fun scan(line: CharSequence, offset: Int = 0): Int {
        if (offset == 0) {
            depth = 0
            inSingle = false
            inDouble = false
        }
        for (i in offset until line.length) {
            val c = line[i]
            when {
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle && (i == 0 || line[i - 1] != '\\') ->
                    inDouble = !inDouble
                inSingle || inDouble -> Unit
                c == '{' || c == '[' -> depth++
                c == '}' || c == ']' -> depth--
            }
        }
        return depth
    }
}

// Only count literal entries of the imported file. This is not the core's expanded rule set.
internal data class ProfileCounts(val groups: Int?, val proxies: Int?, val rules: Int?, val providers: Int?)

internal fun readProfileCounts(file: File): ProfileCounts? = try {
    val length = file.length()
    val stamp = file.lastModified()
    if (!file.isFile || length !in 1..MAX_CONFIG_BYTES) null
    else file.inputStream().buffered().use { source ->
        // Bound a racing rewrite as well as the initial stat. Never parse a truncated document.
        val bytes = ByteArray(length.toInt())
        java.io.DataInputStream(source).readFully(bytes)
        if (source.read() != -1 || file.length() != length || file.lastModified() != stamp) null
        else profileCounts(bytes.toString(Charsets.UTF_8))
    }
} catch (_: Exception) {
    null
}

/** Count entries as they arrive. Do not retain every rule or second-level property. */
private class SectionCount(private val mapping: Boolean) {
    private val brackets = FlowBalance()
    private var indent = -1
    private var flow = false
    private var valid = true
    private var entries = 0
    private val keys = mutableSetOf<String>()
    val count: Int? get() = if (valid && indent >= 0) entries else null

    fun add(line: String) {
        if (!valid) return
        val depth = line.indexOfFirst { !it.isWhitespace() }
        if (depth < 0 || flow) {
            valid = false
            return
        }
        if (indent < 0) {
            indent = depth
            flow = line[depth] == (if (mapping) '{' else '[')
            if (flow) {
                valid = readFlow(line.substring(depth))
                return
            }
        }
        // An alias, a scalar block, or an unrecognised shape is unknown, never zero.
        if (depth < indent || brackets.scan(line) != 0) {
            valid = false
        } else if (depth == indent) {
            valid = if (mapping) uniqueKey(line.substring(depth))
                else line.startsWith("- ", depth) || (line.length == depth + 1 && line[depth] == '-')
            if (valid) entries++
        }
    }

    private fun uniqueKey(content: String): Boolean {
        val key = splitField(content)?.first ?: return false
        return key != "<<" && keys.add(key)
    }

    private fun readFlow(value: String): Boolean {
        if (!value.endsWith(if (mapping) "}" else "]") || brackets.scan(value) != 0) return false
        val body = value.substring(1, value.lastIndex)
        if (body.isBlank()) return true
        val values = splitFlow(body)
        entries = values.size
        return values.isNotEmpty() && (!mapping || values.all(::uniqueKey))
    }
}

internal fun profileCounts(text: String): ProfileCounts? {
    if (text.count { it == '\n' } > 150_000) return null
    val sequences = setOf("proxy-groups", "proxies", "rules")
    val maps = setOf("proxy-providers", "rule-providers")
    val sections = mutableMapOf<String, SectionCount>()
    var current: SectionCount? = null
    for (raw in logicalLines(text)) {
        val line = stripComment(raw).trimEnd()
        if (line.isBlank() || line == "---" || line == "...") continue
        if (!line.first().isWhitespace() && !line.startsWith("-")) {
            current = null
            val (name, value) = splitField(line) ?: return null
            if (name == "<<") return null
            if (name !in sequences && name !in maps) continue
            if (name in sections) return null
            val section = SectionCount(mapping = name in maps)
            sections[name] = section
            if (value.isBlank()) current = section else section.add(value)
        } else current?.add(line)
    }
    if (sections.isEmpty()) return null

    fun count(name: String): Int? = if (name in sections) sections.getValue(name).count else 0
    val proxySources = count("proxy-providers")
    val ruleSources = count("rule-providers")
    val providers = if (proxySources != null && ruleSources != null) proxySources + ruleSources else null
    return ProfileCounts(count("proxy-groups"), count("proxies"), count("rules"), providers)
}
