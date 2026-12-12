package dev.brikk.house.sql

import dev.brikk.house.sql.ast.ColumnDef
import dev.brikk.house.sql.ast.DType
import dev.brikk.house.sql.ast.DataType
import dev.brikk.house.sql.ast.Identifier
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

/** Regressions for Arrow type field scanning in [DatafusionTypes] (RN-06). */
class DatafusionTypesTest {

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
}
