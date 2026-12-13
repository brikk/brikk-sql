package dev.brikk.house.sql

import dev.brikk.house.sql.ast.Alias
import dev.brikk.house.sql.ast.CTE
import dev.brikk.house.sql.ast.Column
import dev.brikk.house.sql.ast.Expression
import dev.brikk.house.sql.ast.Group
import dev.brikk.house.sql.ast.Identifier
import dev.brikk.house.sql.ast.Order
import dev.brikk.house.sql.ast.Ordered
import dev.brikk.house.sql.ast.Select
import dev.brikk.house.sql.ast.Star
import dev.brikk.house.sql.ast.With
import dev.brikk.house.sql.ast.args
import dev.brikk.house.sql.ast.desugarPipes
import dev.brikk.house.sql.dialects.Dialects
import dev.brikk.house.sql.dialects.sql
import dev.brikk.house.sql.generator.UnsupportedError
import dev.brikk.house.sql.parser.parseOne
import dev.brikk.house.sql.scope.CatalogKnowledge
import dev.brikk.house.sql.scope.ColumnFact
import dev.brikk.house.sql.scope.RelationFact
import dev.brikk.house.sql.scope.RelationFacts
import dev.brikk.house.sql.scope.RelationScope
import dev.brikk.house.sql.scope.ScopeProblem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PipeDesugarRegressionTest {

    private val facts = RelationFacts(
        tables = mapOf(
            "t" to RelationFact(listOf(ColumnFact("a"), ColumnFact("secret"))),
            "u" to RelationFact(listOf(ColumnFact("a"), ColumnFact("k"), ColumnFact("v"), ColumnFact("m"))),
        ),
        catalog = CatalogKnowledge.CLOSED,
    )

    /** Verifies every node in [root] appears once in the tree and points back to its exact parent. */
    private fun assertValidAstTree(root: Expression, context: String = "") {
        assertNull(root.parent, "root must have null parent ($context)")
        val seen = mutableListOf<Expression>()
        fun visit(node: Expression) {
            assertFalse(
                seen.any { it === node },
                "AST node ${node::class.simpleName}(${node.sql()}) is aliased at multiple positions ($context)",
            )
            seen.add(node)
            for (child in node.iterExpressions()) {
                assertSame(
                    node,
                    child.parent,
                    "child ${child::class.simpleName}(${child.sql()}) parent mismatch ($context)",
                )
                visit(child)
            }
        }
        visit(root)
    }

    // ------------------------------------------------------------- RN-07.1: AST tree integrity

    @Test
    fun aggregateGroupByDoesNotAliasNodesBetweenSelectAndGroup() {
        val sql = "FROM t |> AGGREGATE COUNT(*) AS c GROUP BY a"
        val desugared = desugarPipes(parseOne(sql))

        assertValidAstTree(desugared, sql)
        assertEquals(
            "WITH __tmp1 AS (SELECT a, COUNT(*) AS c FROM t GROUP BY a) SELECT * FROM __tmp1",
            desugared.sql(),
        )

        val cte = assertIs<CTE>(assertIs<With>(desugared.args["with_"]).expressionsArg.single())
        val inner = assertIs<Select>(cte.thisArg)
        val group = assertIs<Group>(inner.args["group"])
        val selectCol = assertIs<Column>(inner.expressionsArg[0])
        val groupCol = assertIs<Column>(group.expressionsArg[0])
        assertNotSame(selectCol, groupCol)
        assertSame(inner, selectCol.parent)
        assertSame(group, groupCol.parent)

        // Mutating the GROUP BY expression must not affect SELECT's projection.
        groupCol.replace(Column(args("this" to Identifier(args("this" to "other", "quoted" to false)))))
        assertEquals("a", (inner.expressionsArg[0] as Expression).sql())
        assertEquals("other", (group.expressionsArg[0] as Expression).sql())
    }

    @Test
    fun aggregateGroupByOrderedAliasedDoesNotAliasIdentifierAcrossSelectGroupAndOrder() {
        val sql = "FROM t |> AGGREGATE COUNT(*) AS c GROUP BY a + 1 AS k DESC"
        val desugared = desugarPipes(parseOne(sql))

        assertValidAstTree(desugared, sql)
        assertEquals(
            "WITH __tmp1 AS (SELECT a + 1 AS k, COUNT(*) AS c FROM t GROUP BY k ORDER BY k DESC) SELECT * FROM __tmp1",
            desugared.sql(),
        )

        val cte = assertIs<CTE>(assertIs<With>(desugared.args["with_"]).expressionsArg.single())
        val inner = assertIs<Select>(cte.thisArg)
        val alias = assertIs<Alias>(inner.expressionsArg[0])
        val aliasId = assertIs<Identifier>(alias.args["alias"])
        val group = assertIs<Group>(inner.args["group"])
        val groupId = assertIs<Identifier>(group.expressionsArg[0])
        val order = assertIs<Order>(inner.args["order"])
        val ordered = assertIs<Ordered>(order.expressionsArg[0])
        val orderId = assertIs<Identifier>(ordered.thisArg)

        assertNotSame(aliasId, groupId)
        assertNotSame(aliasId, orderId)
        assertNotSame(groupId, orderId)
        assertSame(alias, aliasId.parent)
        assertSame(group, groupId.parent)
        assertSame(ordered, orderId.parent)
    }

    @Test
    fun aggregateOrderedUnaliasedGroupAndMetricKeepDistinctNodes() {
        for (sql in listOf(
            "FROM t |> AGGREGATE COUNT(*) AS c GROUP BY a DESC",
            "FROM t |> AGGREGATE COUNT(*) AS c DESC",
            "FROM t |> AGGREGATE COUNT(*) DESC",
            "FROM t |> AS s |> SELECT s.a",
        )) {
            val desugared = desugarPipes(parseOne(sql))
            assertValidAstTree(desugared, sql)
        }
    }

    // ------------------------------------------------------------- RN-07.2: Correlated subquery boundary

    @Test
    fun correlatedSubqueryInWhereCannotLeakOldNamespaceOrUnprojectedColumns() {
        // Qualified reference to old table namespace must be refused across SELECT projection boundary.
        for (sql in listOf(
            "SELECT a FROM t |> WHERE EXISTS (SELECT 1 FROM u WHERE u.k = t.secret)",
            "SELECT a FROM t |> WHERE a IN (SELECT k FROM u WHERE u.m = t.secret)",
        )) {
            assertFailsWith<UnsupportedError>(sql) { desugarPipes(parseOne(sql)) }
            assertEquals(
                listOf(ScopeProblem.UNKNOWN_QUALIFIER),
                RelationScope.analyze(sql, "duckdb", facts).diagnostics.map { it.problem },
                sql,
            )
        }

        // Unqualified unprojected column inside correlated EXISTS must hit CTE boundary, not t.secret.
        val unqualified = "SELECT a FROM t |> WHERE EXISTS (SELECT 1 FROM u WHERE u.k = secret)"
        assertEquals(
            "WITH __tmp1 AS (SELECT a FROM t) SELECT * FROM __tmp1 WHERE EXISTS(SELECT 1 FROM u WHERE u.k = secret)",
            desugarPipes(parseOne(unqualified)).sql(),
        )
        assertEquals(
            listOf(ScopeProblem.MISSING_COLUMN),
            RelationScope.analyze(unqualified, "duckdb", facts).diagnostics.map { it.problem },
        )

        // Projected column inside correlated EXISTS stays valid across the boundary.
        val projected = "SELECT a FROM t |> WHERE EXISTS (SELECT 1 FROM u WHERE u.k = a)"
        assertEquals(
            "WITH __tmp1 AS (SELECT a FROM t) SELECT * FROM __tmp1 WHERE EXISTS(SELECT 1 FROM u WHERE u.k = a)",
            desugarPipes(parseOne(projected)).sql(),
        )
        assertEquals(emptyList(), RelationScope.analyze(projected, "duckdb", facts).diagnostics)
    }

    @Test
    fun correlatedSubqueryInOrderByCannotLeakOldNamespaceOrUnprojectedColumns() {
        val qualified = "SELECT a FROM t |> ORDER BY (SELECT v FROM u WHERE u.k = t.secret LIMIT 1)"
        assertFailsWith<UnsupportedError>(qualified) { desugarPipes(parseOne(qualified)) }
        assertEquals(
            listOf(ScopeProblem.UNKNOWN_QUALIFIER),
            RelationScope.analyze(qualified, "duckdb", facts).diagnostics.map { it.problem },
        )

        val unqualified = "SELECT a FROM t |> ORDER BY (SELECT v FROM u WHERE u.k = secret LIMIT 1)"
        assertEquals(
            "WITH __tmp1 AS (SELECT a FROM t) SELECT * FROM __tmp1 ORDER BY (SELECT v FROM u WHERE u.k = secret LIMIT 1)",
            desugarPipes(parseOne(unqualified)).sql(),
        )
        assertEquals(
            listOf(ScopeProblem.MISSING_COLUMN),
            RelationScope.analyze(unqualified, "duckdb", facts).diagnostics.map { it.problem },
        )

        val projected = "SELECT a FROM t |> ORDER BY (SELECT v FROM u WHERE u.k = a LIMIT 1)"
        assertEquals(
            "WITH __tmp1 AS (SELECT a FROM t) SELECT * FROM __tmp1 ORDER BY (SELECT v FROM u WHERE u.k = a LIMIT 1)",
            desugarPipes(parseOne(projected)).sql(),
        )
        assertEquals(emptyList(), RelationScope.analyze(projected, "duckdb", facts).diagnostics)
    }

    @Test
    fun directProjectionOptimizationPreservedWhenNoSubqueryOrWhenWholeRowStar() {
        assertEquals(
            "SELECT * FROM t WHERE EXISTS(SELECT 1 FROM u WHERE u.k = t.secret)",
            desugarPipes(parseOne("FROM t |> WHERE EXISTS (SELECT 1 FROM u WHERE u.k = t.secret)")).sql(),
        )
        assertEquals(
            "SELECT a FROM t WHERE a > 1",
            desugarPipes(parseOne("SELECT a FROM t |> WHERE a > 1")).sql(),
        )
    }

    // ------------------------------------------------------------- RN-07.3: PipeSet identifier quoting

    @Test
    fun pipeSetPreservesQuotedIdentifiersAndKeywords() {
        val quoted = desugarPipes(parseOne("""FROM t |> SET "CaseCol" = 1, "select" = 2"""))
        assertValidAstTree(quoted, "quoted PipeSet")
        assertEquals(
            """WITH __tmp1 AS (SELECT * FROM t) SELECT * REPLACE (1 AS "CaseCol", 2 AS "select") FROM __tmp1""",
            quoted.sql(),
        )
        val star = assertIs<Star>(assertIs<Select>(quoted).expressionsArg.single())
        val aliases = (star.args["replace"] as List<*>).map { assertIs<Alias>(it) }
        assertTrue((aliases[0].args["alias"] as Identifier).quoted)
        assertTrue((aliases[1].args["alias"] as Identifier).quoted)

        val bigquery = desugarPipes(parseOne("FROM t |> SET `CaseCol` = 1, `select` = 2", "bigquery"), Dialects.BIGQUERY)
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t) SELECT * REPLACE (1 AS `CaseCol`, 2 AS `select`) FROM __tmp1",
            bigquery.sql("bigquery"),
        )

        val unquoted = desugarPipes(parseOne("FROM t |> SET a = 1"))
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t) SELECT * REPLACE (1 AS a) FROM __tmp1",
            unquoted.sql(),
        )
        val unquotedStar = assertIs<Star>(assertIs<Select>(unquoted).expressionsArg.single())
        val unquotedAlias = assertIs<Alias>((unquotedStar.args["replace"] as List<*>).single())
        assertFalse((unquotedAlias.args["alias"] as Identifier).quoted)
    }

    // ------------------------------------------------------------- RN-07.4: PipeJoin after ORDER BY

    @Test
    fun pipeJoinAfterOrderByMaterializesInputOrdering() {
        val joined = desugarPipes(parseOne("FROM t |> ORDER BY a |> JOIN u ON t.a = u.a"))
        assertValidAstTree(joined, "ORDER BY |> JOIN")
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t ORDER BY a) SELECT * FROM __tmp1 AS t JOIN u ON t.a = u.a",
            joined.sql(),
        )
        assertNull(assertIs<Select>(joined).args["order"])
        // Unqualified `a` in ORDER BY stays inside __tmp1 and does not collide with u.a.
        assertEquals(
            emptyList(),
            RelationScope.analyze("FROM t |> ORDER BY a |> JOIN u ON t.a = u.a", "duckdb", facts).diagnostics,
        )

        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t AS e ORDER BY e.a) SELECT * FROM __tmp1 AS e JOIN u AS r ON e.a = r.a",
            desugarPipes(parseOne("FROM t e |> ORDER BY e.a |> JOIN u r ON e.a = r.a")).sql(),
        )

        val withLimit = desugarPipes(parseOne("FROM t |> ORDER BY a |> JOIN u USING (a) |> LIMIT 1"))
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t ORDER BY a) SELECT * FROM __tmp1 AS t JOIN u USING (a) LIMIT 1",
            withLimit.sql(),
        )
        assertNull(assertIs<Select>(withLimit).args["order"])

        // Without prior ORDER BY, JOIN still merges directly.
        assertEquals(
            "SELECT * FROM t JOIN u ON t.a = u.a",
            desugarPipes(parseOne("FROM t |> JOIN u ON t.a = u.a")).sql(),
        )
    }

    @Test
    fun pipePivotAfterOrderByMaterializesInputOrdering() {
        val pivoted = desugarPipes(
            parseOne("FROM t |> ORDER BY k |> PIVOT (SUM(v) FOR k IN ('x', 'y'))"),
        )
        assertValidAstTree(pivoted, "ORDER BY |> PIVOT")
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t ORDER BY k), " +
                "__tmp2 AS (SELECT * FROM __tmp1 AS t PIVOT(SUM(v) FOR k IN ('x', 'y'))) " +
                "SELECT * FROM __tmp2",
            pivoted.sql(),
        )
        val ctes = assertIs<With>(pivoted.args["with_"]).expressionsArg.map { assertIs<CTE>(it) }
        assertEquals(2, ctes.size)
        assertNotNull(assertIs<Select>(ctes[0].thisArg).args["order"])
        assertNull(assertIs<Select>(ctes[1].thisArg).args["order"])
        assertNull(assertIs<Select>(pivoted).args["order"])
        // Ordering by column `k` consumed by PIVOT stays inside __tmp1 and remains valid.
        assertEquals(
            emptyList(),
            RelationScope.analyze(
                "FROM u |> ORDER BY k |> PIVOT (SUM(v) FOR k IN ('x', 'y'))",
                "duckdb",
                facts,
            ).diagnostics,
        )

        // Without prior ORDER BY, PIVOT still attaches directly to the input.
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t PIVOT(SUM(v) FOR k IN ('x', 'y'))) SELECT * FROM __tmp1",
            desugarPipes(parseOne("FROM t |> PIVOT (SUM(v) FOR k IN ('x', 'y'))")).sql(),
        )
    }

    @Test
    fun pipeUnpivotAfterOrderByMaterializesInputOrdering() {
        val unpivoted = desugarPipes(
            parseOne("FROM t |> ORDER BY a |> UNPIVOT (v FOR k IN (a, secret))"),
        )
        assertValidAstTree(unpivoted, "ORDER BY |> UNPIVOT")
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t ORDER BY a), " +
                "__tmp2 AS (SELECT * FROM __tmp1 AS t UNPIVOT(v FOR k IN (a, secret))) " +
                "SELECT * FROM __tmp2",
            unpivoted.sql(),
        )
        val ctes = assertIs<With>(unpivoted.args["with_"]).expressionsArg.map { assertIs<CTE>(it) }
        assertEquals(2, ctes.size)
        assertNotNull(assertIs<Select>(ctes[0].thisArg).args["order"])
        assertNull(assertIs<Select>(ctes[1].thisArg).args["order"])
        assertNull(assertIs<Select>(unpivoted).args["order"])
        // Ordering by column `a` consumed by UNPIVOT stays inside __tmp1 and remains valid.
        assertEquals(
            emptyList(),
            RelationScope.analyze(
                "FROM t |> ORDER BY a |> UNPIVOT (v FOR k IN (a, secret))",
                "duckdb",
                facts,
            ).diagnostics,
        )

        // Without prior ORDER BY, UNPIVOT still attaches directly to the input.
        assertEquals(
            "WITH __tmp1 AS (SELECT * FROM t UNPIVOT(v FOR k IN (a, secret))) SELECT * FROM __tmp1",
            desugarPipes(parseOne("FROM t |> UNPIVOT (v FOR k IN (a, secret))")).sql(),
        )
    }
}
