package dev.brikk.house.sql

import dev.brikk.house.sql.ast.Select
import dev.brikk.house.sql.dialects.Dialect
import dev.brikk.house.sql.dialects.Dialects
import dev.brikk.house.sql.parser.ErrorLevel
import dev.brikk.house.sql.parser.ParseError
import dev.brikk.house.sql.parser.ParseErrorInfo
import dev.brikk.house.sql.parser.parseOne
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ParserStackSafetyTest {

    private fun assertDepthError(
        sql: String,
        dialect: Dialect = Dialects.BASE,
        expectedLine: Int? = null,
        expectedHighlight: String? = null,
    ): ParseErrorInfo {
        val error = assertFailsWith<ParseError>("Expected ParseError for: ${sql.take(80)}") {
            dialect.parseOne(sql)
        }
        val info = error.errors.single()
        assertEquals("Nesting too deep", info.description)
        if (expectedLine != null) assertEquals(expectedLine, info.line)
        assertNotNull(info.col)
        val start = assertNotNull(info.start)
        val end = assertNotNull(info.end)
        assertTrue(start in 0 until end && end <= sql.length)
        if (expectedHighlight != null) {
            assertEquals(expectedHighlight, info.highlight)
            assertEquals(expectedHighlight, sql.substring(start, end))
        }
        return info
    }

    @Test
    fun unbracketedUnaryChainsFailWithStructuredParseError() {
        assertDepthError("SELECT\n" + "NOT ".repeat(200) + "x", expectedLine = 2, expectedHighlight = "NOT")
        assertDepthError("SELECT\n" + "- ".repeat(200) + "1", expectedLine = 2, expectedHighlight = "-")
        assertDepthError("SELECT\n" + "+ ".repeat(200) + "1", expectedLine = 2, expectedHighlight = "+")
        assertDepthError("SELECT\n" + "~ ".repeat(200) + "1", expectedLine = 2, expectedHighlight = "~")
        assertDepthError("SELECT\n" + "! ".repeat(200) + "1", dialect = Dialects.MYSQL, expectedLine = 2, expectedHighlight = "!")
        assertDepthError("SELECT\n" + "~ ".repeat(200) + "1", dialect = Dialects.POSTGRES, expectedLine = 2, expectedHighlight = "~")
        assertDepthError("SELECT\n" + "@ ".repeat(200) + "1", dialect = Dialects.DUCKDB, expectedLine = 2, expectedHighlight = "@")
    }

    @Test
    fun nestedCaseAndNoParenFunctionsFailWithStructuredParseError() {
        assertDepthError(
            "SELECT\n" + "CASE WHEN ".repeat(200) + "1" + " THEN 1 END".repeat(200),
            expectedLine = 2,
            expectedHighlight = "CASE",
        )
        assertDepthError(
            "SELECT\n" + "CASE WHEN 1 THEN ".repeat(200) + "1" + " END".repeat(200),
            expectedLine = 2,
            expectedHighlight = "CASE",
        )
        assertDepthError(
            "SELECT\n" + "CASE WHEN 1 THEN 1 ELSE ".repeat(200) + "1" + " END".repeat(200),
            expectedLine = 2,
            expectedHighlight = "CASE",
        )
        assertDepthError(
            "SELECT\n" + "IF ".repeat(200) + "1" + " THEN 1 END".repeat(200),
            expectedLine = 2,
            expectedHighlight = "IF",
        )
        assertDepthError(
            "SELECT\n" + "ANY ".repeat(200) + "1",
            expectedLine = 2,
            expectedHighlight = "ANY",
        )
        assertDepthError(
            "SELECT\n" + "CONNECT_BY_ROOT ".repeat(200) + "x",
            expectedLine = 2,
            expectedHighlight = "CONNECT_BY_ROOT",
        )
        assertDepthError(
            "SELECT\n" + "VARIADIC ".repeat(200) + "x",
            dialect = Dialects.POSTGRES,
            expectedLine = 2,
            expectedHighlight = "VARIADIC",
        )
    }

    @Test
    fun chainedAtTimeZoneAndUnbracketedExpressionRecursionFailCleanly() {
        assertDepthError(
            "SELECT x\n" + "AT TIME ZONE 'UTC' ".repeat(200),
            expectedLine = 2,
            expectedHighlight = "AT",
        )
        assertDepthError(
            "SELECT\n" + "a := ".repeat(200) + "1",
            expectedLine = 2,
            expectedHighlight = ":=",
        )
        assertDepthError(
            "SELECT CAST(x AS\n" + "ARRAY<".repeat(200) + "INT" + ">".repeat(200) + ")",
            expectedLine = 2,
            expectedHighlight = "<",
        )
        assertDepthError(
            "SELECT CAST(x AS\n" + "STRUCT<a ".repeat(200) + "INT" + ">".repeat(200) + ")",
            expectedLine = 2,
            expectedHighlight = "<",
        )
        assertDepthError(
            "SELECT INTERVAL\n" + "'1' DAY ".repeat(200),
            expectedLine = 2,
        )
        assertDepthError(
            "SELECT\n" + "INTERVAL ".repeat(200) + "1 DAY",
            expectedLine = 2,
            expectedHighlight = "INTERVAL",
        )
        assertDepthError(
            "SELECT a" + "[1]".repeat(200),
            expectedHighlight = "[",
        )
        assertDepthError(
            "SELECT SUM(x)" + " OVER ()".repeat(200),
            expectedHighlight = "OVER",
        )
        assertDepthError(
            "SELECT a" + " -> -b".repeat(200),
        )
        assertDepthError(
            "SELECT *" + " EXCEPT *".repeat(200),
            expectedHighlight = "EXCEPT",
        )
        assertDepthError(
            "SELECT " + "x FOR a IN t IF ".repeat(200) + "1",
            expectedHighlight = "IF",
        )
        assertDepthError(
            "SELECT\n" + "@ ".repeat(200) + "x",
            expectedLine = 2,
            expectedHighlight = "@",
        )
        assertDepthError(
            "SELECT\n" + "_UTF8 ".repeat(200) + "'a'",
            dialect = Dialects.MYSQL,
            expectedLine = 2,
            expectedHighlight = "_UTF8",
        )
        assertDepthError(
            "SELECT\n" + "@@a.".repeat(200) + "x",
            dialect = Dialects.MYSQL,
            expectedLine = 2,
            expectedHighlight = "@@",
        )
    }

    @Test
    fun unbracketedClauseAndStatementRecursionFailCleanly() {
        assertDepthError(
            "SELECT 1 FROM " + "SELECT 1 FROM ".repeat(200) + "t",
            expectedHighlight = "SELECT",
        )
        assertDepthError(
            "FROM ".repeat(200) + "t",
            expectedHighlight = "FROM",
        )
        assertDepthError(
            "SUMMARIZE ".repeat(200) + "t",
            dialect = Dialects.DUCKDB,
            expectedHighlight = "SUMMARIZE",
        )
        assertDepthError(
            "DESCRIBE ".repeat(200) + "t",
            expectedHighlight = "DESCRIBE",
        )
        assertDepthError(
            "SET a = ".repeat(200) + "1",
            expectedHighlight = "SET",
        )
        assertDepthError(
            "CREATE FUNCTION a ".repeat(200) + "SELECT 1",
            expectedHighlight = "CREATE",
        )
        assertDepthError(
            "FROM t INSERT INTO u ".repeat(200) + "SELECT 1",
            expectedHighlight = "FROM",
        )
        assertDepthError(
            "SELECT * FROM t0 " + (1..200).joinToString(" ") { "JOIN t$it" } + " ON 1 = 1",
        )
        assertDepthError(
            "SELECT * FROM " + "LATERAL FROM ".repeat(200) + "t",
        )
        assertDepthError(
            "SELECT * FROM JSON_TABLE(x, '$' " + "COLUMNS NESTED ".repeat(200) + "COLUMNS (a INT))",
        )
    }

    @Test
    fun dialectRecursiveOverridesEnforceRecursionBudget() {
        assertDepthError(
            "SELECT x\n" + "AT LOCAL ".repeat(200),
            dialect = Dialects.TRINO,
            expectedLine = 2,
            expectedHighlight = "AT",
        )
        assertDepthError(
            "SELECT x\n" + "AT LOCAL AT TIME ZONE 'UTC' ".repeat(100),
            dialect = Dialects.TRINO,
            expectedLine = 2,
            expectedHighlight = "AT",
        )
        assertDepthError(
            "SELECT x\n" + "AT LOCAL ".repeat(200),
            dialect = Dialects.CLICKHOUSE,
            expectedLine = 2,
            expectedHighlight = "AT",
        )
        assertDepthError(
            "SELECT x\n" + "AT LOCAL AT TIME ZONE 'UTC' ".repeat(100),
            dialect = Dialects.CLICKHOUSE,
            expectedLine = 2,
            expectedHighlight = "AT",
        )
        assertDepthError(
            "EXPLAIN ANALYZE ".repeat(200) + "SELECT 1",
            dialect = Dialects.CLICKHOUSE,
            expectedHighlight = "EXPLAIN",
        )
        assertDepthError(
            "EXPLAIN WHATIF ".repeat(200) + "SELECT 1",
            dialect = Dialects.CLICKHOUSE,
            expectedHighlight = "EXPLAIN",
        )
        assertDepthError(
            "CREATE HANDLER h URL 'http://example.com' AS ".repeat(200) + "SELECT 1",
            dialect = Dialects.CLICKHOUSE,
            expectedHighlight = "CREATE",
        )
        assertDepthError(
            "PREPARE p AS ".repeat(200) + "SELECT 1",
            dialect = Dialects.DUCKDB,
            expectedHighlight = "PREPARE",
        )
        assertDepthError(
            "EXPLAIN PREPARE p AS ".repeat(100) + "SELECT 1",
            dialect = Dialects.DUCKDB,
        )
        assertDepthError(
            "EXPLAIN ".repeat(200) + "SELECT 1",
            dialect = Dialects.DATAFUSION,
            expectedHighlight = "EXPLAIN",
        )
        assertDepthError(
            "PREPARE p AS ".repeat(200) + "SELECT 1",
            dialect = Dialects.DATAFUSION,
            expectedHighlight = "PREPARE",
        )
        assertDepthError(
            "EXPLAIN PREPARE p AS ".repeat(100) + "SELECT 1",
            dialect = Dialects.DATAFUSION,
        )
        assertDepthError(
            "EXPLAIN ".repeat(200) + "SELECT 1",
            dialect = Dialects.SPICE,
            expectedHighlight = "EXPLAIN",
        )
        assertDepthError(
            "PREPARE p AS ".repeat(200) + "SELECT 1",
            dialect = Dialects.SPICE,
            expectedHighlight = "PREPARE",
        )
        assertDepthError(
            "EXPLAIN PREPARE p AS ".repeat(100) + "SELECT 1",
            dialect = Dialects.SPICE,
        )
    }

    @Test
    fun tryParseDoesNotSwallowDepthExhaustion() {
        assertDepthError("SELECT 1 LIMIT " + "NOT ".repeat(200) + "1", expectedHighlight = "NOT")
        assertDepthError("SELECT * FROM t, " + "FROM ".repeat(200) + "u", expectedHighlight = "FROM")
    }

    @Test
    fun nonImmediateErrorLevelsStillEnforceRecursionBudget() {
        for (level in listOf(ErrorLevel.RAISE, ErrorLevel.IGNORE)) {
            for (sql in listOf(
                "SELECT " + "NOT ".repeat(200) + "x",
                "WITH a AS ".repeat(200) + "SELECT 1",
                "SELECT 1 GROUP BY " + "GROUPING SETS ".repeat(200) + "a",
            )) {
                val parser = Dialects.BASE.parser(level)
                val tokens = Dialects.BASE.tokenize(sql)
                val error = assertFailsWith<ParseError> { parser.parse(tokens, sql) }
                assertEquals("Nesting too deep", error.errors.single().description)
                // Parser remains clean and reusable after depth rejection.
                val recovered = parser.parse(Dialects.BASE.tokenize("SELECT 1"), "SELECT 1")
                assertEquals(1, recovered.size)
                assertEquals(level, parser.errorLevel)
            }
        }
    }

    @Test
    fun moderateUnbracketedNestingAndLargeFlatConstructsStillParse() {
        parseOne("SELECT " + "NOT ".repeat(16) + "x")
        parseOne("SELECT " + "CASE WHEN 1 THEN ".repeat(16) + "1" + " END".repeat(16))
        parseOne("SELECT x" + " AT TIME ZONE 'UTC'".repeat(16))
        parseOne("SELECT CAST(x AS " + "ARRAY<".repeat(16) + "INT" + ">".repeat(16) + ")")
        parseOne("SELECT CAST(x AS " + "STRUCT<a ".repeat(16) + "INT" + ">".repeat(16) + ")")
        Dialects.MYSQL.parseOne("SELECT " + "@@a.".repeat(3) + "x")
        Dialects.DUCKDB.parseOne("SUMMARIZE ".repeat(3) + "t")
        parseOne("SELECT 1 LIMIT " + "NOT ".repeat(3) + "1")
        parseOne("SELECT * FROM t, " + "FROM ".repeat(3) + "u")
        parseOne("SELECT * FROM JSON_TABLE(x, '$' " + "COLUMNS NESTED ".repeat(3) + "COLUMNS (a INT))")

        // Moderate valid dialect recursive inputs parse and generate cleanly.
        for ((dialect, sql) in listOf(
            Dialects.TRINO to "SELECT x AT LOCAL",
            Dialects.TRINO to ("SELECT x" + " AT LOCAL".repeat(8)),
            Dialects.TRINO to "SELECT x AT TIME ZONE 'UTC' AT LOCAL",
            Dialects.CLICKHOUSE to "SELECT x AT LOCAL",
            Dialects.CLICKHOUSE to ("SELECT x" + " AT LOCAL".repeat(8)),
            Dialects.CLICKHOUSE to "SELECT x AT TIME ZONE 'UTC' AT LOCAL",
            Dialects.CLICKHOUSE to "EXPLAIN ANALYZE SELECT 1",
            Dialects.CLICKHOUSE to "CREATE HANDLER h URL 'http://example.com' AS SELECT 1",
            Dialects.DUCKDB to "PREPARE p AS SELECT 1",
            Dialects.DUCKDB to ("PREPARE p AS ".repeat(3) + "SELECT 1"),
            Dialects.DUCKDB to "EXPLAIN PREPARE p AS SELECT 1",
            Dialects.DATAFUSION to "EXPLAIN SELECT 1",
            Dialects.DATAFUSION to ("EXPLAIN ".repeat(3) + "SELECT 1"),
            Dialects.DATAFUSION to "PREPARE p AS SELECT 1",
            Dialects.DATAFUSION to ("PREPARE p AS ".repeat(3) + "SELECT 1"),
            Dialects.DATAFUSION to "EXPLAIN PREPARE p AS SELECT 1",
            Dialects.SPICE to "EXPLAIN SELECT 1",
            Dialects.SPICE to "PREPARE p AS SELECT 1",
        )) {
            assertTrue(dialect.generate(dialect.parseOne(sql)).isNotEmpty())
        }

        val flatCase = "SELECT CASE " + (1..500).joinToString(" ") { "WHEN a = $it THEN $it" } + " ELSE 0 END"
        assertTrue(parseOne(flatCase) is Select)

        val flatNots = "SELECT 1 WHERE " + (1..500).joinToString(" AND ") { "NOT c$it" }
        assertTrue(parseOne(flatNots) is Select)

        val flatJoins = "SELECT * FROM t0 " + (1..300).joinToString(" ") { "JOIN t$it ON t$it.id = t0.id" }
        assertTrue(parseOne(flatJoins) is Select)

        val flatJsonArrows = "SELECT a" + (1..300).joinToString("") { " -> 'k$it'" }
        assertTrue(parseOne(flatJsonArrows) is Select)

        val flatStatements = (1..300).joinToString("; ") { "SELECT $it" }
        assertEquals(300, Dialects.BASE.parse(flatStatements).size)
    }
}
