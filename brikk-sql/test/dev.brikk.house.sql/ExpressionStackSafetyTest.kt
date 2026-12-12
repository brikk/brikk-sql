package dev.brikk.house.sql

import dev.brikk.house.sql.ast.Add
import dev.brikk.house.sql.ast.Args
import dev.brikk.house.sql.ast.ClickhouseCredential
import dev.brikk.house.sql.ast.Expression
import dev.brikk.house.sql.ast.Identifier
import dev.brikk.house.sql.ast.Literal
import dev.brikk.house.sql.ast.Paren
import dev.brikk.house.sql.ast.Select
import dev.brikk.house.sql.ast.Table
import dev.brikk.house.sql.ast.args
import dev.brikk.house.sql.dialects.sql
import dev.brikk.house.sql.parser.parseOne
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Regression tests for RN-26 stack safety in [Expression] depth, equality, hashing, and debug formatting. */
class ExpressionStackSafetyTest {

    private class CustomRawExpr(initArgs: Args = emptyMap()) : Expression(initArgs) {
        override val hashRawArgs: Boolean get() = true
    }

    private class DistinctSubclassA(initArgs: Args = emptyMap()) : Expression(initArgs)

    private class DistinctSubclassB(initArgs: Args = emptyMap()) : Expression(initArgs)

    private class CustomToStringExpr(initArgs: Args = emptyMap()) : Expression(initArgs) {
        override fun toString(): String = "CustomToStringExpr[custom]"
    }

    private fun wrapInParens(depth: Int, leaf: Expression): Expression {
        var current = leaf
        repeat(depth) { current = Paren(args("this" to current)) }
        return current
    }

    private fun referenceHash(expr: Expression): Int {
        fun hashValue(v: Any?): Int = when (v) {
            null -> 0
            is Expression -> referenceHash(v)
            is List<*> -> v.fold(1) { acc, elem -> 31 * acc + hashValue(elem) }
            else -> v.hashCode()
        }
        val mapHash = expr.canonicalArgs().entries.sumOf { (k, v) -> k.hashCode() xor hashValue(v) }
        return expr.key.hashCode() * 31 + mapHash
    }

    private fun referenceDebugString(node: Any?): String = buildString {
        fun appendNode(value: Any?) {
            if (value is ClickhouseCredential) {
                append("ClickhouseCredential([REDACTED])")
                return
            }
            when (value) {
                is Expression -> {
                    append(value::class.simpleName).append('(')
                    var first = true
                    for ((k, v) in value.args) {
                        if (v == null || (v is List<*> && v.isEmpty())) continue
                        if (!first) append(", ")
                        first = false
                        append(k).append('=')
                        appendNode(v)
                    }
                    append(')')
                }
                is List<*> -> {
                    append('[')
                    for ((i, v) in value.withIndex()) {
                        if (i > 0) append(", ")
                        appendNode(v)
                    }
                    append(']')
                }
                else -> append(value)
            }
        }
        appendNode(node)
    }

    @Test
    fun parsedTwentyThousandTermAdditionIsStackSafe() {
        val terms = 20_000
        val query = "SELECT " + List(terms) { "1" }.joinToString(" + ")
        val parsed = parseOne(query)

        var leaf: Expression = parsed.expressionsArg.single() as Expression
        while (leaf is Add) leaf = leaf.left
        assertEquals(terms, leaf.depth)

        val copy = parsed.copy()
        assertEquals(parsed, copy)
        assertEquals(parsed.hashCode(), copy.hashCode())

        var copyLeaf: Expression = copy.expressionsArg.single() as Expression
        while (copyLeaf is Add) copyLeaf = copyLeaf.left
        copyLeaf.set("this", "2")
        assertNotEquals(parsed, copy)

        val expectedDebug = buildString {
            append("Select(expressions=[")
            repeat(terms - 1) { append("Add(this=") }
            append("Literal(this=1, is_string=false)")
            repeat(terms - 1) { append(", expression=Literal(this=1, is_string=false))") }
            append("])")
        }
        assertEquals(expectedDebug, parsed.toString())
        assertEquals(query, parsed.sql())
    }

    @Test
    fun hashEqualsAndDebugMatchCanonicalReference() {
        val richLeaf = Select(
            args(
                "expressions" to listOf(
                    null,
                    false,
                    "MixedCase",
                    5,
                    listOf("KeepCase", null, false, 7, emptyList<Any?>()),
                    Table(args("this" to Identifier(args("this" to "T", "quoted" to false)), "db" to "Sales")),
                    Literal.number("42"),
                    ClickhouseCredential(args("this" to Literal.string("threshold-secret"))),
                ),
                "from_" to null,
                "distinct" to false,
                "empty_list" to emptyList<Any?>(),
                "count" to 9,
                "label" to "Alpha",
            )
        )
        val equivalentLeaf = Select(
            args(
                "label" to "alpha",
                "count" to 9L,
                "expressions" to listOf(
                    false,
                    null,
                    "mixedcase",
                    5L,
                    listOf("KeepCase", null, false, 7L, emptyList<Any?>()),
                    Table(args("db" to "sales", "this" to Identifier(args("this" to "T")))),
                    Literal(args("this" to "42", "is_string" to false, "extra_empty" to "", "extra_zero" to 0, "extra_zero_d" to 0.0)),
                    ClickhouseCredential(args("this" to Literal.string("threshold-secret"))),
                ),
            )
        )
        val nestedCaseMismatchLeaf = Select(
            args(
                "label" to "alpha",
                "count" to 9L,
                "expressions" to listOf(
                    false,
                    null,
                    "mixedcase",
                    5L,
                    // Nested lists use canonicalNumber (case-sensitive), not canonicalValue.
                    listOf("keepcase", null, false, 7L, emptyList<Any?>()),
                    Table(args("db" to "sales", "this" to Identifier(args("this" to "T")))),
                    Literal.number("42"),
                    ClickhouseCredential(args("this" to Literal.string("threshold-secret"))),
                ),
            )
        )

        for (depth in listOf(0, 1, 63, 64, 65, 130)) {
            val tree = wrapInParens(depth, richLeaf.copy())
            val equivalent = wrapInParens(depth, equivalentLeaf.copy())
            val mismatch = wrapInParens(depth, nestedCaseMismatchLeaf.copy())

            assertEquals(referenceHash(tree), tree.hashCode(), "hash mismatch at depth $depth")
            assertEquals(tree.key.hashCode() * 31 + tree.canonicalArgs().hashCode(), tree.hashCode(), "canonicalArgs hash mismatch at depth $depth")
            assertEquals(tree, equivalent, "canonical equality failed at depth $depth")
            assertEquals(tree.hashCode(), equivalent.hashCode(), "canonical hash failed at depth $depth")
            assertNotEquals(tree, mismatch, "nested list case difference must not compare equal at depth $depth")
            assertEquals(referenceDebugString(tree), tree.toString(), "debug formatting mismatch at depth $depth")
            assertFalse("threshold-secret" in tree.toString(), "credential leaked at depth $depth")
        }
    }

    @Test
    fun deepCredentialRedactionAndSubclassSemanticsArePreserved() {
        val secret = "deep-secret-token"
        val cred = ClickhouseCredential(args("this" to Literal.string(secret)))
        assertEquals("ClickhouseCredential([REDACTED])", cred.toString())

        val deepDirect = wrapInParens(5_000, ClickhouseCredential(args("this" to Literal.string(secret))))
        val deepDirectDebug = deepDirect.toString()
        assertFalse(secret in deepDirectDebug)
        assertTrue("ClickhouseCredential([REDACTED])" in deepDirectDebug)

        val deepInList = wrapInParens(200, Select(args("expressions" to listOf(ClickhouseCredential(args("this" to Literal.string(secret)))))))
        val deepInListDebug = deepInList.toString()
        assertFalse(secret in deepInListDebug)
        assertTrue("ClickhouseCredential([REDACTED])" in deepInListDebug)

        // Direct virtual toString override on custom subclasses still dispatches.
        assertEquals("CustomToStringExpr[custom]", CustomToStringExpr(args("this" to Literal.string("x"))).toString())

        // Subclass hashRawArgs and runtime class distinction are preserved in deep trees.
        val rawUpper = wrapInParens(100, CustomRawExpr(args("this" to "AbC", "zero" to 0, "empty" to "", "flag" to false)))
        val rawUpperTrimmed = wrapInParens(100, CustomRawExpr(args("this" to "AbC")))
        val rawLower = wrapInParens(100, CustomRawExpr(args("this" to "abc")))
        assertEquals(rawUpper, rawUpperTrimmed)
        assertEquals(rawUpper.hashCode(), rawUpperTrimmed.hashCode())
        assertNotEquals(rawUpper, rawLower)

        val subA = wrapInParens(100, DistinctSubclassA(args("this" to "x")))
        val subB = wrapInParens(100, DistinctSubclassB(args("this" to "x")))
        assertNotEquals(subA, subB)
    }

    @Test
    fun listNormalizationSemanticsArePreserved() {
        // Top-level list on regular nodes maps both null and false to AbsentValue;
        // nested lists and hashRawArgs lists keep null and false distinct.
        val topNull = Select(args("expressions" to listOf<Any?>(null)))
        val topFalse = Select(args("expressions" to listOf<Any?>(false)))
        assertEquals(topNull, topFalse)
        assertEquals(topNull.hashCode(), topFalse.hashCode())
        assertEquals(referenceHash(topNull), topNull.hashCode())

        val nestedNull = Select(args("expressions" to listOf(listOf<Any?>(null))))
        val nestedFalse = Select(args("expressions" to listOf(listOf<Any?>(false))))
        assertNotEquals(nestedNull, nestedFalse)
        assertEquals(referenceHash(nestedNull), nestedNull.hashCode())
        assertEquals(referenceHash(nestedFalse), nestedFalse.hashCode())

        val rawNull = CustomRawExpr(args("expressions" to listOf<Any?>(null)))
        val rawFalse = CustomRawExpr(args("expressions" to listOf<Any?>(false)))
        assertNotEquals(rawNull, rawFalse)
        assertEquals(referenceHash(rawNull), rawNull.hashCode())
        assertEquals(referenceHash(rawFalse), rawFalse.hashCode())
    }
}
