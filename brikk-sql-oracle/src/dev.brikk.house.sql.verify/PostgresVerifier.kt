package dev.brikk.house.sql.verify

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Verifies SQL against a **real PostgreSQL engine** (Zonky `embedded-postgres`) using
 * PostgreSQL's V3 extended-query protocol **`Parse` (`numParams = 0`) + `Sync`** without
 * ever describing, binding, or executing the statement. Because PostgreSQL has no mature JVM
 * binding of `libpg_query`, this oracle boots an embedded PG server and discriminates grammar
 * rejection from catalog/semantic failure **by SQLSTATE**: PG parses fully before resolving
 * names, so a syntax-class error means the grammar rejected the SQL, while an "undefined
 * table/column/function" error means the grammar *accepted* it (and only the empty catalog
 * complained) — which is exactly what this oracle answers.
 *
 * ### How each statement is checked (parse-only, zero execution)
 *  1. Client preflight enforces per-input safety and resource budgets before touching the wire
 *     (without retiring an open session):
 *     - **SQL byte budget** ([MAX_SQL_UTF8_BYTES], 1 MiB UTF-8): oversized SQL returns
 *       [VerifyResult.Unavailable] with no grammar claim.
 *     - **NUL (`\u0000`) & strict UTF-16 validation**: NUL bytes and unpaired UTF-16 surrogates
 *       (via `CharsetEncoder` with [CodingErrorAction.REPORT]) return [VerifyResult.Rejected]
 *       with the exact UTF-16 offset.
 *     - **Minimal empty check**: whitespace, `--` comments, closed nested `/* ... */` comments,
 *       and `;`-only input returns [VerifyResult.Rejected] (`found 0`), because PostgreSQL's
 *       `exec_parse_message` legally sends `ParseComplete` on zero statements. Unterminated
 *       block comments pass through to PostgreSQL for `42601`. No SQL grammar or statement
 *       splitting is attempted on the client.
 *     - **Conservative raw `$N` parameter budget** ([MAX_RAW_PARAM_INDEX], 65535): any raw
 *       `$[0-9]+` above 65535 returns [VerifyResult.Unavailable] with no grammar claim so
 *       PostgreSQL's `parse_param.c` cannot be forced into giant `Oid[]` allocations.
 *  2. The validated UTF-8 SQL is sent verbatim over a direct PostgreSQL V3 loopback connection
 *     in a single **`Parse`** message (unnamed prepared statement `""`, **0 declared parameter
 *     OIDs**) followed by **`Sync`** — never `SimpleQuery`, never `Describe`, never `Bind`,
 *     never `Execute`, and never rolled-back execution. PostgreSQL's `exec_parse_message` is the
 *     sole authority for statement boundaries and SQL grammar across all statement kinds: DML
 *     (`SELECT`, `INSERT`, `UPDATE`, `DELETE`, `VALUES`, `MERGE`) as well as DDL and utility
 *     statements (`CREATE`, `ALTER`, `DROP`, `CREATE RULE ... DO ALSO (...; ...)`,
 *     `BEGIN ATOMIC`, `GRANT`, `REVOKE`, `COMMENT`, `TRUNCATE`, `ANALYZE`, `VACUUM`, `COPY`,
 *     `DO`, etc.). Multi-statement input is rejected by PostgreSQL with `42601`, and utility
 *     statements stop at `CMD_UTILITY` without invoking `ProcessUtility`.
 *  3. The wire decoder strictly requires **exactly one** `ParseComplete` OR **exactly one**
 *     valid `ErrorResponse` (well-formed framing, severity, 5-char SQLSTATE, non-empty message,
 *     valid positive position if present), followed by `ReadyForQuery('I')` within the exchange
 *     deadline. Duplicates, mixed frames, truncated/missing fields, unexpected message types,
 *     non-idle or malformed terminal status, `FATAL`/`PANIC` errors, and timeouts fail closed as
 *     [VerifyResult.Unavailable] for the **current** call and retire the session and embedded
 *     server.
 *  4. Because the SQL is sent without any `"PREPARE <name> AS "` wrapper, server error positions
 *     map directly to 1-based code-point offsets in the input SQL for all SQLSTATEs, and using
 *     the unnamed prepared statement accumulates no `DEALLOCATE` state.
 *  5. **Defense in depth & host scope:** on startup, the embedded instance bootstraps an
 *     unprivileged, read-only role (`brikk_verifier` with `NOSUPERUSER NOCREATEDB NOCREATEROLE
 *     NOREPLICATION NOBYPASSRLS LOGIN`, `default_transaction_read_only = on`,
 *     `standard_conforming_strings = on`, and `statement_timeout`) and closes the bootstrap
 *     superuser connection. The parse-only V3 session connects as `brikk_verifier` and requires
 *     startup `ParameterStatus` invariants (`is_superuser=off`,
 *     `default_transaction_read_only=on`, `standard_conforming_strings=on`,
 *     `client_encoding=UTF8`). Like Zonky `EmbeddedPostgres` itself (`initdb -A trust` on
 *     loopback), this oracle relies on loopback trust auth (`AuthenticationOk`) and is intended
 *     only for **non-shared, offline/local hosts** (corpus gates and local verification), not
 *     multi-tenant hosts where untrusted local processes share loopback.
 *
 * ### SQLSTATE partition (PostgreSQL "Appendix A. PostgreSQL Error Codes")
 * [VerifyResult.Accepted] means "the grammar parsed this". The curated [SEMANTIC_ACCEPT] set below is
 * the class of errors that can ONLY arise after a successful parse (name/type resolution,
 * catalog lookups and privilege checks). Everything in the
 * syntax family (`42601` and the parse-time subset of class 42) is a real grammar reject.
 *
 * Connection failures (class 08) and fatal backend errors return [VerifyResult.Unavailable] and
 * retire the session. Query cancellation (`57014`, e.g. `statement_timeout`) followed by idle
 * `ReadyForQuery('I')` returns a per-input [VerifyResult.Unavailable] without retiring the
 * healthy session. Class 54 limits and curated semantic codes return [VerifyResult.Accepted].
 * All other codes, including syntax errors and unknown codes, return [VerifyResult.Rejected]
 * with the SQLSTATE and message preserved. This risks a false reject on an exotic *semantic*
 * code we didn't enumerate — that is the deliberate trade: the corpus gate's known-failures
 * ledger surfaces any such misclassification (a statement we know is grammatical showing up
 * rejected), and the fix is to add its SQLSTATE to [SEMANTIC_ACCEPT]. The partition is thus
 * self-correcting against the corpus rather than guessed permissive.
 *
 * ### Lifecycle & cost
 * Boot is expensive: the first [verify] extracts the classpath-provided native PG archive and
 * launches `initdb` + `postgres` (~1-3s warm). Hold ONE
 * instance for the process/session; per-[verify] cost after boot is sub-millisecond. [verify]
 * is `@Synchronized` (single shared parse-only wire session, like [DuckdbVerifier]). Call [close]
 * to stop the embedded server; the JVM shutdown reclaims it otherwise. After [close] or any
 * sticky unavailability (startup, connection, protocol, or state failure), [verify] and
 * [verifyExpression] return [VerifyResult.Unavailable] for every input without reconnecting.
 * Per-input resource budget hits return [VerifyResult.Unavailable] without retiring the session.
 * If embedded Postgres cannot be extracted, loaded, started, or connected on this host,
 * [verify] does not throw: it returns [VerifyResult.Unavailable]. That is deliberately distinct
 * from parser rejection.
 */
public class PostgresVerifier internal constructor(
    private val sessionFactory: (() -> ParseSession)? = null,
    private val startServer: () -> EmbeddedServer = { startDefaultEmbeddedServer() },
) : SqlVerifier, AutoCloseable {
    public constructor() : this(sessionFactory = null)

    override val engine: String = "postgres"

    private var server: EmbeddedServer? = null
    private var lazySession: ParseSession? = null
    private var unavailableReason: String? = null
    private var closed = false

    /** Starts embedded Postgres once; startup failure is host availability, not an SQL result. */
    private fun sessionOrNull(): ParseSession? {
        lazySession?.let { return it }
        if (closed || unavailableReason != null) return null
        return try {
            val session = sessionFactory?.invoke() ?: openEmbeddedSession()
            lazySession = session
            session
        } catch (error: Throwable) {
            val rethrow = error !is Exception && error !is LinkageError
            markUnavailable(
                action = "embedded Postgres could not start",
                error = error,
                primaryFailure = error.takeIf { rethrow },
            )
            if (rethrow) throw error
            null
        }
    }

    private fun openEmbeddedSession(): ParseSession {
        val started = startServer()
        server = started
        return started.openParseSession()
    }

    private fun closeResources() {
        val session = lazySession
        val embeddedServer = server
        lazySession = null
        server = null
        var firstError: Throwable? = null
        try {
            session?.close()
        } catch (_: Exception) {
        } catch (error: Throwable) {
            firstError = error
        }
        try {
            embeddedServer?.close()
        } catch (_: Exception) {
        } catch (error: Throwable) {
            if (firstError == null) {
                firstError = error
            } else if (firstError !== error) {
                firstError.addSuppressed(error)
            }
        }
        if (firstError != null) throw firstError
    }

    private fun markUnavailable(action: String, error: Throwable, primaryFailure: Throwable? = null) {
        if (unavailableReason == null) {
            unavailableReason = "PostgreSQL verification was not performed: $action " +
                "(${error::class.simpleName}: ${error.message ?: "no detail"})."
        }
        try {
            closeResources()
        } catch (closeError: Throwable) {
            if (primaryFailure != null) {
                if (primaryFailure !== closeError) primaryFailure.addSuppressed(closeError)
            } else {
                throw closeError
            }
        }
    }

    private fun unavailableResult(): VerifyResult = VerifyResult.Unavailable(
        unavailableReason ?: if (closed) {
            CLOSED_REASON
        } else {
            "PostgreSQL verification was not performed: embedded Postgres is unavailable."
        },
    )

    /**
     * PG has no standalone expression parser over the wire, so the fragment is wrapped as
     * `SELECT <expr>` and verified as a statement. Positions on line 1 are shifted back past
     * the `SELECT ` prefix (best-effort).
     */
    override fun verifyExpression(sql: String): VerifyResult =
        verify("$WRAPPER_PREFIX$sql").withoutPrefix(WRAPPER_PREFIX)

    @Synchronized
    override fun verify(sql: String): VerifyResult {
        if (closed || unavailableReason != null) return unavailableResult()
        if (sql.length > MAX_SQL_UTF8_BYTES) {
            return VerifyResult.Unavailable(SQL_BYTE_BUDGET_REASON)
        }
        val nulOffset = sql.indexOf('\u0000')
        if (nulOffset >= 0) {
            return VerifyResult.Rejected(
                VerifyError.atOffset(sql, NUL_CHARACTER_ERROR, nulOffset),
            )
        }
        val queryBytes = when (val encoded = encodeUtf8Strict(sql)) {
            is Utf8EncodeResult.Ok -> encoded.bytes
            is Utf8EncodeResult.InvalidUtf16 -> return VerifyResult.Rejected(
                VerifyError.atOffset(sql, INVALID_UTF16_ERROR, encoded.offset),
            )
            Utf8EncodeResult.ExceedsBudget -> return VerifyResult.Unavailable(SQL_BYTE_BUDGET_REASON)
        }
        if (isEmptySql(sql)) {
            return VerifyResult.Rejected(
                VerifyError("PostgreSQL verification requires exactly one SQL statement; found 0."),
            )
        }
        if (exceedsRawParamBudget(sql)) {
            return VerifyResult.Unavailable(RAW_PARAM_BUDGET_REASON)
        }
        val session = sessionOrNull() ?: return unavailableResult()
        return parseOnly(sql, queryBytes, session)
    }

    /**
     * Parses [sql] (strictly UTF-8 encoded as [queryBytes]) via PostgreSQL's V3 extended-query
     * `Parse` (`numParams = 0`) + `Sync` without describing, binding, executing, or opening a
     * transaction. Fails closed as [VerifyResult.Unavailable] for the current call and retires
     * on any wire/protocol/state violation.
     */
    private fun parseOnly(sql: String, queryBytes: ByteArray, session: ParseSession): VerifyResult {
        val response = try {
            session.parseOnly(sql, queryBytes)
        } catch (e: IOException) {
            markUnavailable("parse-only wire protocol failed", e)
            return unavailableResult()
        } catch (e: Throwable) {
            markUnavailable("parse-only protocol failed", e, primaryFailure = e)
            throw e
        }
        if (response.txStatus != 'I') {
            markUnavailable(
                "connection left idle state",
                IOException("PostgreSQL parse-only call left transaction status '${response.txStatus}'."),
            )
            return unavailableResult()
        }
        return when (response) {
            is ParseResponse.Complete -> VerifyResult.Accepted
            is ParseResponse.ServerError -> classify(sql, response)
        }
    }

    /**
     * Maps a PG error by SQLSTATE. Connection failures (class 08) and FATAL/PANIC backend errors
     * retire the session and return [VerifyResult.Unavailable]; `57014` (`query_canceled`, e.g.
     * `statement_timeout`) with idle `ReadyForQuery` returns per-input [VerifyResult.Unavailable]
     * without retiring the healthy session; class 54 limits and curated semantic codes return
     * [VerifyResult.Accepted]. All other codes return [VerifyResult.Rejected] with the SQLSTATE
     * and message preserved (conservative; see class KDoc).
     */
    private fun classify(sql: String, error: ParseResponse.ServerError): VerifyResult {
        val state = error.sqlState
        val severity = error.severity
        val detail = listOf(state, error.message.trim()).joinToString(": ")
        if (severity == "FATAL" || severity == "PANIC" || state.startsWith("08")) {
            markUnavailable("connection failed", IOException(detail))
            return unavailableResult()
        }
        if (state == QUERY_CANCELED) {
            return VerifyResult.Unavailable("PostgreSQL verification was not performed: $detail.")
        }
        if (state.startsWith("54") || state in SEMANTIC_ACCEPT) {
            return VerifyResult.Accepted
        }
        return VerifyResult.Rejected(
            error.position?.let { VerifyError.atCodePoint(sql, detail, it - 1) } ?: VerifyError(detail),
        )
    }

    @Synchronized
    override fun close() {
        closed = true
        unavailableReason = CLOSED_REASON
        closeResources()
    }

    internal interface ParseSession : AutoCloseable {
        fun parseOnly(sql: String, queryBytes: ByteArray): ParseResponse
    }

    internal sealed interface ParseResponse {
        val txStatus: Char

        data class Complete(override val txStatus: Char = 'I') : ParseResponse

        data class ServerError(
            val sqlState: String,
            val message: String,
            val position: Int?,
            val severity: String,
            override val txStatus: Char = 'I',
        ) : ParseResponse
    }

    internal interface EmbeddedServer : AutoCloseable {
        fun openParseSession(): ParseSession
    }

    private sealed interface Utf8EncodeResult {
        data class Ok(val bytes: ByteArray) : Utf8EncodeResult
        data class InvalidUtf16(val offset: Int) : Utf8EncodeResult
        data object ExceedsBudget : Utf8EncodeResult
    }

    /**
     * Minimal PostgreSQL V3 wire-protocol client restricted strictly to `Startup`, `Parse`
     * (unnamed statement, 0 declared parameter OIDs) + `Sync`, and `Terminate`. Never emits
     * `SimpleQuery`, `Describe`, `Bind`, or `Execute`.
     */
    internal class PgV3ParseSession private constructor(
        private val socket: Socket,
        private val input: DataInputStream,
        private val output: DataOutputStream,
        private val exchangeTimeoutMillis: Long,
    ) : ParseSession {
        private val parameterStatuses = mutableMapOf<String, String>()

        private fun startup(user: String, database: String) {
            val deadlineNanos = System.nanoTime() + exchangeTimeoutMillis * 1_000_000L
            val params = ByteArrayOutputStream()
            fun writeCString(value: String) {
                params.write(value.toByteArray(Charsets.UTF_8))
                params.write(0)
            }
            writeCString("user")
            writeCString(user)
            writeCString("database")
            writeCString(database)
            writeCString("client_encoding")
            writeCString("UTF8")
            params.write(0)

            val paramBytes = params.toByteArray()
            output.writeInt(4 + 4 + paramBytes.size)
            output.writeInt(PROTOCOL_VERSION_3_0)
            output.write(paramBytes)
            output.flush()

            var sawAuthOk = false
            while (true) {
                val (type, payload) = readMessage(deadlineNanos)
                when (type) {
                    'R' -> {
                        if (sawAuthOk) {
                            throw IOException("Duplicate PostgreSQL Authentication message during startup.")
                        }
                        if (payload.size != 4) {
                            throw IOException("Malformed PostgreSQL Authentication message (${payload.size} bytes).")
                        }
                        val authCode = readInt32(payload, 0)
                        if (authCode != 0) {
                            throw IOException("Unsupported PostgreSQL authentication request code: $authCode.")
                        }
                        sawAuthOk = true
                    }
                    'S' -> recordParameterStatus(payload)
                    'K' -> {
                        if (payload.size != 8) {
                            throw IOException("Malformed PostgreSQL BackendKeyData (${payload.size} bytes).")
                        }
                    }
                    'N' -> validateFieldList(payload, "NoticeResponse")
                    'E' -> {
                        val err = parseStrictErrorFields(payload)
                        throw IOException("PostgreSQL startup rejected: ${err.sqlState}: ${err.message}")
                    }
                    'Z' -> {
                        if (payload.size != 1) {
                            throw IOException("Malformed PostgreSQL ReadyForQuery (${payload.size} bytes).")
                        }
                        val txStatus = (payload[0].toInt() and 0xFF).toChar()
                        if (!sawAuthOk) {
                            throw IOException("PostgreSQL ReadyForQuery received before AuthenticationOk.")
                        }
                        if (txStatus != 'I') {
                            throw IOException("PostgreSQL startup left non-idle transaction status '$txStatus'.")
                        }
                        validateSessionParameters()
                        return
                    }
                    else -> throw IOException("Unexpected PostgreSQL startup message type '$type'.")
                }
            }
        }

        override fun parseOnly(sql: String, queryBytes: ByteArray): ParseResponse {
            val deadlineNanos = System.nanoTime() + exchangeTimeoutMillis * 1_000_000L
            val parseLength = 4L + 1L + queryBytes.size.toLong() + 1L + 2L
            if (parseLength > Int.MAX_VALUE) {
                throw IOException("SQL statement exceeds PostgreSQL wire message length limit.")
            }
            // Parse ('P'): unnamed statement "", raw UTF-8 SQL, 0 declared parameter OIDs.
            output.writeByte('P'.code)
            output.writeInt(parseLength.toInt())
            output.writeByte(0)
            output.write(queryBytes)
            output.writeByte(0)
            output.writeShort(0)
            // Sync ('S'): complete extended-query parse cycle without Describe, Bind, or Execute.
            output.writeByte('S'.code)
            output.writeInt(4)
            output.flush()

            var sawParseComplete = false
            var errorFields: ErrorFields? = null
            while (true) {
                val (type, payload) = readMessage(deadlineNanos)
                when (type) {
                    '1' -> {
                        if (payload.isNotEmpty()) {
                            throw IOException("Malformed PostgreSQL ParseComplete (${payload.size} bytes).")
                        }
                        if (sawParseComplete || errorFields != null) {
                            throw IOException("Duplicate or mixed PostgreSQL ParseComplete.")
                        }
                        sawParseComplete = true
                    }
                    'E' -> {
                        if (sawParseComplete || errorFields != null) {
                            throw IOException("Duplicate or mixed PostgreSQL ErrorResponse.")
                        }
                        val parsed = parseStrictErrorFields(payload)
                        if (parsed.severity == "FATAL" || parsed.severity == "PANIC") {
                            throw IOException("PostgreSQL backend terminated (${parsed.sqlState}: ${parsed.message}).")
                        }
                        errorFields = parsed
                    }
                    'S' -> {
                        recordParameterStatus(payload)
                        validateSessionParameters()
                    }
                    'N' -> validateFieldList(payload, "NoticeResponse")
                    'A' -> validateNotification(payload)
                    'Z' -> {
                        if (payload.size != 1) {
                            throw IOException("Malformed PostgreSQL ReadyForQuery (${payload.size} bytes).")
                        }
                        val txStatus = (payload[0].toInt() and 0xFF).toChar()
                        if (txStatus != 'I') {
                            throw IOException("PostgreSQL parse-only exchange ended in non-idle status '$txStatus'.")
                        }
                        if (errorFields != null) {
                            return ParseResponse.ServerError(
                                sqlState = errorFields.sqlState,
                                message = errorFields.message,
                                position = errorFields.position,
                                severity = errorFields.severity,
                                txStatus = txStatus,
                            )
                        }
                        if (sawParseComplete) {
                            return ParseResponse.Complete(txStatus = txStatus)
                        }
                        throw IOException("PostgreSQL returned ReadyForQuery without ParseComplete or ErrorResponse.")
                    }
                    else -> throw IOException("Unexpected PostgreSQL message type '$type' during parse-only check.")
                }
            }
        }

        private fun readMessage(deadlineNanos: Long): Pair<Char, ByteArray> {
            updateSocketTimeout(deadlineNanos)
            val type = input.readUnsignedByte().toChar()
            updateSocketTimeout(deadlineNanos)
            val length = input.readInt()
            if (length < 4 || length > MAX_INCOMING_MESSAGE_BYTES) {
                throw IOException("Invalid PostgreSQL wire message length $length for type '$type'.")
            }
            val payload = ByteArray(length - 4)
            if (payload.isNotEmpty()) {
                updateSocketTimeout(deadlineNanos)
                input.readFully(payload)
            }
            return type to payload
        }

        private fun updateSocketTimeout(deadlineNanos: Long) {
            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) {
                throw SocketTimeoutException("PostgreSQL wire exchange exceeded deadline.")
            }
            val remainingMillis = ((remainingNanos + 999_999L) / 1_000_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            socket.soTimeout = remainingMillis
        }

        private fun recordParameterStatus(payload: ByteArray) {
            val firstNul = indexOfByte(payload, 0.toByte(), 0)
            if (firstNul <= 0) {
                throw IOException("Malformed PostgreSQL ParameterStatus: missing name terminator.")
            }
            val secondNul = indexOfByte(payload, 0.toByte(), firstNul + 1)
            if (secondNul != payload.size - 1) {
                throw IOException("Malformed PostgreSQL ParameterStatus: malformed value terminator.")
            }
            val name = String(payload, 0, firstNul, Charsets.UTF_8)
            val value = String(payload, firstNul + 1, secondNul - firstNul - 1, Charsets.UTF_8)
            parameterStatuses[name] = value
        }

        private fun validateSessionParameters() {
            val encoding = parameterStatuses["client_encoding"]
            if (encoding == null || !encoding.equals("UTF8", ignoreCase = true)) {
                throw IOException("PostgreSQL parse-only session requires client_encoding=UTF8, got '${encoding ?: "missing"}'.")
            }
            val scs = parameterStatuses["standard_conforming_strings"]
            if (scs == null || !scs.equals("on", ignoreCase = true)) {
                throw IOException("PostgreSQL parse-only session requires standard_conforming_strings=on, got '${scs ?: "missing"}'.")
            }
            val superuser = parameterStatuses["is_superuser"]
            if (superuser == null || !superuser.equals("off", ignoreCase = true)) {
                throw IOException("PostgreSQL parse-only session must not run as superuser (is_superuser='${superuser ?: "missing"}').")
            }
            val readOnly = parameterStatuses["default_transaction_read_only"]
            if (readOnly == null || !readOnly.equals("on", ignoreCase = true)) {
                throw IOException(
                    "PostgreSQL parse-only session requires default_transaction_read_only=on, got '${readOnly ?: "missing"}'.",
                )
            }
        }

        override fun close() {
            try {
                try {
                    output.writeByte('X'.code)
                    output.writeInt(4)
                    output.flush()
                } catch (_: IOException) {
                }
            } finally {
                socket.close()
            }
        }

        private data class ErrorFields(
            val sqlState: String,
            val message: String,
            val position: Int?,
            val severity: String,
        )

        internal companion object {
            private const val PROTOCOL_VERSION_3_0 = 196608
            private const val CONNECT_TIMEOUT_MILLIS = 10_000
            private const val DEFAULT_EXCHANGE_TIMEOUT_MILLIS = 15_000L
            private const val MAX_INCOMING_MESSAGE_BYTES = 16 * 1024 * 1024

            fun open(
                port: Int,
                user: String,
                database: String,
                exchangeTimeoutMillis: Long = DEFAULT_EXCHANGE_TIMEOUT_MILLIS,
            ): PgV3ParseSession {
                val socket = Socket()
                try {
                    socket.tcpNoDelay = true
                    socket.soTimeout = exchangeTimeoutMillis.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                    socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), CONNECT_TIMEOUT_MILLIS)
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    val session = PgV3ParseSession(socket, input, output, exchangeTimeoutMillis)
                    session.startup(user, database)
                    return session
                } catch (error: Throwable) {
                    try {
                        socket.close()
                    } catch (closeError: Throwable) {
                        if (closeError !== error) error.addSuppressed(closeError)
                    }
                    throw error
                }
            }

            private fun readInt32(bytes: ByteArray, offset: Int): Int =
                ((bytes[offset].toInt() and 0xFF) shl 24) or
                    ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 3].toInt() and 0xFF)

            private fun indexOfByte(bytes: ByteArray, target: Byte, start: Int): Int {
                for (i in start until bytes.size) {
                    if (bytes[i] == target) return i
                }
                return -1
            }

            private fun isValidSqlState(state: String): Boolean =
                state.length == 5 && state.all { it in '0'..'9' || it in 'A'..'Z' }

            private fun validateFieldList(payload: ByteArray, messageName: String) {
                if (payload.isEmpty()) {
                    throw IOException("Malformed PostgreSQL $messageName: empty payload.")
                }
                var i = 0
                while (i < payload.size) {
                    if (payload[i] == 0.toByte()) {
                        if (i != payload.size - 1) {
                            throw IOException("Malformed PostgreSQL $messageName: trailing bytes after terminator.")
                        }
                        return
                    }
                    val end = indexOfByte(payload, 0.toByte(), i + 1)
                    if (end < 0) {
                        throw IOException("Malformed PostgreSQL $messageName: unterminated field.")
                    }
                    i = end + 1
                }
                throw IOException("Malformed PostgreSQL $messageName: missing terminator.")
            }

            private fun validateNotification(payload: ByteArray) {
                if (payload.size < 6) {
                    throw IOException("Malformed PostgreSQL NotificationResponse (${payload.size} bytes).")
                }
                val channelEnd = indexOfByte(payload, 0.toByte(), 4)
                if (channelEnd < 0) {
                    throw IOException("Malformed PostgreSQL NotificationResponse: unterminated channel.")
                }
                val payloadEnd = indexOfByte(payload, 0.toByte(), channelEnd + 1)
                if (payloadEnd != payload.size - 1) {
                    throw IOException("Malformed PostgreSQL NotificationResponse: malformed payload.")
                }
            }

            private fun parseStrictErrorFields(payload: ByteArray): ErrorFields {
                if (payload.isEmpty()) {
                    throw IOException("Malformed PostgreSQL ErrorResponse: empty payload.")
                }
                var sqlState: String? = null
                var message: String? = null
                var position: Int? = null
                var nonLocalizedSeverity: String? = null
                var localizedSeverity: String? = null
                var sawTerminator = false
                var i = 0
                while (i < payload.size) {
                    val code = (payload[i].toInt() and 0xFF).toChar()
                    if (code == '\u0000') {
                        if (i != payload.size - 1) {
                            throw IOException("Malformed PostgreSQL ErrorResponse: trailing bytes after terminator.")
                        }
                        sawTerminator = true
                        break
                    }
                    val start = i + 1
                    val end = indexOfByte(payload, 0.toByte(), start)
                    if (end < 0) {
                        throw IOException("Malformed PostgreSQL ErrorResponse: unterminated field '$code'.")
                    }
                    val value = String(payload, start, end - start, Charsets.UTF_8)
                    when (code) {
                        'C' -> sqlState = value
                        'M' -> message = value
                        'P' -> {
                            val parsed = value.toIntOrNull()
                            if (parsed == null || parsed <= 0) {
                                throw IOException("Malformed PostgreSQL ErrorResponse: invalid position '$value'.")
                            }
                            position = parsed
                        }
                        'V' -> nonLocalizedSeverity = value
                        'S' -> localizedSeverity = value
                    }
                    i = end + 1
                }
                if (!sawTerminator) {
                    throw IOException("Malformed PostgreSQL ErrorResponse: missing terminator.")
                }
                val severity = (nonLocalizedSeverity ?: localizedSeverity)?.takeIf { it.isNotEmpty() }
                    ?: throw IOException("Malformed PostgreSQL ErrorResponse: missing severity.")
                val state = sqlState?.takeIf { isValidSqlState(it) }
                    ?: throw IOException("Malformed PostgreSQL ErrorResponse: invalid SQLSTATE '${sqlState ?: "missing"}'.")
                val msg = message?.takeIf { it.isNotEmpty() }
                    ?: throw IOException("Malformed PostgreSQL ErrorResponse: missing message.")
                return ErrorFields(
                    sqlState = state,
                    message = msg,
                    position = position,
                    severity = severity,
                )
            }
        }
    }

    internal companion object {
        private const val WRAPPER_PREFIX = "SELECT "
        internal const val VERIFIER_ROLE = "brikk_verifier"
        internal const val MAX_SQL_UTF8_BYTES = 1 * 1024 * 1024
        internal const val MAX_RAW_PARAM_INDEX = 65_535
        internal const val STATEMENT_TIMEOUT_MILLIS = 10_000
        private const val QUERY_CANCELED = "57014"
        private const val CLOSED_REASON = "PostgreSQL verification was not performed: verifier is closed."
        private const val NUL_CHARACTER_ERROR = "PostgreSQL SQL must not contain NUL characters."
        private const val INVALID_UTF16_ERROR = "PostgreSQL SQL contains an unpaired UTF-16 surrogate."
        private const val SQL_BYTE_BUDGET_REASON =
            "PostgreSQL verification was not performed: SQL exceeds the $MAX_SQL_UTF8_BYTES-byte verification budget."
        private const val RAW_PARAM_BUDGET_REASON =
            "PostgreSQL verification was not performed: SQL exceeds the \$$MAX_RAW_PARAM_INDEX raw parameter budget."

        internal fun startDefaultEmbeddedServer(
            startEmbedded: () -> EmbeddedPostgres = { EmbeddedPostgres.builder().start() },
        ): EmbeddedServer {
            val pg = startEmbedded()
            return object : EmbeddedServer {
                override fun openParseSession(): ParseSession {
                    bootstrapVerifierRole(pg)
                    return PgV3ParseSession.open(pg.port, VERIFIER_ROLE, "postgres")
                }

                override fun close() {
                    pg.close()
                }
            }
        }

        private fun bootstrapVerifierRole(pg: EmbeddedPostgres) {
            pg.postgresDatabase.connection.use { bootstrap ->
                bootstrap.createStatement().use { stmt ->
                    val exists = stmt.executeQuery(
                        "SELECT 1 FROM pg_roles WHERE rolname = '$VERIFIER_ROLE'",
                    ).use { it.next() }
                    if (!exists) {
                        stmt.execute(
                            "CREATE ROLE $VERIFIER_ROLE NOSUPERUSER NOCREATEDB NOCREATEROLE " +
                                "NOREPLICATION NOBYPASSRLS LOGIN",
                        )
                    }
                    stmt.execute("ALTER ROLE $VERIFIER_ROLE SET default_transaction_read_only = on")
                    stmt.execute("ALTER ROLE $VERIFIER_ROLE SET standard_conforming_strings = on")
                    stmt.execute("ALTER ROLE $VERIFIER_ROLE SET statement_timeout = '${STATEMENT_TIMEOUT_MILLIS}ms'")
                }
            }
        }

        private fun encodeUtf8Strict(sql: String): Utf8EncodeResult {
            if (sql.length > MAX_SQL_UTF8_BYTES) return Utf8EncodeResult.ExceedsBudget
            val encoder = Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val inBuf = CharBuffer.wrap(sql)
            val capacity = minOf(sql.length.toLong() * 3L, MAX_SQL_UTF8_BYTES.toLong()).toInt()
            val outBuf = ByteBuffer.allocate(capacity)
            val result = encoder.encode(inBuf, outBuf, true)
            if (result.isMalformed || result.isUnmappable) {
                return Utf8EncodeResult.InvalidUtf16(inBuf.position())
            }
            if (result.isOverflow) {
                return Utf8EncodeResult.ExceedsBudget
            }
            if (encoder.flush(outBuf).isOverflow) {
                return Utf8EncodeResult.ExceedsBudget
            }
            val bytes = ByteArray(outBuf.position())
            outBuf.flip()
            outBuf.get(bytes)
            return Utf8EncodeResult.Ok(bytes)
        }

        /**
         * Conservative raw `$N` budget check (not a SQL parser). Refuses inputs containing any
         * raw `$[0-9]+` above [MAX_RAW_PARAM_INDEX] before sending so PostgreSQL's `parse_param.c`
         * cannot be forced into giant `Oid[]` allocations.
         */
        private fun exceedsRawParamBudget(sql: String): Boolean {
            var i = 0
            val len = sql.length
            while (i < len) {
                if (sql[i] == '$' && i + 1 < len && sql[i + 1] in '0'..'9') {
                    var j = i + 1
                    var value = 0
                    while (j < len && sql[j] in '0'..'9') {
                        value = value * 10 + (sql[j] - '0')
                        if (value > MAX_RAW_PARAM_INDEX) return true
                        j++
                    }
                    i = j
                } else {
                    i++
                }
            }
            return false
        }

        /**
         * Returns true iff [sql] contains zero PostgreSQL tokens (only ASCII SQL whitespace,
         * `--` line comments, closed nested `/* ... */` block comments, and `;`). Unterminated
         * block comments return false so PostgreSQL reports `42601`.
         */
        private fun isEmptySql(sql: String): Boolean {
            var i = 0
            val len = sql.length
            while (i < len) {
                val c = sql[i]
                when {
                    c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' || c == '\u000B' || c == ';' -> i++
                    c == '-' && i + 1 < len && sql[i + 1] == '-' -> {
                        i += 2
                        while (i < len && sql[i] != '\n' && sql[i] != '\r') i++
                    }
                    c == '/' && i + 1 < len && sql[i + 1] == '*' -> {
                        var depth = 1
                        i += 2
                        while (i < len && depth > 0) {
                            if (sql[i] == '/' && i + 1 < len && sql[i + 1] == '*') {
                                depth++
                                i += 2
                            } else if (sql[i] == '*' && i + 1 < len && sql[i + 1] == '/') {
                                depth--
                                i += 2
                            } else {
                                i++
                            }
                        }
                        if (depth > 0) return false
                    }
                    else -> return false
                }
            }
            return true
        }

        /**
         * SQLSTATEs that can only occur AFTER a successful parse => grammar accepted the SQL.
         * Citations are to PostgreSQL "Appendix A. PostgreSQL Error Codes".
         *
         * Class 42 (Syntax Error or Access Rule Violation) — the *access-rule/resolution*
         * half only; `42601 syntax_error` is deliberately excluded (that is the parse reject).
         * Class 22 (Data Exception), 3D/3F (invalid catalog/schema
         * name), 55 (object-not-in-prerequisite-state), 53 (insufficient resources), 25
         * (invalid transaction state) are all post-parse conditions.
         */
        private val SEMANTIC_ACCEPT: Set<String> = setOf(
            // --- Class 42: name/type resolution & access rules (NOT syntax) ---
            "42501", // insufficient_privilege
            "42846", // cannot_coerce
            "42803", // grouping_error
            "42P20", // windowing_error
            "42P19", // invalid_recursion
            "42830", // invalid_foreign_key
            "42P18", // indeterminate_datatype
            "42P21", // collation_mismatch
            "42P22", // indeterminate_collation
            "42809", // wrong_object_type
            "428C9", // generated_always
            "42939", // reserved_name
            "42804", // datatype_mismatch
            "42P10", // invalid_column_reference
            "42611", // invalid_column_definition
            "42P17", // invalid_object_definition
            "42P16", // invalid_table_definition
            "42P15", // invalid_schema_definition
            "42P14", // invalid_prepared_statement_definition
            "42P13", // invalid_function_definition
            "42P12", // invalid_database_definition
            "42P11", // invalid_cursor_definition
            "42622", // name_too_long
            "42710", // duplicate_object
            "42712", // duplicate_alias
            "42701", // duplicate_column
            "42P03", // duplicate_cursor
            "42P04", // duplicate_database
            "42723", // duplicate_function
            "42P05", // duplicate_prepared_statement
            "42P06", // duplicate_schema
            "42P07", // duplicate_table
            "42P08", // ambiguous_parameter
            "42P09", // ambiguous_alias
            "42702", // ambiguous_column
            "42725", // ambiguous_function
            "42704", // undefined_object
            "42703", // undefined_column
            "42883", // undefined_function
            "42P01", // undefined_table
            "42P02", // undefined_parameter
            // --- Class 3D / 3F: catalog / schema name resolution ---
            "3D000", // invalid_catalog_name
            "3F000", // invalid_schema_name
            // --- Class 22: data exceptions surfaced during analysis/const-folding ---
            "22003", // numeric_value_out_of_range
            "22007", // invalid_datetime_format
            "22008", // datetime_field_overflow
            "2201B", // invalid_regular_expression
            "22023", // invalid_parameter_value
            "22021", // character_not_in_repertoire (e.g. bytes not valid for the DB encoding)
            "22P02", // invalid_text_representation (e.g. bad literal cast)
            "22P03", // invalid_binary_representation
            "22032", // invalid_json_text
            "22034", // more_than_one_sql_json_item (after native JSON path evaluation)
            "22035", // no_sql_json_item (after native JSON path evaluation)
            "2203A", // sql_json_member_not_found
            // --- Class 55: object not in prerequisite state (parses, wrong state) ---
            "55000", // object_not_in_prerequisite_state
            "55006", // object_in_use
            // --- Class 53: insufficient resources (runtime, post-parse) ---
            "53000", // insufficient_resources
            // --- Class 25: invalid transaction state (statement parsed) ---
            "25001", // active_sql_transaction
            "25P02", // in_failed_sql_transaction
        )
    }
}
