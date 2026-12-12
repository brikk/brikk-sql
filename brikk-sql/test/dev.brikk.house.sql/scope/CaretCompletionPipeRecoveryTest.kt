package dev.brikk.house.sql.scope

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class CaretCompletionPipeRecoveryTest {

    private val facts = RelationFacts(
        slots = mapOf(
            "events" to RelationFact(
                listOf(
                    ColumnFact("id", displayType = "kotlin.Long", nullability = Nullability.NON_NULL),
                    ColumnFact("eventKind", displayType = "kotlin.String", nullability = Nullability.NULLABLE),
                )
            )
        ),
    )

    private fun complete(sqlWithCaret: String, dialect: String = "duckdb"): ScopeCompletion {
        val caret = sqlWithCaret.indexOf("<caret>")
        require(caret >= 0) { "Missing <caret> marker in test SQL" }
        return RelationScope.complete(sqlWithCaret.replace("<caret>", ""), dialect, facts, caret)
    }

    @Test
    fun renameRecoveryWithTrailingPipeStagesDoesNotOverflowOriginalMarkedText() {
        val withPrefix = complete("FROM events() |> RENAME i<caret> |> SELECT x")
        assertEquals(PositionKind.COLUMN, withPrefix.position)
        assertEquals("i", withPrefix.prefix)
        assertEquals(listOf("id", "eventKind"), withPrefix.items.map { it.name })

        val emptyPrefix = complete("FROM events() |> RENAME <caret> |> EXTEND id + 1 AS y |> SELECT y")
        assertEquals(PositionKind.COLUMN, emptyPrefix.position)
        assertEquals("", emptyPrefix.prefix)
        assertEquals(listOf("id", "eventKind"), emptyPrefix.items.map { it.name })
    }

    @Test
    fun renameRecoveryInsideNonZeroScriptRegionMapsOffsetsAccurately() {
        val template = "SELECT 1;\nFROM events() |> RENAME i<caret> |> SELECT id"
        val caret = template.indexOf("<caret>")
        val script = template.replace("<caret>", "")
        val range = script.indexOf("FROM")..script.lastIndex

        val completion = RelationScope.complete(script, "duckdb", facts, caret, range)
        assertEquals(PositionKind.COLUMN, completion.position)
        assertEquals("i", completion.prefix)
        assertEquals(caret - 1, completion.start)
        assertEquals(caret, completion.end)
        assertEquals(listOf("id", "eventKind"), completion.items.map { it.name })
    }

    @Test
    fun shorteningBlankRecoveryPreservesSubsequentPipeStageKeywordsAndDeclarations() {
        val extendTemplate =
            "SELECT <caret> + very_long_broken_expression_here + FROM (FROM events() |> EXTEND id + 1 AS next) AS d"
        val extendText = extendTemplate.replace("<caret>", "")
        val extendCompletion = complete(extendTemplate)

        assertEquals(PositionKind.COLUMN, extendCompletion.position)
        val nextItem = extendCompletion.items.single { it.name == "next" }
        assertEquals("EXTEND", nextItem.column?.computedBy)
        assertEquals("computed column (EXTEND)", nextItem.detail)
        val nextDecl = assertNotNull(nextItem.column?.declaration)
        assertEquals("next", extendText.substring(nextDecl.start, nextDecl.end))

        val aggTemplate =
            "SELECT <caret> + very_long_broken_expression_here + FROM (FROM events() |> AGGREGATE count(*) AS total GROUP BY id) AS d"
        val aggCompletion = complete(aggTemplate)

        assertEquals(PositionKind.COLUMN, aggCompletion.position)
        val totalItem = aggCompletion.items.single { it.name == "total" }
        assertEquals("AGGREGATE", totalItem.column?.computedBy)
        assertEquals("computed column (AGGREGATE)", totalItem.detail)
    }
}
