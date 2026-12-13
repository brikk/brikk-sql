package dev.brikk.house.sql

import dev.brikk.house.sql.ast.Expression
import dev.brikk.house.sql.dialects.Dialects
import dev.brikk.house.sql.parser.ErrorLevel
import dev.brikk.house.sql.parser.ParseError
import dev.brikk.house.sql.parser.Parser
import dev.brikk.house.sql.parser.parseOne
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ParserSmallStackSafetyTest {

    private fun <T> runOnSmallStack(stackBytes: Long = 512L * 1024L, block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        val thread = Thread(
            null,
            {
                try {
                    result = block()
                } catch (t: Throwable) {
                    failure = t
                }
            },
            "parser-small-stack-test",
            stackBytes,
        )
        thread.start()
        thread.join(30_000L)
        assertFalse(thread.isAlive, "Small-stack parser thread did not finish in time")
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun unbracketedDeepFormsFailWithParseErrorOn512KiBStack() {
        runOnSmallStack(512L * 1024L) {
            for (sql in listOf(
                "SELECT " + "NOT ".repeat(500) + "x",
                "SELECT " + "CASE WHEN ".repeat(300) + "1" + " THEN 1 END".repeat(300),
                "SELECT x" + " AT TIME ZONE 'UTC'".repeat(500),
                "SELECT CAST(x AS " + "ARRAY<".repeat(300) + "INT" + ">".repeat(300) + ")",
            )) {
                val error = assertFailsWith<ParseError> { parseOne(sql) }
                val info = error.errors.single()
                assertEquals("Nesting too deep", info.description)
                assertNotNull(info.line)
                assertNotNull(info.col)
                assertNotNull(info.start)
                assertNotNull(info.end)
            }
        }
    }

    @Test
    fun bracketedNestingWithinTokenLimitNeverThrowsStackOverflowOn512KiBStack() {
        runOnSmallStack(512L * 1024L) {
            for (depth in listOf(100, 128)) {
                val sql = "SELECT\n" + "(".repeat(depth) + "1" + ")".repeat(depth)
                try {
                    parseOne(sql)
                } catch (error: ParseError) {
                    val info = error.errors.single()
                    assertEquals("Nesting too deep", info.description)
                    assertEquals(2, info.line)
                    assertNotNull(info.col)
                    assertNotNull(info.start)
                    assertNotNull(info.end)
                    assertTrue(info.highlight == "(" || info.highlight == "1" || info.highlight == ")")
                }
            }
        }
    }

    @Test
    fun dialectRecursiveOverridesEnforceBudgetOn512KiBStack() {
        runOnSmallStack(512L * 1024L) {
            for ((dialect, sql) in listOf(
                Dialects.TRINO to ("SELECT x" + " AT LOCAL".repeat(200)),
                Dialects.TRINO to ("SELECT x" + " AT LOCAL".repeat(4_000)),
                Dialects.CLICKHOUSE to ("SELECT x" + " AT LOCAL".repeat(200)),
                Dialects.CLICKHOUSE to ("EXPLAIN ANALYZE ".repeat(200) + "SELECT 1"),
                Dialects.CLICKHOUSE to ("CREATE HANDLER h URL 'http://example.com' AS ".repeat(200) + "SELECT 1"),
                Dialects.DUCKDB to ("PREPARE p AS ".repeat(200) + "SELECT 1"),
                Dialects.DUCKDB to ("PREPARE p AS ".repeat(4_000) + "SELECT 1"),
                Dialects.DUCKDB to ("EXPLAIN PREPARE p AS ".repeat(100) + "SELECT 1"),
                Dialects.DATAFUSION to ("EXPLAIN ".repeat(200) + "SELECT 1"),
                Dialects.DATAFUSION to ("PREPARE p AS ".repeat(200) + "SELECT 1"),
                Dialects.SPICE to ("EXPLAIN ".repeat(200) + "SELECT 1"),
                Dialects.SPICE to ("PREPARE p AS ".repeat(200) + "SELECT 1"),
            )) {
                val error = assertFailsWith<ParseError> { dialect.parseOne(sql) }
                val info = error.errors.single()
                assertEquals("Nesting too deep", info.description)
                assertNotNull(info.line)
                assertNotNull(info.col)
                assertNotNull(info.start)
                assertNotNull(info.end)
            }
        }
    }

    @Test
    fun stackOverflowInsideTryParseReturnsStructuredParseErrorAndRestoresParserState() {
        var triggerOverflow = true
        val parser = object : Parser(errorLevel = ErrorLevel.RAISE) {
            override fun parseStatement(): Expression? {
                if (triggerOverflow) {
                    tryParse({ recurseToOverflow(0) })
                }
                return super.parseStatement()
            }

            private fun recurseToOverflow(depth: Int): Expression? =
                if (depth < 0) null else recurseToOverflow(depth + 1)
        }

        val sql = "SELECT 1"
        val tokens = Dialects.BASE.tokenize(sql)
        val error = runOnSmallStack(512L * 1024L) {
            assertFailsWith<ParseError> { parser.parse(tokens, sql) }
        }
        val info = error.errors.single()
        assertEquals("Nesting too deep", info.description)
        assertEquals(1, info.line)
        assertNotNull(info.col)
        assertNotNull(info.start)
        assertNotNull(info.end)
        assertEquals(ErrorLevel.RAISE, parser.errorLevel)

        triggerOverflow = false
        val recovered = parser.parse(tokens, sql)
        assertEquals(1, recovered.size)
        assertEquals(ErrorLevel.RAISE, parser.errorLevel)
    }
}
