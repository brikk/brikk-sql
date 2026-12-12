package dev.brikk.house.sql.intellij.lexer

import com.intellij.openapi.progress.ProgressManager
import com.intellij.util.text.ImmutableCharSequence
import dev.brikk.house.sql.parser.SqlScriptSnapshot
import dev.brikk.house.sql.parser.SqlStatementRange

/**
 * The [dialect]'s statement ranges of `[origin, end)` of [text], with absolute offsets, read lazily
 * a window at a time: a lookup reads only up to the statement it asks for. A window short of the
 * end is read with `SqlScriptSnapshot.parsePrefix`, which keeps only ranges the rest of the text
 * cannot change; core starts every statement afresh, so ranges read from a statement start are
 * those of the whole text. Safe for concurrent use.
 */
internal class CoreStatements private constructor(
    private val text: CharSequence,
    private val end: Int,
    private val dialect: String,
    val origin: Int,
    private val baseOffset: Int,
) {
    constructor(text: CharSequence, end: Int, dialect: String, origin: Int = 0) : this(
        text = snapshot(text, origin, end),
        end = end,
        dialect = dialect,
        origin = origin,
        baseOffset = if (isImmutable(text)) 0 else origin,
    )

    private val ranges = ArrayList<SqlStatementRange>()
    private var readTo = origin

    /** The range holding [offset], which must lie in `[origin, end)`, or null outside them. */
    @Synchronized
    fun rangeAt(offset: Int): SqlStatementRange? {
        if (offset < origin || offset >= end) return null
        while (readTo <= offset) readWindow()
        val index = ranges.binarySearch { if (it.end <= offset) -1 else if (it.start > offset) 1 else 0 }
        return ranges.getOrNull(index)
    }

    private fun readWindow() {
        var window = WINDOW
        while (true) {
            val to = if (end - readTo <= window) end else readTo + window
            val from = readTo
            val slice = text.subSequence(from - baseOffset, to - baseOffset).toString()
            // A window short of the end proves only what the text after it cannot change.
            val complete = if (to == end) SqlScriptSnapshot.parse(slice, dialect, ProgressManager::checkCanceled).statements
            else SqlScriptSnapshot.parsePrefix(slice, dialect, ProgressManager::checkCanceled)
            if (complete.isNotEmpty()) {
                complete.mapTo(ranges) { it.copy(start = from + it.start, end = from + it.end, terminator = it.terminator?.let { t -> from + t }, dataEnd = it.dataEnd?.let { d -> from + d }) }
                readTo = ranges.last().end
                check(readTo > from) { "Core read no statement from $from" }
                return
            }
            check(to < end) { "Core read no statement in [$from, $end)" }
            window = if (window >= end) end else window * 2
        }
    }

    private fun matchesIdentity(candidate: CharSequence, end: Int, dialect: String): Boolean =
        dialect == this.dialect && end == this.end && origin == 0 && candidate === this.text

    private fun matchesContent(candidate: CharSequence, end: Int, dialect: String): Boolean =
        dialect == this.dialect && end == this.end && origin == 0 && contentMatchesPrefix(candidate, this.text, end)

    companion object {
        private val lock = Any()

        @Volatile
        private var recent: List<CoreStatements> = emptyList()

        /**
         * The ranges of `[0, end)` of [text], shared by the lexer and parser passes over the same
         * text (by content), so a parse reads core once.
         */
        fun of(text: CharSequence, end: Int, dialect: String): CoreStatements {
            val candidates = recent
            // Compare and snapshot outside the global lock: both can scan the whole script.
            val found = candidates.firstOrNull { it.matchesIdentity(text, end, dialect) }
                ?: candidates.firstOrNull { it.matchesContent(text, end, dialect) }
            if (found != null && candidates.first() === found) return found
            val candidate = found ?: CoreStatements(text, end, dialect)
            synchronized(lock) {
                val current = recent
                val result = current.firstOrNull { it.matchesIdentity(text, end, dialect) } ?: candidate
                recent = (listOf(result) + current.filter { it !== result }).take(SHARED)
                return result
            }
        }
    }
}

private fun isImmutable(text: CharSequence): Boolean =
    text is String || text is ImmutableCharSequence

private fun snapshot(text: CharSequence, origin: Int, end: Int): CharSequence = when {
    isImmutable(text) -> text
    origin >= end -> ""
    else -> text.subSequence(origin, end).toString()
}

private fun contentMatchesPrefix(a: CharSequence, b: CharSequence, length: Int): Boolean {
    if (a.length < length || b.length < length) return false
    if (length > 0 && a[length - 1] != b[length - 1]) return false
    return a.regionMatches(0, b, 0, length)
}

private const val WINDOW = 4096
private const val SHARED = 2
