package dev.brikk.house.sql.verify

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PostgresVerifierLifecycleTest {
    @Test
    fun validStatementAfterCloseIsUnavailableWithoutConnecting() = assertClosed { it.verify("SELECT 1") }

    @Test
    fun multipleStatementsAfterCloseAreUnavailableWithoutConnecting() = assertClosed { it.verify("SELECT 1; SELECT 2") }

    @Test
    fun emptyInputAfterCloseIsUnavailableWithoutConnecting() = assertClosed { it.verify("") }

    @Test
    fun expressionAfterCloseIsUnavailableWithoutConnecting() = assertClosed { it.verifyExpression("1") }

    @Test
    fun nulInputAfterCloseIsUnavailableWithoutConnecting() = assertClosed { it.verify("SELECT 1\u0000") }

    @Test
    fun stickyUnavailableReasonShortCircuitsPreflightAndBudgetInputs() {
        var starts = 0
        val verifier = PostgresVerifier(sessionFactory = {
            starts++
            error("postgres startup boom")
        })
        val first = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"))
        assertTrue(first.reason.contains("postgres startup boom"), first.reason)
        assertEquals(1, starts)

        for (result in listOf(
            verifier.verify("SELECT 1"),
            verifier.verify("SELECT 1; SELECT 2"),
            verifier.verify(""),
            verifier.verify("SELECT 1\u0000"),
            verifier.verify("SELECT '\uD83D'"),
            verifier.verify("SELECT \$65536::INT"),
            verifier.verify(" ".repeat(PostgresVerifier.MAX_SQL_UTF8_BYTES + 1)),
            verifier.verifyExpression("1"),
        )) {
            val unavailable = assertIs<VerifyResult.Unavailable>(result)
            assertEquals(first.reason, unavailable.reason)
        }
        assertEquals(1, starts)
    }

    @Test
    fun perInputBudgetsAndInvalidUtf16DoNotRetireHealthySession() {
        var starts = 0
        var parseCalls = 0
        val verifier = PostgresVerifier(sessionFactory = {
            starts++
            object : PostgresVerifier.ParseSession {
                override fun parseOnly(sql: String, queryBytes: ByteArray): PostgresVerifier.ParseResponse {
                    parseCalls++
                    return PostgresVerifier.ParseResponse.Complete()
                }

                override fun close() {}
            }
        })
        assertIs<VerifyResult.Accepted>(verifier.verify("SELECT 1"))
        assertEquals(1, starts)
        assertEquals(1, parseCalls)

        // Oversized ASCII SQL (> 1 MiB) -> Unavailable without retiring session.
        val tooLongAscii = assertIs<VerifyResult.Unavailable>(
            verifier.verify("SELECT '${"a".repeat(PostgresVerifier.MAX_SQL_UTF8_BYTES)}'"),
        )
        assertTrue(tooLongAscii.reason.contains("byte"), tooLongAscii.reason)

        // Multi-byte UTF-8 SQL whose char length <= 1 MiB but UTF-8 byte length > 1 MiB.
        val multibyteCount = PostgresVerifier.MAX_SQL_UTF8_BYTES / 3 + 10
        val tooLongUtf8 = assertIs<VerifyResult.Unavailable>(
            verifier.verify("SELECT '${"\u20AC".repeat(multibyteCount)}'"),
        )
        assertTrue(tooLongUtf8.reason.contains("byte"), tooLongUtf8.reason)

        // Conservative raw $N parameter budget (> 65535) -> Unavailable without retiring session.
        val overParamBudget = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT \$65536::INT"))
        assertTrue(overParamBudget.reason.contains("65535"), overParamBudget.reason)

        // Unpaired high surrogate, low surrogate, and EOF surrogate -> Rejected with exact UTF-16 offset.
        val badHigh = "SELECT '\uD83Da'"
        val highErr = assertIs<VerifyResult.Rejected>(verifier.verify(badHigh)).error
        assertTrue(highErr.message.contains("surrogate"), highErr.message)
        assertEquals(badHigh.indexOf('\uD83D'), highErr.offset)
        assertEquals(1, highErr.line)
        assertEquals(badHigh.indexOf('\uD83D') + 1, highErr.column)

        val badLow = "SELECT '\uDE00'"
        val lowErr = assertIs<VerifyResult.Rejected>(verifier.verify(badLow)).error
        assertEquals(badLow.indexOf('\uDE00'), lowErr.offset)

        val badEof = "SELECT \uD83D"
        val eofErr = assertIs<VerifyResult.Rejected>(verifier.verify(badEof)).error
        assertEquals(badEof.indexOf('\uD83D'), eofErr.offset)

        val exprSurrogate = assertIs<VerifyResult.Rejected>(verifier.verifyExpression("'\uD83D'")).error
        assertEquals(1, exprSurrogate.offset)
        assertEquals(1, exprSurrogate.line)
        assertEquals(2, exprSurrogate.column)

        // Session was neither called for rejected/budgeted inputs nor retired.
        assertEquals(1, parseCalls)
        assertIs<VerifyResult.Accepted>(verifier.verify("SELECT 2"))
        assertEquals(1, starts)
        assertEquals(2, parseCalls)
    }

    @Test
    fun closeStillStopsEmbeddedServerWhenSessionCloseThrowsError() {
        val closeError = AssertionError("session close exploded")
        var serverClosed = false
        val verifier = PostgresVerifier(
            startServer = {
                object : PostgresVerifier.EmbeddedServer {
                    override fun openParseSession(): PostgresVerifier.ParseSession = fakeSession(closeError = closeError)
                    override fun close() {
                        serverClosed = true
                    }
                }
            },
        )
        assertIs<VerifyResult.Accepted>(verifier.verify("SELECT 1"))

        assertSame(closeError, assertFailsWith<AssertionError> { verifier.close() })
        assertTrue(serverClosed, "embedded server must still be closed when session.close() throws an Error")
        assertEquals(
            "PostgreSQL verification was not performed: verifier is closed.",
            assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2")).reason,
        )
        assertEquals(
            "PostgreSQL verification was not performed: verifier is closed.",
            assertIs<VerifyResult.Unavailable>(verifier.verify("")).reason,
        )
    }

    @Test
    fun closeRetainsFirstErrorAndSuppressesServerCloseError() {
        val sessionError = AssertionError("session close error")
        val serverError = AssertionError("server close error")
        var serverClosed = false
        val verifier = PostgresVerifier(
            startServer = {
                object : PostgresVerifier.EmbeddedServer {
                    override fun openParseSession(): PostgresVerifier.ParseSession = fakeSession(closeError = sessionError)
                    override fun close() {
                        serverClosed = true
                        throw serverError
                    }
                }
            },
        )
        assertIs<VerifyResult.Accepted>(verifier.verify("SELECT 1"))

        assertSame(sessionError, assertFailsWith<AssertionError> { verifier.close() })
        assertTrue(serverClosed)
        assertSame(serverError, sessionError.suppressed.single())
        assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2"))
    }

    @Test
    fun startupFailureClosesEmbeddedServer() {
        var serverClosed = false
        val verifier = PostgresVerifier(
            startServer = {
                object : PostgresVerifier.EmbeddedServer {
                    override fun openParseSession(): PostgresVerifier.ParseSession {
                        throw IOException("wire handshake failed")
                    }

                    override fun close() {
                        serverClosed = true
                    }
                }
            },
        )
        val result = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"))
        assertTrue(result.reason.contains("wire handshake failed"), result.reason)
        assertTrue(serverClosed, "embedded server must be closed when session startup fails")
        assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("")).reason)
    }

    private fun assertClosed(verify: (PostgresVerifier) -> VerifyResult) {
        var starts = 0
        val verifier = PostgresVerifier(sessionFactory = {
            starts++
            error("A closed verifier must not connect")
        })
        verifier.close()
        val result = assertIs<VerifyResult.Unavailable>(verify(verifier))
        assertEquals("PostgreSQL verification was not performed: verifier is closed.", result.reason)
        assertEquals(0, starts)
    }

    private fun fakeSession(closeError: Throwable? = null): PostgresVerifier.ParseSession =
        object : PostgresVerifier.ParseSession {
            override fun parseOnly(sql: String, queryBytes: ByteArray): PostgresVerifier.ParseResponse =
                PostgresVerifier.ParseResponse.Complete(txStatus = 'I')

            override fun close() {
                closeError?.let { throw it }
            }
        }
}
