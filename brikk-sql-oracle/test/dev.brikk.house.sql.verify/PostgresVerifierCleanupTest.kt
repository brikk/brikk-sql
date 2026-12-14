package dev.brikk.house.sql.verify

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PostgresVerifierCleanupTest {
    @Test
    fun wireProtocolSendsOnlyParseWithZeroDeclaredOidsAndSync() {
        val observedStartup = AtomicReference<Map<String, String>>()
        val observedFrames = CopyOnWriteArrayList<String>()
        val observedParses = CopyOnWriteArrayList<Triple<String, String, Int>>()
        val sawTerminate = AtomicBoolean(false)

        val inputs = listOf(
            "SELECT 1",
            "CREATE TABLE t (a INT)",
            "COPY (SELECT 1) TO STDOUT",
            "DO \$\$ BEGIN NULL; END \$\$",
            "SELECT \$65535::INT",
        )
        withLoopbackPgServer(
            handler = { input, output ->
                observedStartup.set(readStartup(input))
                sendHardenedStartupOk(output)
                while (true) {
                    val type = try {
                        input.readUnsignedByte().toChar()
                    } catch (_: EOFException) {
                        break
                    }
                    val len = input.readInt()
                    val payload = ByteArray(len - 4)
                    if (payload.isNotEmpty()) input.readFully(payload)
                    observedFrames += type.toString()
                    when (type) {
                        'P' -> {
                            val stmtEnd = payload.indexOf(0.toByte())
                            val stmtName = String(payload, 0, stmtEnd, Charsets.UTF_8)
                            val sqlEnd = indexOfByte(payload, 0.toByte(), stmtEnd + 1)
                            val sql = String(payload, stmtEnd + 1, sqlEnd - stmtEnd - 1, Charsets.UTF_8)
                            val numParams = ((payload[sqlEnd + 1].toInt() and 0xFF) shl 8) or
                                (payload[sqlEnd + 2].toInt() and 0xFF)
                            observedParses += Triple(stmtName, sql, numParams)
                        }
                        'S' -> {
                            // Interleave a NoticeResponse before ParseComplete to ensure notices are drained.
                            sendMessage(output, 'N', fieldPayload("S" to "NOTICE", "M" to "notice"))
                            sendMessage(output, '1', ByteArray(0))
                            sendMessage(output, 'Z', byteArrayOf('I'.code.toByte()))
                            output.flush()
                        }
                        'X' -> {
                            sawTerminate.set(true)
                            break
                        }
                        else -> error("Forbidden frontend message type '$type'")
                    }
                }
            },
        ) { port ->
            PostgresVerifier(sessionFactory = {
                PostgresVerifier.PgV3ParseSession.open(port, PostgresVerifier.VERIFIER_ROLE, "postgres")
            }).use { verifier ->
                for (sql in inputs) {
                    assertIs<VerifyResult.Accepted>(verifier.verify(sql), sql)
                }
            }
        }
        assertEquals(
            mapOf(
                "user" to PostgresVerifier.VERIFIER_ROLE,
                "database" to "postgres",
                "client_encoding" to "UTF8",
            ),
            observedStartup.get(),
        )
        assertEquals(inputs.map { Triple("", it, 0) }, observedParses.toList())
        assertEquals(
            inputs.flatMap { listOf("P", "S") } + listOf("X"),
            observedFrames.toList(),
            "wire client must send only Parse + Sync per call and Terminate on close",
        )
        assertTrue(sawTerminate.get(), "close() must send Terminate ('X')")
    }

    @Test
    fun wireProtocolHandlesErrorThenSuccessOnSameConnection() {
        val sawTerminate = AtomicBoolean(false)
        var starts = 0
        withLoopbackPgServer(
            handler = { input, output ->
                readStartup(input)
                sendHardenedStartupOk(output)
                var step = 0
                while (true) {
                    val type = try {
                        input.readUnsignedByte().toChar()
                    } catch (_: EOFException) {
                        break
                    }
                    val len = input.readInt()
                    val payload = ByteArray(len - 4)
                    if (payload.isNotEmpty()) input.readFully(payload)
                    when (type) {
                        'P' -> Unit
                        'S' -> {
                            when (step++) {
                                0 -> sendMessage(
                                    output,
                                    'E',
                                    fieldPayload(
                                        "V" to "ERROR",
                                        "C" to "42601",
                                        "M" to "syntax error at or near \"FROM\"",
                                        "P" to "10",
                                    ),
                                )
                                1 -> sendMessage(output, '1', ByteArray(0))
                                2 -> sendMessage(
                                    output,
                                    'E',
                                    fieldPayload(
                                        "V" to "ERROR",
                                        "C" to "42P01",
                                        "M" to "relation \"missing\" does not exist",
                                    ),
                                )
                                3 -> sendMessage(output, '1', ByteArray(0))
                                else -> error("Unexpected step $step")
                            }
                            sendMessage(output, 'Z', byteArrayOf('I'.code.toByte()))
                            output.flush()
                        }
                        'X' -> {
                            sawTerminate.set(true)
                            break
                        }
                        else -> error("Unexpected frontend message '$type'")
                    }
                }
            },
        ) { port ->
            PostgresVerifier(sessionFactory = {
                starts++
                PostgresVerifier.PgV3ParseSession.open(port, PostgresVerifier.VERIFIER_ROLE, "postgres")
            }).use { verifier ->
                val syntaxErr = assertIs<VerifyResult.Rejected>(verifier.verify("SELECT + FROM")).error
                assertEquals("42601: syntax error at or near \"FROM\"", syntaxErr.message)
                assertEquals(1, syntaxErr.line)
                assertEquals(10, syntaxErr.column)
                assertEquals(9, syntaxErr.offset)

                assertIs<VerifyResult.Accepted>(verifier.verify("SELECT 1"))
                assertIs<VerifyResult.Accepted>(verifier.verify("SELECT * FROM missing"))
                assertIs<VerifyResult.Accepted>(verifier.verify("SELECT 2"))
            }
        }
        assertEquals(1, starts, "error-then-success must reuse the same healthy wire connection")
        assertTrue(sawTerminate.get())
    }

    @Test
    fun wireProtocolTreats57014WithIdleAsPerInputUnavailableAndReusesConnection() {
        val sawTerminate = AtomicBoolean(false)
        var starts = 0
        withLoopbackPgServer(
            handler = { input, output ->
                readStartup(input)
                sendHardenedStartupOk(output)
                var step = 0
                while (true) {
                    val type = try {
                        input.readUnsignedByte().toChar()
                    } catch (_: EOFException) {
                        break
                    }
                    val len = input.readInt()
                    val payload = ByteArray(len - 4)
                    if (payload.isNotEmpty()) input.readFully(payload)
                    when (type) {
                        'P' -> Unit
                        'S' -> {
                            when (step++) {
                                0 -> sendMessage(
                                    output,
                                    'E',
                                    fieldPayload(
                                        "V" to "ERROR",
                                        "C" to "57014",
                                        "M" to "canceling statement due to statement timeout",
                                    ),
                                )
                                1 -> sendMessage(output, '1', ByteArray(0))
                                else -> error("Unexpected step $step")
                            }
                            sendMessage(output, 'Z', byteArrayOf('I'.code.toByte()))
                            output.flush()
                        }
                        'X' -> {
                            sawTerminate.set(true)
                            break
                        }
                        else -> error("Unexpected frontend message '$type'")
                    }
                }
            },
        ) { port ->
            PostgresVerifier(sessionFactory = {
                starts++
                PostgresVerifier.PgV3ParseSession.open(port, PostgresVerifier.VERIFIER_ROLE, "postgres")
            }).use { verifier ->
                val timedOut = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"))
                assertTrue(timedOut.reason.contains("57014"), timedOut.reason)
                assertTrue(timedOut.reason.contains("statement timeout"), timedOut.reason)

                assertIs<VerifyResult.Accepted>(
                    verifier.verify("SELECT 2"),
                    "57014 with idle ReadyForQuery must preserve the healthy session for later calls",
                )
            }
        }
        assertEquals(1, starts, "57014 with idle ReadyForQuery must reuse the same connection")
        assertTrue(sawTerminate.get())

        // 57014 followed by non-idle ReadyForQuery must still retire the connection.
        withLoopbackPgServer(handler = { input, output ->
            readStartup(input)
            sendHardenedStartupOk(output)
            drainFrame(input) // 'P'
            drainFrame(input) // 'S'
            sendMessage(
                output,
                'E',
                fieldPayload("V" to "ERROR", "C" to "57014", "M" to "canceling statement due to statement timeout"),
            )
            sendMessage(output, 'Z', byteArrayOf('E'.code.toByte()))
            output.flush()
        }) { port ->
            PostgresVerifier(sessionFactory = {
                PostgresVerifier.PgV3ParseSession.open(port, PostgresVerifier.VERIFIER_ROLE, "postgres")
            }).use { verifier ->
                val result = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"))
                assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2")).reason)
            }
        }
    }

    @Test
    fun wireProtocolFailsClosedOnMisconfiguredStartupParametersAndAuth() {
        val badStartups: List<Pair<String, (DataOutputStream) -> Unit>> = listOf(
            "is_superuser=on" to { out ->
                sendStartupOk(out, mapOf(
                    "client_encoding" to "UTF8",
                    "standard_conforming_strings" to "on",
                    "is_superuser" to "on",
                    "default_transaction_read_only" to "on",
                ))
            },
            "default_transaction_read_only=off" to { out ->
                sendStartupOk(out, mapOf(
                    "client_encoding" to "UTF8",
                    "standard_conforming_strings" to "on",
                    "is_superuser" to "off",
                    "default_transaction_read_only" to "off",
                ))
            },
            "standard_conforming_strings=off" to { out ->
                sendStartupOk(out, mapOf(
                    "client_encoding" to "UTF8",
                    "standard_conforming_strings" to "off",
                    "is_superuser" to "off",
                    "default_transaction_read_only" to "on",
                ))
            },
            "missing is_superuser" to { out ->
                sendStartupOk(out, mapOf(
                    "client_encoding" to "UTF8",
                    "standard_conforming_strings" to "on",
                    "default_transaction_read_only" to "on",
                ))
            },
            "non-zero auth request" to { out ->
                sendMessage(out, 'R', byteArrayOf(0, 0, 0, 5))
                out.flush()
            },
            "duplicate auth ok" to { out ->
                sendMessage(out, 'R', byteArrayOf(0, 0, 0, 0))
                sendMessage(out, 'R', byteArrayOf(0, 0, 0, 0))
                out.flush()
            },
            "malformed BackendKeyData" to { out ->
                sendMessage(out, 'R', byteArrayOf(0, 0, 0, 0))
                sendMessage(out, 'K', byteArrayOf(1, 2, 3))
                out.flush()
            },
            "malformed ParameterStatus" to { out ->
                sendMessage(out, 'R', byteArrayOf(0, 0, 0, 0))
                sendMessage(out, 'S', "client_encoding\u0000UTF8".toByteArray(Charsets.UTF_8))
                out.flush()
            },
        )
        for ((label, reply) in badStartups) {
            withLoopbackPgServer(handler = { input, output ->
                readStartup(input)
                reply(output)
            }) { port ->
                PostgresVerifier(sessionFactory = {
                    PostgresVerifier.PgV3ParseSession.open(port, PostgresVerifier.VERIFIER_ROLE, "postgres")
                }).use { verifier ->
                    val result = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"), label)
                    assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("")).reason, label)
                }
            }
        }
    }

    @Test
    fun wireProtocolRejectsDuplicateMixedMalformedFramesAndNonIdleStatusForCurrentCall() {
        val validError = fieldPayload("V" to "ERROR", "C" to "42601", "M" to "syntax error")
        val anomalousReplies: List<Pair<String, (DataOutputStream) -> Unit>> = listOf(
            "duplicate ParseComplete" to { out ->
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "duplicate ErrorResponse" to { out ->
                sendMessage(out, 'E', validError)
                sendMessage(out, 'E', validError)
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "mixed ParseComplete then ErrorResponse" to { out ->
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'E', validError)
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "mixed ErrorResponse then ParseComplete" to { out ->
                sendMessage(out, 'E', validError)
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "truncated ErrorResponse without terminator" to { out ->
                sendMessage(out, 'E', "VERROR\u0000C42601\u0000Mboom\u0000".toByteArray(Charsets.UTF_8))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ErrorResponse trailing garbage after terminator" to { out ->
                sendMessage(out, 'E', "VERROR\u0000C42601\u0000Mboom\u0000\u0000X".toByteArray(Charsets.UTF_8))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ErrorResponse missing SQLSTATE" to { out ->
                sendMessage(out, 'E', fieldPayload("V" to "ERROR", "M" to "boom"))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ErrorResponse invalid SQLSTATE" to { out ->
                sendMessage(out, 'E', fieldPayload("V" to "ERROR", "C" to "42", "M" to "boom"))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ErrorResponse missing message" to { out ->
                sendMessage(out, 'E', fieldPayload("V" to "ERROR", "C" to "42601"))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ErrorResponse missing severity" to { out ->
                sendMessage(out, 'E', fieldPayload("C" to "42601", "M" to "boom"))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ErrorResponse invalid zero position" to { out ->
                sendMessage(out, 'E', fieldPayload("V" to "ERROR", "C" to "42601", "M" to "boom", "P" to "0"))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ErrorResponse invalid non-numeric position" to { out ->
                sendMessage(out, 'E', fieldPayload("V" to "ERROR", "C" to "42601", "M" to "boom", "P" to "abc"))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ParseComplete followed by non-idle T" to { out ->
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'Z', byteArrayOf('T'.code.toByte()))
                out.flush()
            },
            "ParseComplete followed by non-idle E" to { out ->
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'Z', byteArrayOf('E'.code.toByte()))
                out.flush()
            },
            "ErrorResponse followed by non-idle E" to { out ->
                sendMessage(out, 'E', validError)
                sendMessage(out, 'Z', byteArrayOf('E'.code.toByte()))
                out.flush()
            },
            "ParseComplete followed by high-byte corrupt ReadyForQuery" to { out ->
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'Z', byteArrayOf(0xFF.toByte()))
                out.flush()
            },
            "malformed ReadyForQuery length 2" to { out ->
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte(), 'I'.code.toByte()))
                out.flush()
            },
            "unexpected CommandComplete" to { out ->
                sendMessage(out, 'C', "SELECT 1\u0000".toByteArray(Charsets.UTF_8))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "ReadyForQuery without ParseComplete or ErrorResponse" to { out ->
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "malformed ParameterStatus during exchange" to { out ->
                sendMessage(out, 'S', "client_encoding\u0000UTF8".toByteArray(Charsets.UTF_8))
                sendMessage(out, '1', ByteArray(0))
                sendMessage(out, 'Z', byteArrayOf('I'.code.toByte()))
                out.flush()
            },
            "FATAL ErrorResponse" to { out ->
                sendMessage(
                    out,
                    'E',
                    fieldPayload("V" to "FATAL", "C" to "57P01", "M" to "terminating connection"),
                )
                out.flush()
            },
        )
        for ((label, reply) in anomalousReplies) {
            withLoopbackPgServer(handler = { input, output ->
                readStartup(input)
                sendHardenedStartupOk(output)
                drainFrame(input) // 'P'
                drainFrame(input) // 'S'
                reply(output)
            }) { port ->
                PostgresVerifier(sessionFactory = {
                    PostgresVerifier.PgV3ParseSession.open(port, PostgresVerifier.VERIFIER_ROLE, "postgres")
                }).use { verifier ->
                    val result = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"), label)
                    if (label == "FATAL ErrorResponse") {
                        assertTrue(result.reason.contains("57P01"), result.reason)
                        assertTrue(result.reason.contains("terminating connection"), result.reason)
                    }
                    assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2")).reason, label)
                    assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("")).reason, label)
                }
            }
        }
    }

    @Test
    fun wireProtocolEnforcesTotalExchangeDeadlineOnSlowPeer() {
        val releaseServer = CountDownLatch(1)
        withLoopbackPgServer(
            handler = { input, output ->
                readStartup(input)
                sendHardenedStartupOk(output)
                drainFrame(input) // 'P'
                drainFrame(input) // 'S'
                // Trickle notices without completing until client times out and closes.
                try {
                    while (!releaseServer.await(25, TimeUnit.MILLISECONDS)) {
                        sendMessage(output, 'N', fieldPayload("S" to "NOTICE", "M" to "slow"))
                        output.flush()
                    }
                } catch (_: IOException) {
                    // Expected once client times out and closes socket.
                }
            },
        ) { port ->
            try {
                PostgresVerifier(sessionFactory = {
                    PostgresVerifier.PgV3ParseSession.open(
                        port = port,
                        user = PostgresVerifier.VERIFIER_ROLE,
                        database = "postgres",
                        exchangeTimeoutMillis = 120L,
                    )
                }).use { verifier ->
                    val result = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"))
                    assertTrue(result.reason.contains("SocketTimeoutException"), result.reason)
                    assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2")).reason)
                }
            } finally {
                releaseServer.countDown()
            }
        }
    }

    @Test
    fun nonIdleTransactionStatusReturnsUnavailableForCurrentCallAndRetiresSession() {
        val responses = listOf(
            PostgresVerifier.ParseResponse.Complete(txStatus = 'T'),
            PostgresVerifier.ParseResponse.Complete(txStatus = 'E'),
            PostgresVerifier.ParseResponse.ServerError("42601", "syntax error", 1, "ERROR", txStatus = 'E'),
            PostgresVerifier.ParseResponse.ServerError("42P01", "undefined table", null, "ERROR", txStatus = 'T'),
        )
        for (response in responses) {
            val session = FakeParseSession(response = response)
            withVerifier(session) { verifier ->
                val result = assertIs<VerifyResult.Unavailable>(verifier.verify("CREATE TABLE t (a INT)"), "$response")
                assertTrue(result.reason.contains("connection left idle state"), result.reason)
                assertRetired(verifier, session)
                assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("")).reason)
                assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1; SELECT 2")).reason)
            }
        }
    }

    @Test
    fun nonSyntaxRejectionPositionIsUnshifted() {
        val sql = "SELECT COUNT(DISTINCT 1) OVER ()"
        val countOffset = sql.indexOf("COUNT")
        val session = FakeParseSession(
            response = PostgresVerifier.ParseResponse.ServerError(
                sqlState = "0A000",
                message = "DISTINCT is not implemented for window functions",
                position = countOffset + 1,
                severity = "ERROR",
                txStatus = 'I',
            ),
        )
        withVerifier(session) { verifier ->
            val error = assertIs<VerifyResult.Rejected>(verifier.verify(sql)).error
            assertEquals("0A000: DISTINCT is not implemented for window functions", error.message)
            assertEquals(1, error.line)
            assertEquals(countOffset + 1, error.column)
            assertEquals(countOffset, error.offset)
            assertTrue("close" !in session.events)
        }
    }

    @Test
    fun connectionFailureSqlStateRetiresSessionAndShortCircuitsLaterCalls() {
        val session = FakeParseSession(
            response = PostgresVerifier.ParseResponse.ServerError(
                sqlState = "08006",
                message = "original connection failure",
                position = null,
                severity = "ERROR",
                txStatus = 'I',
            ),
        )
        withVerifier(session) { verifier ->
            val result = assertIs<VerifyResult.Unavailable>(verifier.verify("CREATE TABLE t (a INT)"))
            assertTrue(result.reason.contains("connection failed"), result.reason)
            assertTrue(result.reason.contains("original connection failure"), result.reason)
            assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("")).reason)
            assertEquals(result.reason, assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1; SELECT 2")).reason)
            assertRetired(verifier, session)
        }
    }

    @Test
    fun ioExceptionDuringParseOnlyRetiresSession() {
        val session = FakeParseSession(failure = IOException("unexpected EOF"))
        withVerifier(session) { verifier ->
            val result = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 1"))
            assertTrue(result.reason.contains("parse-only wire protocol failed"), result.reason)
            assertTrue(result.reason.contains("unexpected EOF"), result.reason)
            assertRetired(verifier, session)
        }
    }

    @Test
    fun closeErrorCannotLeaveSessionAvailableForReuse() {
        val closeError = AssertionError("close failed")
        val session = FakeParseSession(
            response = PostgresVerifier.ParseResponse.Complete(txStatus = 'E'),
            closeFailure = closeError,
        )
        withVerifier(session) { verifier ->
            assertSame(closeError, assertFailsWith<AssertionError> { verifier.verify("CREATE TABLE t (a INT)") })
            assertEquals(listOf("parseOnly", "close"), session.events)
            val events = session.events.toList()
            repeat(2) {
                val reason = assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2")).reason
                assertTrue(reason.contains("connection left idle state"), reason)
            }
            assertEquals(events, session.events, "close failure must not leave the session reusable")
        }
    }

    @Test
    fun unexpectedThrowableDuringParseOnlyRetiresSessionAndSuppressesCloseError() {
        for (original in listOf(IllegalStateException("original"), CancellationException("cancelled"), AssertionError("original"))) {
            val closeError = AssertionError("close failed")
            val session = FakeParseSession(failure = original, closeFailure = closeError)
            withVerifier(session) { verifier ->
                assertSame(original, assertFailsWith<Throwable> { verifier.verify("CREATE TABLE t (a INT)") })
                assertSame(closeError, original.suppressed.single())
                assertEquals(listOf("parseOnly", "close"), session.events)
                val events = session.events.toList()
                assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2"))
                assertIs<VerifyResult.Unavailable>(verifier.verify(""))
                assertEquals(events, session.events)
            }
        }
    }

    private fun withVerifier(session: FakeParseSession, block: (PostgresVerifier) -> Unit) {
        var starts = 0
        PostgresVerifier(sessionFactory = {
            starts += 1
            check(starts == 1) { "must not reconnect after failure" }
            session
        }).use { verifier ->
            block(verifier)
            assertEquals(1, starts)
        }
    }

    private fun assertRetired(verifier: PostgresVerifier, session: FakeParseSession) {
        assertTrue(session.closed)
        val events = session.events.toList()
        repeat(2) { assertIs<VerifyResult.Unavailable>(verifier.verify("SELECT 2")) }
        assertEquals(events, session.events, "later calls must not touch the retired session")
    }

    private class FakeParseSession(
        val response: PostgresVerifier.ParseResponse = PostgresVerifier.ParseResponse.Complete(txStatus = 'I'),
        val failure: Throwable? = null,
        val closeFailure: Throwable? = null,
    ) : PostgresVerifier.ParseSession {
        val events = mutableListOf<String>()
        var closed = false

        override fun parseOnly(sql: String, queryBytes: ByteArray): PostgresVerifier.ParseResponse {
            check(!closed) { "retired session reused" }
            events += "parseOnly"
            failure?.let { throw it }
            return response
        }

        override fun close() {
            events += "close"
            closeFailure?.let { throw it }
            closed = true
        }
    }

    private fun withLoopbackPgServer(
        handler: (DataInputStream, DataOutputStream) -> Unit,
        block: (Int) -> Unit,
    ) {
        val serverFailure = AtomicReference<Throwable?>()
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { serverSocket ->
            serverSocket.soTimeout = 5_000
            val thread = Thread({
                try {
                    serverSocket.accept().use { client ->
                        client.soTimeout = 5_000
                        val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                        val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))
                        handler(input, output)
                    }
                } catch (e: Throwable) {
                    serverFailure.set(e)
                }
            }, "fake-pg-v3-server").apply {
                isDaemon = true
                start()
            }
            try {
                block(serverSocket.localPort)
            } finally {
                thread.join(5_000)
            }
        }
        assertNull(serverFailure.get(), "fake loopback PG server failed: ${serverFailure.get()}")
    }

    private fun readStartup(input: DataInputStream): Map<String, String> {
        val length = input.readInt()
        val protocol = input.readInt()
        assertEquals(196608, protocol, "must use PostgreSQL V3 protocol")
        val payload = ByteArray(length - 8)
        input.readFully(payload)
        val params = LinkedHashMap<String, String>()
        var i = 0
        while (i < payload.size && payload[i] != 0.toByte()) {
            val keyEnd = indexOfByte(payload, 0.toByte(), i)
            val key = String(payload, i, keyEnd - i, Charsets.UTF_8)
            val valEnd = indexOfByte(payload, 0.toByte(), keyEnd + 1)
            val value = String(payload, keyEnd + 1, valEnd - keyEnd - 1, Charsets.UTF_8)
            params[key] = value
            i = valEnd + 1
        }
        return params
    }

    private fun drainFrame(input: DataInputStream) {
        input.readUnsignedByte()
        val len = input.readInt()
        val payload = ByteArray(len - 4)
        if (payload.isNotEmpty()) input.readFully(payload)
    }

    private fun sendHardenedStartupOk(output: DataOutputStream) {
        sendStartupOk(
            output,
            mapOf(
                "client_encoding" to "UTF8",
                "standard_conforming_strings" to "on",
                "is_superuser" to "off",
                "default_transaction_read_only" to "on",
            ),
        )
    }

    private fun sendStartupOk(output: DataOutputStream, params: Map<String, String>) {
        sendMessage(output, 'R', byteArrayOf(0, 0, 0, 0))
        for ((k, v) in params) {
            val buf = ByteArrayOutputStream()
            buf.write(k.toByteArray(Charsets.UTF_8))
            buf.write(0)
            buf.write(v.toByteArray(Charsets.UTF_8))
            buf.write(0)
            sendMessage(output, 'S', buf.toByteArray())
        }
        sendMessage(output, 'Z', byteArrayOf('I'.code.toByte()))
        output.flush()
    }

    private fun sendMessage(output: DataOutputStream, type: Char, payload: ByteArray) {
        output.writeByte(type.code)
        output.writeInt(4 + payload.size)
        output.write(payload)
    }

    private fun fieldPayload(vararg fields: Pair<String, String>): ByteArray {
        val buf = ByteArrayOutputStream()
        for ((code, value) in fields) {
            buf.write(code[0].code)
            buf.write(value.toByteArray(Charsets.UTF_8))
            buf.write(0)
        }
        buf.write(0)
        return buf.toByteArray()
    }

    private fun indexOfByte(bytes: ByteArray, target: Byte, start: Int): Int {
        for (i in start until bytes.size) {
            if (bytes[i] == target) return i
        }
        return -1
    }
}
