package dev.brikk.house.sql

import dev.brikk.house.sql.ast.Anonymous
import dev.brikk.house.sql.ast.ColumnDef
import dev.brikk.house.sql.ast.DType
import dev.brikk.house.sql.ast.DataType
import dev.brikk.house.sql.ast.Identifier
import dev.brikk.house.sql.ast.Literal
import dev.brikk.house.sql.ast.args
import dev.brikk.house.sql.dialects.Dialects
import dev.brikk.house.sql.optimizer.DatafusionTypes
import dev.brikk.house.sql.optimizer.dataTypeFromStr
import dev.brikk.house.sql.shape.SqlFragment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Regressions for Arrow type field and `ai_decide` JSON scanning in [DatafusionTypes] (RN-06). */
class DatafusionTypesTest {

    private fun aiDecideType(questions: String): DataType = assertNotNull(
        DatafusionTypes.infer(
            Anonymous(args("this" to "ai_decide", "expressions" to listOf(Literal.string("body"), Literal.string(questions)))),
            Dialects.SPICE,
        )
    )

    @Test
    fun malformedLongBackslashFieldsFinishLinearlyWithoutBacktrackingOrStackOverflow() {
        val malformed = listOf(
            "Struct(\"${"\\".repeat(200)}\")",
            "Struct(\"${"\\".repeat(20_000)}\")",
            "Struct(\"${"\\".repeat(2_000)}\" trailing)",
            "Struct(\"${"\\".repeat(201)})",
            "Struct(\"${"a\\\"".repeat(5_000)}\")",
            "Struct(\"${"\\".repeat(1_000)}\": NotAType)",
            "List(\"${"\\".repeat(2_000)}\")",
            "Map(\"${"\\".repeat(2_000)}\", unsorted)",
        )
        val started = TimeSource.Monotonic.markNow()
        for (input in malformed) {
            assertNull(DatafusionTypes.parse(input), "expected null for malformed Arrow type (length ${input.length})")
        }
        assertTrue(started.elapsedNow() < 5.seconds, "malformed Arrow fields took too long: ${started.elapsedNow()}")
    }

    @Test
    fun malformedArrowCastAndDataTypeFromStrDoNotHang() {
        val payload = "Struct(\"${"\\".repeat(200)}\")"
        val sql = "SELECT arrow_cast(1, '$payload') AS v"
        val started = TimeSource.Monotonic.markNow()
        for (dialect in listOf("datafusion", "spice")) {
            val shape = SqlFragment(sql, dialect).outputShape()
            assertEquals("UNKNOWN", shape.columns.single().type, dialect)
            // The generic SQL type parser accepts STRUCT after native Arrow parsing declines it.
            val fallback = dataTypeFromStr(payload, Dialects.forName(dialect))
            assertEquals(DType.STRUCT, fallback.thisArg)
            assertNull(fallback.meta[DatafusionTypes.NATIVE])
        }
        assertTrue(started.elapsedNow() < 5.seconds, "arrow_cast / dataTypeFromStr took too long: ${started.elapsedNow()}")
    }

    @Test
    fun longValidStructFieldNamesParseLinearlyWithoutStackOverflow() {
        val plainName = "a".repeat(20_000)
        val plain = assertNotNull(DatafusionTypes.parse("Struct(\"$plainName\": Int64)"))
        assertEquals(DType.STRUCT, plain.thisArg)
        val plainCol = plain.expressionsArg.single() as ColumnDef
        assertEquals(plainName, (plainCol.thisArg as Identifier).name)
        assertEquals(DType.BIGINT, (plainCol.args["kind"] as DataType).thisArg)
        assertEquals(true, (plainCol.args["kind"] as DataType).args["nullable"])

        val backslashCount = 5_000
        val escapedName = "\\\\".repeat(backslashCount)
        val escaped = assertNotNull(DatafusionTypes.parse("Struct(\"$escapedName\": non-null Utf8)"))
        val escapedCol = escaped.expressionsArg.single() as ColumnDef
        assertEquals("\\".repeat(backslashCount), (escapedCol.thisArg as Identifier).name)
        assertEquals(DType.VARCHAR, (escapedCol.args["kind"] as DataType).thisArg)
        assertEquals(false, (escapedCol.args["kind"] as DataType).args["nullable"])
    }

    @Test
    fun validAndInvalidStructFieldEscapingSemanticsArePreserved() {
        val parsed = assertNotNull(
            DatafusionTypes.parse(
                "Struct(\"a\\\"b\": Int64, \"c\\\\d\": non-null Boolean, \"e\\\\\": Utf8, \"\": Int32, \"x\\ny\": Float64)"
            )
        )
        assertEquals(DType.STRUCT, parsed.thisArg)
        val cols = parsed.expressionsArg.map { it as ColumnDef }
        assertEquals(listOf("a\"b", "c\\d", "e\\", "", "x\ny"), cols.map { (it.thisArg as Identifier).name })
        assertEquals(
            listOf(DType.BIGINT, DType.BOOLEAN, DType.VARCHAR, DType.INT, DType.DOUBLE),
            cols.map { (it.args["kind"] as DataType).thisArg },
        )
        assertEquals(
            listOf(true, false, true, true, true),
            cols.map { (it.args["kind"] as DataType).args["nullable"] },
        )

        for (bad in listOf(
            "Struct(\"a\" : Int64)",
            "Struct(\"a\nb\": Int64)",
            "Struct(\"a\": Int64\nInt64)",
            "Struct(\"\\x\": Int64)",
            "Struct(a: Int64)",
            "Struct(\"unterminated: Int64)",
        )) {
            assertNull(DatafusionTypes.parse(bad), bad)
        }
    }

    @Test
    fun longValidAndEscapedAiDecideJsonParsesLinearlyWithoutStackOverflow() {
        val started = TimeSource.Monotonic.markNow()

        val longPlainInstructions = "a".repeat(20_000)
        val longPlainJson = """{"urgent":{"type":"noul","instructions":"$longPlainInstructions"}}"""
        val longPlainType = aiDecideType(longPlainJson)
        assertEquals(DType.STRUCT, longPlainType.thisArg)
        assertEquals(listOf("urgent"), longPlainType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name })
        val sqlShape = SqlFragment(
            "WITH q AS (SELECT ai_decide('body', '$longPlainJson') AS d) SELECT q.d.urgent.probability FROM q",
            "spice",
        ).outputShape()
        assertEquals("DOUBLE", sqlShape.columns.single().type)

        val longEscapedInstructions = "\\\"".repeat(5_000) + "\\\\".repeat(5_000) + "{}[],:\\\"\\\\".repeat(1_000)
        val longEscapedJson = """{"decision":{"type":"choice","instructions":"$longEscapedInstructions","criteria":{"yes":"ok"}}}"""
        val longEscapedType = aiDecideType(longEscapedJson)
        assertEquals(DType.STRUCT, longEscapedType.thisArg)
        assertEquals(listOf("decision"), longEscapedType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name })
        val escapedSqlShape = SqlFragment(
            "WITH q AS (SELECT ai_decide('body', '$longEscapedJson') AS d) SELECT q.d.decision.choice FROM q",
            "spice",
        ).outputShape()
        assertEquals("VARCHAR", escapedSqlShape.columns.single().type)

        val longKey = "q".repeat(20_000)
        val longKeyType = aiDecideType("""{"$longKey":{"type":"noul","instructions":"ok"}}""")
        assertEquals(DType.STRUCT, longKeyType.thisArg)
        assertEquals(listOf(longKey), longKeyType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name })

        val escapedKeyCount = 5_000
        val escapedBackslashKey = "\\\\".repeat(escapedKeyCount)
        val escapedBackslashKeyType = aiDecideType("""{"$escapedBackslashKey":{"type":"noul","instructions":"ok"}}""")
        assertEquals(DType.STRUCT, escapedBackslashKeyType.thisArg)
        assertEquals(
            listOf("\\".repeat(escapedKeyCount)),
            escapedBackslashKeyType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name },
        )

        val escapedQuoteKey = "a\\\"".repeat(escapedKeyCount)
        val escapedQuoteKeyType = aiDecideType("""{"$escapedQuoteKey":{"type":"noul","instructions":"ok"}}""")
        assertEquals(DType.STRUCT, escapedQuoteKeyType.thisArg)
        assertEquals(
            listOf("a\"".repeat(escapedKeyCount)),
            escapedQuoteKeyType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name },
        )

        assertTrue(started.elapsedNow() < 5.seconds, "long ai_decide JSON took too long: ${started.elapsedNow()}")
    }

    @Test
    fun aiDecideJsonDuplicateKeyTrackingSemanticsArePreserved() {
        val longEscapedValue = "\\\"".repeat(5_000) + "\\\\".repeat(5_000)
        val duplicates = listOf(
            // Top-level duplicate keys separated by a long escaped string value
            """{"q":{"type":"noul","instructions":"$longEscapedValue"},"q":{"type":"noul","instructions":"b"}}""",
            // Top-level duplicate keys via JSON unicode escape
            "{\"q\":{\"type\":\"noul\",\"instructions\":\"a\"},\"\\u0071\":{\"type\":\"noul\",\"instructions\":\"b\"}}",
            // Top-level duplicate escaped quote key vs unicode escape
            "{\"a\\\"b\":{\"type\":\"noul\",\"instructions\":\"a\"},\"a\\u0022b\":{\"type\":\"noul\",\"instructions\":\"b\"}}",
            // Nested duplicate key inside a question object
            """{"q":{"type":"noul","instructions":"a","instructions":"b"}}""",
            // Nested duplicate key inside choice criteria (including trailing escaped backslash)
            """{"q":{"type":"choice","instructions":"pick","criteria":{"k\\":"one","k\\":"two"}}}""",
            // Duplicate key inside an object nested in a score criteria array
            """{"q":{"type":"score","instructions":"rate","criteria":[{"value":1,"label":"low","label":"dup"}]}}""",
        )
        for (json in duplicates) {
            assertEquals(DType.UNKNOWN, aiDecideType(json).thisArg, "expected UNKNOWN for duplicate keys")
            val shape = SqlFragment("SELECT ai_decide('body', '$json') AS d", "spice").outputShape()
            assertEquals("UNKNOWN", shape.columns.single().type, "expected UNKNOWN output shape for duplicate keys")
        }

        // Distinct objects in a score criteria array may reuse the same keys without triggering duplicate detection.
        val scoreArrayJson =
            """{"q":{"type":"score","instructions":"rate","criteria":[{"value":1,"label":"low"},{"value":2,"label":"high"}]}}"""
        val scoreType = aiDecideType(scoreArrayJson)
        assertEquals(DType.STRUCT, scoreType.thisArg)
        assertEquals(listOf("q"), scoreType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name })

        // Structural tokens and fake duplicate keys inside escaped string values must not corrupt key tracking.
        val structuralStringsJson =
            """{"q1":{"type":"choice","instructions":"{\"q1\":1,\"q1\":2} \\\" } ] , : \\\\","criteria":{"a\\":"{\"a\\\\\":1}","b\"":"ok"}},"q2":{"type":"noul","instructions":"ok"}}"""
        val structuralType = aiDecideType(structuralStringsJson)
        assertEquals(DType.STRUCT, structuralType.thisArg)
        assertEquals(listOf("q1", "q2"), structuralType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name })

        // Distinct keys differing only by escaped backslash vs escaped quote are both retained.
        val distinctEscapedKeysJson =
            """{"a\\":{"type":"noul","instructions":"one"},"a\"":{"type":"noul","instructions":"two"}}"""
        val distinctEscapedType = aiDecideType(distinctEscapedKeysJson)
        assertEquals(DType.STRUCT, distinctEscapedType.thisArg)
        assertEquals(
            listOf("a\"", "a\\"),
            distinctEscapedType.expressionsArg.map { ((it as ColumnDef).thisArg as Identifier).name },
        )
    }
}
