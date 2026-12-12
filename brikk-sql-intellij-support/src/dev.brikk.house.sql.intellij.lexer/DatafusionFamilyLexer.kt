package dev.brikk.house.sql.intellij.lexer

import com.intellij.lexer.Lexer
import com.intellij.sql.dialects.postgres.PgLexer
import com.intellij.sql.psi.SqlTokens
import dev.brikk.house.sql.intellij.dialect.DatafusionIdeProfile

/** Small token differences; literals, comments and their authored ranges stay with the PG lexer. */
public class DatafusionFamilyLexer(private val profile: DatafusionIdeProfile) : MaskingSqlLexer(PgLexer()) {
    override fun rule(base: Lexer, upper: String): Boolean {
        when {
            dollarString(base) -> return true
            NUMBERED_PARAMETER.matches(base.tokenText) -> emitAs(base, SqlTokens.SQL_EXTERNAL_PARAM)
            profile == DatafusionIdeProfile.DATAFUSION && upper == "^" -> emitAs(base, SqlTokens.PG_OP_BITWISE_XOR)
            lastMeaningful in NAMED_ARG_PREDECESSORS && upper.firstOrNull()?.isLetter() == true && followedByNamedArrow(base) ->
                emitAs(base, SqlTokens.SQL_IDENT)
            upper == "QUALIFY" -> emitAs(base, SqlTokens.SQL_KEYWORD_TOKEN)
            else -> return false
        }
        return true
    }

    /** The formatter must not insert whitespace between a dollar string's delimiters and body. */
    private fun dollarString(base: Lexer): Boolean {
        val delimiter = base.tokenText
        if (!DOLLAR_TAG.matches(delimiter)) return false
        val close = indexOfInRange(base.bufferSequence, delimiter, base.tokenEnd, base.bufferEnd)
        if (close < 0) return false
        val end = close + delimiter.length
        while (base.tokenType != null && base.tokenStart < end) base.advance()
        span(base, SqlTokens.SQL_STRING_TOKEN, "LITERAL")
        return true
    }

    /** Keywords such as `limit` can label native arguments, including across comments. */
    private fun followedByNamedArrow(base: Lexer): Boolean {
        val position = base.currentPosition
        return try {
            base.advance()
            while (base.tokenType != null && (base.tokenText.isBlank() || base.tokenType in SqlTokens.COMMENT_TOKENS)) base.advance()
            base.tokenType != null && base.tokenText == "=>"
        } finally {
            base.restore(position)
        }
    }

    private companion object {
        val DOLLAR_TAG = Regex("\\$(?:[A-Za-z_][A-Za-z_0-9]*)?\\$")
        val NUMBERED_PARAMETER = Regex("\\$[1-9][0-9]*")
        val NAMED_ARG_PREDECESSORS = setOf("(", ",")

        fun indexOfInRange(buffer: CharSequence, target: String, from: Int, end: Int): Int {
            val lastStart = end - target.length
            for (i in from..lastStart) {
                if (buffer.regionMatches(i, target, 0, target.length)) return i
            }
            return -1
        }
    }
}
