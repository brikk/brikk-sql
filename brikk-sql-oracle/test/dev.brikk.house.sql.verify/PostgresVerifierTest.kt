package dev.brikk.house.sql.verify

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Fidelity oracle tests for the embedded PostgreSQL verifier. These live in brikk-sql-oracle
 * (with the [PostgresVerifier] and its embedded-PG dependency) rather than brikk-sql-verify,
 * whose `SqlVerifiers.forEngine("postgres")` returns the advisory ShardingSphere oracle.
 *
 * All postgres cases share ONE embedded PG instance because booting a native server costs
 * roughly 1-3 seconds. See [pg].
 */
class PostgresVerifierTest {

    private companion object {
        @Volatile
        var startedEmbedded: EmbeddedPostgres? = null

        /**
         * One embedded PostgreSQL shared by all cases in this class — booting a native PG per
         * test would cost seconds each. Constructed directly (the fidelity embedded-PG oracle),
         * not via [SqlVerifiers.forEngine], which returns the advisory ShardingSphere oracle.
         */
        val pg: PostgresVerifier by lazy {
            PostgresVerifier(
                startServer = {
                    PostgresVerifier.startDefaultEmbeddedServer {
                        EmbeddedPostgres.builder().start().also { startedEmbedded = it }
                    }
                },
            ).also { verifier ->
                // Stop the embedded server when the test JVM exits (there is no portable
                // per-class teardown hook without pulling in a JUnit-engine dependency, and the
                // embedded PG is meant to live for the whole run anyway).
                Runtime.getRuntime().addShutdownHook(Thread { runCatching { verifier.close() } })
            }
        }
    }

    @Test
    fun postgresAcceptsValidStatement() {
        val result = pg.verify("SELECT a FROM t WHERE b = 1")
        // `t` is undefined, a semantic (42P01) case: grammar accepted, catalog empty => VerifyResult.Accepted.
        assertIs<VerifyResult.Accepted>(result, "expected grammar acceptance, got: $result")
    }

    @Test
    fun postgresAcceptsFullyResolvableStatement() {
        // No catalog dependency at all: parses and analyzes with no error.
        val result = pg.verify("SELECT 1 + 2 AS x")
        assertIs<VerifyResult.Accepted>(result, "expected acceptance, got: $result")
    }

    @Test
    fun postgresVerifierUsesModernJsonValueGrammarRatherThanAnOldVersionRejection() {
        for (source in listOf("SELECT JSON_VALUE('42', '$' RETURNING BIGINT)",
            "SELECT JSON_VALUE('{}', '$.a' RETURNING BIGINT DEFAULT 7 ON EMPTY)",
            "SELECT JSON_VALUE('{}', '$.a' RETURNING BIGINT ERROR ON EMPTY)",
            "SELECT JSON_VALUE('[1,2]', 'strict $[*]' RETURNING BIGINT ERROR ON ERROR)")) {
            val result = pg.verify(source)
            assertIs<VerifyResult.Accepted>(result, "$source/$result")
        }
    }

    @Test
    fun postgresRejectsSyntaxErrorWithPosition() {
        // A keyword typo: PG reports `42601 syntax error at or near "SELCT"` at position 1.
        val error = assertIs<VerifyResult.Rejected>(pg.verify("SELCT 1")).error
        assertTrue(error.message.startsWith("42601"), "expected 42601 syntax error, got: $error")
        assertEquals(1, error.line)
        assertEquals(1, error.column)
    }

    @Test
    fun postgresCodePointPositionsBecomeUtf16RangesAcrossCrlf() {
        for (payload in listOf("ascii", "\uD83D\uDE00", "\uD83D\uDE00\uD83D\uDE80")) {
            for (separator in listOf(" ", "\n", "\r\n")) {
                val sql = "SELECT '$payload',$separator'$payload' FROM WHERE"
                val where = sql.indexOf("WHERE")
                val error = assertIs<VerifyResult.Rejected>(pg.verify(sql), sql).error
                assertEquals(
                    listOf(sql.take(where).count { it == '\n' } + 1, where - (sql.lastIndexOf('\n', where - 1) + 1) + 1, where),
                    listOf(error.line, error.column, error.offset),
                    "$sql: ${error.message}",
                )
            }
        }
    }

    @Test
    fun postgresRejectsSyntaxErrorWithInteriorPosition() {
        // Position mapped to the offending token in the interior of the statement.
        val error = assertIs<VerifyResult.Rejected>(pg.verify("SELECT * FROM t WHERE")).error.message
        // "syntax error at end of input" — PG may or may not report a position; when it does
        // it should be past the WHERE. Just assert the classification here.
        assertTrue(error.startsWith("42601"), "expected 42601, got: $error")
    }

    @Test
    fun postgresTreatsSemanticOnlyErrorsAsAccepted() {
        // Grammar parsed; only the empty catalog complains => VerifyResult.Accepted, no error surfaced.
        assertIs<VerifyResult.Accepted>(pg.verify("SELECT * FROM no_such_table"), "undefined_table is semantic (42P01)")
        assertTrue(
            pg.verify("SELECT missing_col FROM (SELECT 1 AS a) s") is VerifyResult.Accepted,
            "undefined_column is semantic (42703)",
        )
        assertIs<VerifyResult.Accepted>(pg.verify("SELECT no_such_func(1)"), "undefined_function is semantic (42883)")
    }

    @Test
    fun postgresAcceptsDdlViaParseOnly() {
        // DDL is parsed via PostgreSQL V3 Parse without executing.
        assertIs<VerifyResult.Accepted>(pg.verify("CREATE TABLE brikk_ddl_probe (a INT, b TEXT)"))
        // ...and a malformed DDL is still a real syntax reject through that path.
        val bad = assertIs<VerifyResult.Rejected>(pg.verify("CREATE TABLE brikk_ddl_probe (a INT")).error.message
        assertTrue(bad.startsWith("42601"), "expected 42601, got: $bad")
    }

    @Test
    fun postgresParseOnlyDdlLeavesNoResidue() {
        // Parse-only verification never executes DDL, so creating the same table twice
        // leaves no catalog state and both calls are accepted.
        val name = "brikk_parse_only_probe"
        assertIs<VerifyResult.Accepted>(pg.verify("CREATE TABLE $name (a INT)"), "first create should parse cleanly")
        val second = pg.verify("CREATE TABLE $name (a INT)")
        assertIs<VerifyResult.Accepted>(
            second,
            "second create must also be accepted — parse-only must not create tables; result=$second",
        )
    }

    @Test
    fun postgresAcceptsNonTransactionalDdlWithoutSideEffect() {
        // CREATE DATABASE is parsed without executing, so no database is created.
        assertIs<VerifyResult.Accepted>(pg.verify("CREATE DATABASE brikk_probe_db"), "parsed without execution => accepted")
    }

    @Test
    fun postgresParsesCopyProgramCopyFileAndDoWithoutExecuting() {
        // If DO ever executed, RAISE EXCEPTION would fail with P0001 and be classified Rejected.
        assertIs<VerifyResult.Accepted>(
            pg.verify("DO \$\$ <<lbl>> BEGIN RAISE EXCEPTION 'must_not_execute'; END lbl; \$\$"),
            "DO block must be parsed without executing its body",
        )
        val badDo = assertIs<VerifyResult.Rejected>(pg.verify("DO \$\$")).error
        assertTrue(badDo.message.startsWith("42601"), badDo.message)

        // Syntactically valid COPY ... TO <file> and COPY ... TO PROGRAM must parse as Accepted
        // with zero file or command side effects (markers strictly confined to a private temp dir).
        val tempDir = Files.createTempDirectory("brikk-pg-copy-probe")
        try {
            val fileMarker = tempDir.resolve("file-marker").toAbsolutePath()
            val programMarker = tempDir.resolve("program-marker").toAbsolutePath()
            val escapedFile = fileMarker.toString().replace("'", "''")
            val escapedProgram = programMarker.toString().replace("'", "''")

            assertIs<VerifyResult.Accepted>(pg.verify("COPY (SELECT 1) TO '$escapedFile'"))
            assertTrue(Files.notExists(fileMarker), "COPY TO <file> must not create host files")

            assertIs<VerifyResult.Accepted>(pg.verify("COPY (SELECT 1) TO PROGRAM 'mkdir $escapedProgram'"))
            assertTrue(Files.notExists(programMarker), "COPY TO PROGRAM must not execute host commands")

            assertEquals(0L, Files.list(tempDir).use { it.count() }, "temp directory must remain empty")
        } finally {
            Files.walk(tempDir).use { paths ->
                paths.sorted(java.util.Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }

        assertIs<VerifyResult.Accepted>(pg.verify("COPY tbl (col1, col2) FROM 'fixture' WITH (FORMAT csv)"))
        assertIs<VerifyResult.Accepted>(pg.verify("COPY (SELECT 1) TO STDOUT"))
        val badCopy = assertIs<VerifyResult.Rejected>(pg.verify("COPY (SELECT 1) TO PROGRAM")).error
        assertTrue(badCopy.message.startsWith("42601"), badCopy.message)
    }

    @Test
    fun postgresReportsExactPositionsForNonSyntaxRejections() {
        val windowDistinct = "SELECT COUNT(DISTINCT 1) OVER ()"
        val windowError = assertIs<VerifyResult.Rejected>(pg.verify(windowDistinct)).error
        assertTrue(windowError.message.startsWith("0A000"), windowError.message)
        assertEquals(1, windowError.line)
        assertEquals(windowDistinct.indexOf("COUNT") + 1, windowError.column)
        assertEquals(windowDistinct.indexOf("COUNT"), windowError.offset)

        val uniqueNotValid = "ALTER TABLE tested_table ADD CONSTRAINT unique_example UNIQUE (column_name) NOT VALID"
        val uniqueError = assertIs<VerifyResult.Rejected>(pg.verify(uniqueNotValid)).error
        assertTrue(uniqueError.message.startsWith("0A000"), uniqueError.message)
        assertEquals(1, uniqueError.line)
        assertEquals(uniqueNotValid.indexOf("NOT VALID") + 1, uniqueError.column)
        assertEquals(uniqueNotValid.indexOf("NOT VALID"), uniqueError.offset)
    }

    @Test
    fun postgresUsesServerParseAsAuthorityForComplexSingleAndMultiStatementSql() {
        // Empty/comment-only, NUL, and unpaired surrogate preflight reject before startup.
        var starts = 0
        val nonStarting = PostgresVerifier(sessionFactory = {
            starts += 1
            error("must not start")
        })
        for (empty in listOf("", "   ", "-- comment only", "/* comment only */", "/* outer /* inner */ */ ; -- tail", ";")) {
            val error = assertIs<VerifyResult.Rejected>(nonStarting.verify(empty), empty).error
            assertTrue(error.message.contains("exactly one SQL statement"), "$empty -> ${error.message}")
        }
        for (withNul in listOf("SELECT 1\u0000; SELECT 2", "SELECT '\u0000'")) {
            val error = assertIs<VerifyResult.Rejected>(nonStarting.verify(withNul), withNul).error
            assertTrue(error.message.contains("NUL"), "$withNul -> ${error.message}")
            assertEquals(withNul.indexOf('\u0000'), error.offset, withNul)
        }
        val badSurrogate = "SELECT '\uD83D'"
        val surrogateError = assertIs<VerifyResult.Rejected>(nonStarting.verify(badSurrogate)).error
        assertTrue(surrogateError.message.contains("surrogate"), surrogateError.message)
        assertEquals(badSurrogate.indexOf('\uD83D'), surrogateError.offset)
        assertEquals(0, starts)

        // Unterminated block comments are not empty; PostgreSQL reports 42601.
        val unterminatedComment = assertIs<VerifyResult.Rejected>(pg.verify("/* unterminated")).error
        assertTrue(unterminatedComment.message.startsWith("42601"), unterminatedComment.message)

        // Single-statement SQL containing semicolons, rules, BEGIN ATOMIC, E'' continuations, and quotes.
        for (validSingle in listOf(
            "SELECT ';' AS value",
            "SELECT ${'$'}tag${'$'};${'$'}tag${'$'} AS value",
            "SELECT 1 /* ; is not a statement boundary */",
            "SELECT 1 /* outer /* ; */ inner */",
            "SELECT E'a\\'; b' AS value",
            "SELECT E'foo'\n'bar; baz' AS value",
            "SELECT E'foo\\''\n'bar' AS value",
            "SELECT E'foo'\n'bar\\'; baz' AS value",
            "CREATE RULE r AS ON INSERT TO t DO ALSO (INSERT INTO t2 VALUES (1); INSERT INTO t3 VALUES (2))",
            "CREATE FUNCTION f(x INT) RETURNS INT LANGUAGE SQL BEGIN ATOMIC SELECT CASE WHEN x > 0 THEN 1 ELSE 0 END; RETURN x; END",
            "CREATE FUNCTION f() RETURNS VOID LANGUAGE SQL BEGIN ATOMIC SELECT 1; SELECT 2; END",
        )) {
            assertIs<VerifyResult.Accepted>(pg.verify(validSingle), validSingle)
        }

        // Malformed CREATE RULE is rejected by PostgreSQL grammar.
        val badRule = assertIs<VerifyResult.Rejected>(
            pg.verify("CREATE RULE r AS ON INSERT TO t DO ALSO (INSERT INTO t2 VALUES ("),
        ).error
        assertTrue(badRule.message.startsWith("42601"), badRule.message)

        // Multi-statement inputs and standard_conforming_strings escapes are rejected by PostgreSQL Parse.
        for (multi in listOf(
            "SELECT 1; SELECT 2",
            "SELECT 1); SELECT 2",
            "SELECT (1; SELECT 2",
            "SELECT 'a\\'; SELECT 2'",
            "SELECT E'a\\''; SELECT 2'",
            "SELECT 1 AS begin, 2 AS atomic; SELECT 2",
            "CREATE FUNCTION f() RETURNS INT LANGUAGE SQL BEGIN ATOMIC RETURN 1; END; SELECT 2",
        )) {
            val error = assertIs<VerifyResult.Rejected>(pg.verify(multi), multi).error
            assertTrue(error.message.startsWith("42601"), "$multi -> ${error.message}")
        }
    }

    @Test
    fun postgresVerifiesParameterHeavySqlAndEnforcesResourceBudgetsWithoutRetiring() {
        for (valid in listOf(
            "SELECT ${'$'}1::INT",
            "SELECT ${'$'}2::TEXT",
            "SELECT ${'$'}1::INT, ${'$'}2::TEXT, ${'$'}10::BIGINT, ${'$'}500::BOOLEAN",
            "SELECT ${'$'}65535::INT",
            "SELECT ${'$'}0",
            "SELECT ${'$'}1 + ${'$'}2",
            "SELECT a${'$'}1 FROM t",
            "SELECT '{\"a\":1}'::jsonb ? 'a'",
        )) {
            assertIs<VerifyResult.Accepted>(pg.verify(valid), valid)
        }

        for (invalid in listOf(
            "SELECT ${'$'}1 +",
            "SELECT ${'$'}1abc",
            "SELECT ${'$'}65535 +",
            "SELECT ${'$'}1::INT; SELECT ${'$'}2::INT",
        )) {
            val error = assertIs<VerifyResult.Rejected>(pg.verify(invalid), invalid).error
            assertTrue(error.message.startsWith("42601"), "$invalid -> ${error.message}")
        }

        val bareQuestion = assertIs<VerifyResult.Rejected>(pg.verify("SELECT * FROM foo WHERE id = ?")).error
        assertTrue(bareQuestion.message.startsWith("42601"), bareQuestion.message)
        assertEquals(1, bareQuestion.line)
        assertEquals(31, bareQuestion.column)

        // Inputs above the conservative raw $N budget or byte cap return Unavailable with no
        // grammar claim and do not retire the live session.
        for (overBudget in listOf(
            "SELECT ${'$'}65536::INT",
            "SELECT ${'$'}65536 +",
            "SELECT ${'$'}100000000::INT",
            "SELECT '${"x".repeat(PostgresVerifier.MAX_SQL_UTF8_BYTES)}'",
        )) {
            assertIs<VerifyResult.Unavailable>(pg.verify(overBudget), overBudget)
        }
        assertIs<VerifyResult.Rejected>(pg.verify("SELECT '\uD83D'"))
        assertIs<VerifyResult.Accepted>(pg.verify("SELECT 1"), "live session must remain usable after budget/UTF-16 guards")
    }

    @Test
    fun postgresBootstrapsUnprivilegedReadOnlyVerifierRole() {
        assertIs<VerifyResult.Accepted>(pg.verify("SELECT 1"))
        val embedded = assertNotNull(startedEmbedded, "shared embedded PostgreSQL should have booted")
        embedded.getDatabase(PostgresVerifier.VERIFIER_ROLE, "postgres").connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    """
                    SELECT current_user,
                           r.rolsuper,
                           r.rolcreatedb,
                           r.rolcreaterole,
                           r.rolreplication,
                           r.rolbypassrls,
                           pg_has_role(current_user, 'pg_execute_server_program', 'MEMBER'),
                           pg_has_role(current_user, 'pg_read_server_files', 'MEMBER'),
                           pg_has_role(current_user, 'pg_write_server_files', 'MEMBER'),
                           current_setting('default_transaction_read_only'),
                           current_setting('standard_conforming_strings'),
                           (SELECT setting::bigint FROM pg_settings WHERE name = 'statement_timeout')
                    FROM pg_roles r
                    WHERE r.rolname = current_user
                    """.trimIndent(),
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(PostgresVerifier.VERIFIER_ROLE, rs.getString(1))
                    assertFalse(rs.getBoolean(2), "verifier role must not be superuser")
                    assertFalse(rs.getBoolean(3), "verifier role must not have CREATEDB")
                    assertFalse(rs.getBoolean(4), "verifier role must not have CREATEROLE")
                    assertFalse(rs.getBoolean(5), "verifier role must not have REPLICATION")
                    assertFalse(rs.getBoolean(6), "verifier role must not have BYPASSRLS")
                    assertFalse(rs.getBoolean(7), "verifier role must not hold pg_execute_server_program")
                    assertFalse(rs.getBoolean(8), "verifier role must not hold pg_read_server_files")
                    assertFalse(rs.getBoolean(9), "verifier role must not hold pg_write_server_files")
                    assertEquals("on", rs.getString(10), "default_transaction_read_only must be on")
                    assertEquals("on", rs.getString(11), "standard_conforming_strings must be on")
                    assertEquals(
                        PostgresVerifier.STATEMENT_TIMEOUT_MILLIS.toLong(),
                        rs.getLong(12),
                        "statement_timeout must be configured on verifier role",
                    )
                }
            }
        }
    }

    @Test
    fun postgresVerifiesExpressionFragments() {
        assertIs<VerifyResult.Accepted>(pg.verifyExpression("1 + 2"))
        // undefined column in an expression is still semantic (grammar accepted).
        assertIs<VerifyResult.Accepted>(pg.verifyExpression("some_col + 1"))
        assertIs<VerifyResult.Rejected>(pg.verifyExpression("1 +"))
    }

    @Test
    fun postgresRejectsParseTimeFeatureNotSupportedErrors() {
        val error = assertIs<VerifyResult.Rejected>(pg.verify("CREATE ASSERTION brikk_assertion CHECK (true)")).error
        assertTrue(error.message.startsWith("0A000"), error.message)
    }

    @Test
    fun postgresAcceptsProgramLimitErrorsAfterParsing() {
        val columns = (1..1700).joinToString(", ") { "$it AS c$it" }
        val result = pg.verify("SELECT $columns")
        assertIs<VerifyResult.Accepted>(result, "$result")
    }

    @Test
    fun postgresStartupFailureIsMemoizedAndCloseIsTerminal() {
        var starts = 0
        val unavailable = PostgresVerifier(sessionFactory = {
            starts += 1
            error("no postgres")
        })
        repeat(2) {
            assertIs<VerifyResult.Unavailable>(unavailable.verify("SELECT 1"))
        }
        assertEquals(1, starts)

        var closedStarts = 0
        val closed = PostgresVerifier(sessionFactory = {
            closedStarts += 1
            error("must not start")
        })
        closed.close()
        val result = assertIs<VerifyResult.Unavailable>(closed.verify("SELECT 1"))
        assertTrue(result.reason.contains("closed"))
        assertEquals(0, closedStarts)
    }
}
