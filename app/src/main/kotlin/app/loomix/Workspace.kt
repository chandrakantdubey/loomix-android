package app.loomix

import java.net.URI

internal sealed interface Proposal {
    data class Plan(val steps: List<String>) : Proposal
    data class Highlight(val text: String) : Proposal
    data class Source(val url: String) : Proposal
}

private val bullet = Regex("""^\s*(?:[0-9]{1,2}[.)]|[-*•])\s+(.{1,240})$""")
private val emphasis = Regex("""\*\*([^*\n]{1,200})\*\*""")
private val link = Regex("""https://[^\s<>"*()]+""")

internal fun proposals(reply: String): List<Proposal> = buildList {
    val lines = reply.lines().mapNotNull { bullet.matchEntire(it)?.groupValues?.get(1) }
    if (lines.size in 2..12) add(Proposal.Plan(lines.map { it.replace("**", "").trim() }))
    emphasis.find(reply)?.let { add(Proposal.Highlight(it.groupValues[1])) }
    link.findAll(reply).map { it.value.trimEnd('.', ',', '!', '?', '।', ']') }
        .filter { it.length <= 512 && safeSource(it) }.distinct().take(3)
        .forEach { add(Proposal.Source(it)) }
}

internal fun safeSource(value: String): Boolean {
    val url = runCatching { URI(value) }.getOrNull() ?: return false
    val host = url.host ?: return false
    return url.scheme == "https" && url.userInfo == null && url.port == -1 &&
        host.contains('.') && host.last().isLetter() && !host.endsWith(".local", true)
}

internal data class Worksheet(val lines: List<String>, val completed: Set<Int> = emptySet()) {
    fun toggle(i: Int) = if (i !in lines.indices) this else copy(
        completed = if (i in completed) completed - i else completed + i,
    )

    fun edit(i: Int, value: String) = if (i !in lines.indices || value.length > 240) this else
        copy(lines = lines.toMutableList().apply { this[i] = value })

    fun summary() = lines.mapIndexedNotNull { i, line ->
        if (line.isBlank()) null else (if (i in completed) "✓ " else "• ") + line
    }.joinToString("\n")
}
