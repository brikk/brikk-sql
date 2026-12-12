package dev.brikk.house.sql

import dev.brikk.house.sql.dialects.Dialects
import dev.brikk.house.sql.dialects.sql
import dev.brikk.house.sql.dialects.transpile
import dev.brikk.house.sql.generator.UnsupportedError
import dev.brikk.house.sql.parser.parseOne
import dev.brikk.house.sql.shape.SqlFragment
import dev.brikk.house.sql.shape.toSourcePreservingExecutable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourceDialectCanonicalizationTest {

    @Test
    fun generatorCanonicalizesKnownAliasesAndPreservesCustomLabels() {
        assertEquals("clickhouse", Dialects.CLICKHOUSE.generator(sourceDialect = " ClickHouse ").sourceDialect)
        assertEquals("postgres", Dialects.POSTGRES.generator(sourceDialect = " PostgreSQL ").sourceDialect)
        assertEquals("spark", Dialects.DUCKDB.generator(sourceDialect = "sparksql").sourceDialect)
        assertEquals("datafusion", Dialects.DATAFUSION.generator(sourceDialect = "arrow-datafusion").sourceDialect)
        assertEquals("sqlglot", Dialects.DUCKDB.generator(sourceDialect = " SQLGLOT ").sourceDialect)
        assertNull(Dialects.BASE.generator(sourceDialect = null).sourceDialect)
        assertEquals("", Dialects.DUCKDB.generator(sourceDialect = "").sourceDialect)

        // Unregistered custom source labels pass through without throwing on Generator or Dialect.generate.
        assertEquals("custom_sql", Dialects.CLICKHOUSE.generator(sourceDialect = "custom_sql").sourceDialect)
        assertEquals(
            "SELECT lowerUTF8(x)",
            Dialects.CLICKHOUSE.generate(parseOne("SELECT lower(x)", "clickhouse"), sourceDialect = "custom_sql"),
        )
        assertEquals(
            "SELECT lower(x)",
            Dialects.CLICKHOUSE.generate(parseOne("SELECT lower(x)", "clickhouse"), sourceDialect = " ClickHouse "),
        )
    }

    @Test
    fun sameDialectAliasesWhitespaceAndBaseStayFaithful() {
        assertEquals(
            "SELECT lower(x), week(d)",
            transpile("SELECT lower(x), week(d)", read = " clickhouse ", write = "clickhouse"),
        )
        assertTrue(SqlFragment("SELECT 1 / 2", " clickhouse ").transpileTo("clickhouse").unsupportedMessages.isEmpty())
        assertEquals(
            "WITH __tmp1 AS (SELECT lower(x) FROM t) SELECT * FROM __tmp1",
            SqlFragment("FROM t |> SELECT lower(x)", " clickhouse ").toStandardSql("clickhouse"),
        )

        val chPreserved = SqlFragment("FROM t |> SELECT lower(x)", " clickhouse ").toSourcePreservingExecutable("clickhouse")
        assertTrue("lower(x)" in chPreserved.sql && "lowerUTF8" !in chPreserved.sql, chPreserved.sql)
        assertTrue(chPreserved.unsupportedMessages.isEmpty())

        for (base in listOf("", "sqlglot", " SQLGLOT ")) {
            val lowered = SqlFragment("FROM t |> SELECT lower(x)", base).toSourcePreservingExecutable(base)
            assertTrue(lowered.unsupportedMessages.isEmpty() && "|>" !in lowered.sql, "$base: ${lowered.sql}")
        }

        assertEquals(
            SqlFragment("SELECT doc ->> ['$.a', '$.b'] AS v FROM t", "duckdb").outputShape(),
            SqlFragment("SELECT doc ->> ['$.a', '$.b'] AS v FROM t", " duckdb ").outputShape(),
        )
    }

    @Test
    fun crossDialectAliasesAndExplicitSqlglotKeepGuardsAndRewrites() {
        assertEquals(
            "SELECT lowerUTF8(x), toISOWeek(d)",
            transpile("SELECT lower(x), week(d)", read = " DuckDB ", write = "clickhouse"),
        )

        val sparkDrop = SqlFragment("ALTER TABLE t DROP COLUMN IF EXISTS a.b", "spark").transpileTo("postgres")
        val sparksqlDrop = SqlFragment("ALTER TABLE t DROP COLUMN IF EXISTS a.b", "sparksql").transpileTo("postgres")
        assertEquals(sparkDrop.unsupportedMessages, sparksqlDrop.unsupportedMessages)
        assertTrue(sparksqlDrop.unsupportedMessages.any { "Nested DROP COLUMN paths" in it })
        assertFailsWith<UnsupportedError> {
            SqlFragment("ALTER TABLE t DROP COLUMN IF EXISTS a.b", "sparksql").toExecutable("postgres")
        }

        val duckdbFromSpark = Dialects.DUCKDB.generator(sourceDialect = "sparksql")
        assertEquals(
            transpile("SELECT REGEXP_COUNT('abc', '')", read = "spark", write = "duckdb"),
            duckdbFromSpark.generate(Dialects.SPARK.parseOne("SELECT REGEXP_COUNT('abc', '')")),
        )
        assertEquals(
            SqlFragment("SELECT 1 / 2", "postgres").transpileTo("clickhouse").unsupportedMessages,
            SqlFragment("SELECT 1 / 2", "postgresql").transpileTo("clickhouse").unsupportedMessages,
        )

        assertFailsWith<UnsupportedError> {
            SqlFragment("CREATE SECURE VIEW v AS SELECT 1", " SQLGLOT ").toExecutable("duckdb")
        }
    }

    @Test
    fun astRenderingVsTranslationAndDiagnosticsChannel() {
        val ast = parseOne("SELECT lower(x), week(d) FROM t", "duckdb")
        assertEquals("SELECT lower(x), week(d) FROM t", ast.sql("clickhouse"))
        assertEquals("SELECT lower(x), week(d) FROM t", transpile("SELECT lower(x), week(d) FROM t", write = "clickhouse"))
        assertEquals("SELECT lowerUTF8(x), toISOWeek(d) FROM t", Dialects.CLICKHOUSE.generate(ast, sourceDialect = "duckdb"))

        val previewSql = transpile("SELECT [1, 2, 3]", read = "duckdb", write = "mysql")
        val preview = SqlFragment("SELECT [1, 2, 3]", "duckdb").transpileTo("mysql")
        val executable = SqlFragment("SELECT [1, 2, 3]", "duckdb").toExecutable("mysql")
        assertEquals(previewSql, preview.sql)
        assertEquals(listOf("Arrays are not supported by MySQL"), preview.unsupportedMessages)
        // toExecutable throws only on guarded unexecutable(...) paths; unsupported(...) warnings stay on the result.
        assertEquals(listOf("Arrays are not supported by MySQL"), executable.unsupportedMessages)
    }
}
