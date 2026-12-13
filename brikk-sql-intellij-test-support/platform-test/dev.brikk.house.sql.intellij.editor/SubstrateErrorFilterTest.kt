package dev.brikk.house.sql.intellij.editor

import com.intellij.codeInsight.highlighting.HighlightErrorFilter
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderEx
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.sql.psi.SqlCompositeElementTypes
import dev.brikk.house.sql.intellij.fixture.CHouseFixtureDialect
import dev.brikk.house.sql.intellij.fixture.CHouseFixtureTestCase
import dev.brikk.house.sql.intellij.parser.CHouseFamilyParser
import dev.brikk.house.sql.intellij.parser.CHouseFamilyParserDefinition
import dev.brikk.house.sql.intellij.parser.consumeLenient
import dev.brikk.house.sql.intellij.parser.wordAt
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** A lenient fallback that records where the grammar gave up, as a plugin's statement rules may. */
class ErrorRecordingParser : CHouseFamilyParser() {
    override fun parseStatement(builder: PsiBuilder, level: Int): Boolean {
        if (builder.wordAt(0) != "SHOW") return super.parseStatement(builder, level)
        val statement = builder.mark()
        builder.advanceLexer()
        builder.error("not in the grammar")
        builder.consumeLenient()
        statement.done(SqlCompositeElementTypes.SQL_STATEMENT)
        return true
    }
}

class ErrorRecordingDefinition : CHouseFamilyParserDefinition(CHouseFixtureDialect) {
    override fun createParser(project: Project?): PsiParser = ErrorRecordingParser()
}

class LenientErrorFilter : SubstrateErrorFilter(CHouseFixtureDialect, SubstrateErrors.LENIENT_ONLY)
class AllErrorFilter : SubstrateErrorFilter(CHouseFixtureDialect)
class CoreJudgedErrorFilter : SubstrateErrorFilter(CHouseFixtureDialect, SubstrateErrors.LENIENT_ONLY, "clickhouse")

/** On a stock substrate the grammar's errors are the dialect's, so only lenient fallbacks hide theirs. */
class SubstrateErrorFilterTest : CHouseFixtureTestCase() {
    override fun parserDefinition(): ParserDefinition = ErrorRecordingDefinition()

    /** The error inside the lenient SHOW and the grammar's own errors in the SELECT. */
    private fun errors(show: String = "SHOW x y"): Pair<PsiErrorElement, List<PsiErrorElement>> {
        configureCHouse("$show;\nSELECT 1 FROM;")
        val (lenient, grammar) = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java)
            .partition { it.textOffset < myFixture.editor.document.text.indexOf(';') }
        assertNotEmpty(grammar)
        return lenient.single() to grammar
    }

    fun testLenientOnlyHidesErrorsInLenientFallbacks() {
        val (lenient, grammar) = errors()
        val filter = LenientErrorFilter()
        assertFalse(filter.shouldHighlightErrorElement(lenient))
        assertTrue(grammar.all(filter::shouldHighlightErrorElement))
        HighlightErrorFilter.EP_NAME.getPoint(project).registerExtension(filter, testRootDisposable)
        val highlighted = myFixture.doHighlighting(HighlightSeverity.ERROR).map { it.startOffset }
        assertNotEmpty(highlighted)
        assertTrue(highlighted.none { it < myFixture.editor.document.text.indexOf(';') })
    }

    fun testALenientStatementWithUserParametersIsStillLenient() {
        for (show in listOf("SHOW x \${p} y", "SHOW x :p y", "SHOW x ? y")) {
            val (lenient, grammar) = errors(show)
            val filter = LenientErrorFilter()
            assertFalse(show, filter.shouldHighlightErrorElement(lenient))
            assertTrue(show, grammar.all(filter::shouldHighlightErrorElement))
        }
    }

    fun testGivenACoreDialectAGrammarErrorInAStatementCoreParsesIsHiddenAndARealOneStays() {
        // A table function as a join operand, and a query argument the platform parses lazily.
        for (accepted in listOf("SELECT * FROM db1.one_column a CROSS JOIN numbers(3) AS t", "SELECT * FROM view(SELECT 1)")) {
            configureCHouse("$accepted;\nSELECT 1 FROM;")
            val (hidden, kept) = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java)
                .partition { it.textOffset < myFixture.editor.document.text.indexOf(';') }
            assertTrue(accepted, hidden.isNotEmpty())
            assertNotEmpty(kept)
            val filter = CoreJudgedErrorFilter()
            assertTrue(accepted, hidden.none(filter::shouldHighlightErrorElement))
            assertTrue(accepted, kept.all(filter::shouldHighlightErrorElement))
            // Without a core dialect the grammar's error stays.
            assertTrue(accepted, hidden.all(LenientErrorFilter()::shouldHighlightErrorElement))
        }
    }

    fun testAllHidesEveryError() {
        val (lenient, grammar) = errors()
        val filter = AllErrorFilter()
        assertTrue((grammar + lenient).none(filter::shouldHighlightErrorElement))
    }

    fun testCanceledProgressPropagatesAndDoesNotCacheFalse() {
        configureCHouse("SELECT * FROM view(SELECT 1)")
        val error = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java).first()
        val filter = CoreJudgedErrorFilter()
        val indicator = EmptyProgressIndicator().apply { cancel() }
        var canceled = false
        try {
            ProgressManager.getInstance().executeProcessUnderProgress({
                filter.shouldHighlightErrorElement(error)
            }, indicator)
        } catch (_: ProcessCanceledException) {
            canceled = true
        }
        assertTrue("ProcessCanceledException must propagate out of coreParses", canceled)
        assertFalse("cancellation must not cache false on the statement", filter.shouldHighlightErrorElement(error))
    }

    fun testCancellationAndErrorInsideCoreParsePropagateWithoutPoisoningCache() {
        configureCHouse("SELECT * FROM view(SELECT 1)")
        val error = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiErrorElement::class.java).first()
        val statement = generateSequence(error.parent) { it.parent }.takeWhile { it !is PsiFile }.last()
        var textCalls = 0
        val statementInterfaces = if (statement is UserDataHolderEx) {
            arrayOf(PsiElement::class.java, UserDataHolderEx::class.java)
        } else {
            arrayOf(PsiElement::class.java)
        }
        val proxiedStatement = Proxy.newProxyInstance(PsiElement::class.java.classLoader, statementInterfaces) { proxy, method, args ->
            when (method.name) {
                "getText" -> when (++textCalls) {
                    1 -> throw ProcessCanceledException()
                    2 -> throw AssertionError("boom")
                    else -> statement.text
                }
                "equals" -> args?.firstOrNull() === proxy || statement == args?.firstOrNull()
                else -> try {
                    method.invoke(statement, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        } as PsiElement
        val proxiedError = Proxy.newProxyInstance(PsiErrorElement::class.java.classLoader, arrayOf(PsiErrorElement::class.java)) { proxy, method, args ->
            when (method.name) {
                "getParent" -> proxiedStatement
                "equals" -> args?.firstOrNull() === proxy || error == args?.firstOrNull()
                else -> try {
                    method.invoke(error, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        } as PsiErrorElement
        val filter = CoreJudgedErrorFilter()
        var canceled = false
        try {
            filter.shouldHighlightErrorElement(proxiedError)
        } catch (_: ProcessCanceledException) {
            canceled = true
        }
        assertTrue("ProcessCanceledException thrown during core parse must propagate", canceled)
        var errorPropagated = false
        try {
            filter.shouldHighlightErrorElement(proxiedError)
        } catch (e: AssertionError) {
            errorPropagated = e.message == "boom"
        }
        assertTrue("Error thrown during core parse must propagate", errorPropagated)
        assertFalse("subsequent call parses cleanly without a poisoned cache", filter.shouldHighlightErrorElement(proxiedError))
        assertEquals(3, textCalls)
        assertFalse("successful parse is cached", filter.shouldHighlightErrorElement(proxiedError))
        assertEquals(3, textCalls)
    }
}
