package dev.brikk.house.sql.intellij.dialect

import com.intellij.database.model.ObjectKind
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.sql.dialects.SqlLanguageDialect
import com.intellij.sql.dialects.SqlLanguageDialectEx
import com.intellij.sql.dialects.clickhouse.CHouseDialect
import com.intellij.sql.psi.SqlParameter
import com.intellij.sql.psi.SqlTokens
import dev.brikk.house.sql.intellij.fixture.CHouseFixtureDbms
import dev.brikk.house.sql.intellij.fixture.CHouseFixtureDialect
import dev.brikk.house.sql.intellij.fixture.CHouseFixtureTestCase
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

class CHouseFamilyDialectTest : CHouseFixtureTestCase() {
    private val stock = CHouseDialect.INSTANCE
    private val family = CHouseFixtureDialect

    fun testTheConsumerSuppliesTheDbms() {
        assertSame(CHouseFixtureDbms.DBMS, family.dbms)
        assertEquals("BrikkCHouseFixtureSQL", family.id)
    }

    fun testKeywordsAndBuiltinFunctionsAreTheStockOnes() {
        assertEquals(stock.keywords, family.keywords)
        assertEquals(stock.reservedKeywords, family.reservedKeywords)
        // Plain, parametric and combinator-suffixed functions, and special forms the grammar parses as such.
        val names = listOf("toDateTime", "quantile", "uniqExact", "sumIf", "avgOrNull", "countDistinctIf", "CAST", "EXTRACT", "nonexistentFn")
        assertEquals(names.map(stock.supportedFunctions::contains), names.map(family.supportedFunctions::contains))
        assertTrue(family.supportedFunctions.contains("sumIf"))
        assertEquals(stock.supportedFunctions.get("CAST")?.toString(), family.supportedFunctions.get("CAST")?.toString())
        assertEquals(stock.builtInTypes.keys, family.builtInTypes.keys)
        assertTrue(family.builtInTypes.containsKey("UInt64"))
    }

    fun testOperatorsSystemVariablesAndSeparatorsAreTheStockOnes() {
        val operators = listOf<IElementType>(SqlTokens.SQL_OP_PLUS, SqlTokens.SQL_OP_CONCAT, SqlTokens.SQL_OP_EQ, SqlTokens.SQL_OP_EQEQ,
            SqlTokens.SQL_OP_NULLSAFE_EQ, SqlTokens.SQL_OP_JSON_EXTRACT, SqlTokens.SQL_OP_ASSIGN, SqlTokens.SQL_OP_DIV_INT)
        assertEquals(operators.map(stock::isOperatorSupported), operators.map(family::isOperatorSupported))
        assertEquals("both supported and unsupported operators", 2, operators.map(stock::isOperatorSupported).distinct().size)
        assertEquals(stock.systemVariables, family.systemVariables)
        assertFalse(family.systemVariables.isEmpty())
        assertEquals(stock.statementSeparators.types.toSet(), family.statementSeparators.types.toSet())
    }

    fun testRawDataLeavesAreNeverReparsedAloneAndFormatNamesStayUnresolved() {
        for (text in listOf("{\"id\":1}", "(1, 'a')\n", "x;", " x")) assertFalse(text, family.isValidRawToken(SqlTokens.SQL_RAW_INPUT, text))
        assertTrue(stock.isValidRawToken(SqlTokens.SQL_RAW_INPUT, "{\"id\":1}"))
        assertFalse(family.shallResolve(null, ObjectKind.FORMAT))
        assertTrue(family.supportsJoinUsing())
    }

    /** From 263 the console leaves a parameterized view's `{name:Type}` to the server; earlier IDEs never ask. */
    fun testParameterizedViewParametersAreLeftToTheServerFrom263() {
        // The platform's own call, virtual on the base dialect class; before 263 there is none.
        val platform = runCatching { SqlLanguageDialectEx::class.java.getMethod("isServerResolvedParameter", SqlParameter::class.java) }.getOrNull()
            ?: return
        configureCHouse("CREATE VIEW v AS SELECT * FROM t WHERE id = {id:UInt64}")
        val parameter = requireNotNull(PsiTreeUtil.findChildOfType(myFixture.file, SqlParameter::class.java))
        assertEquals(true, platform.invoke(stock, parameter))
        assertEquals(true, platform.invoke(family, parameter))
    }

    fun testServerResolvedParameterUnwrapsReflectiveFailures() {
        // `{name:Type}` is only parsed as SqlParameter from 262+; `:id` yields a real SqlParameter on 261+ as well.
        configureCHouse("SELECT * FROM t WHERE id = :id")
        val parameter = requireNotNull(PsiTreeUtil.findChildOfType(myFixture.file, SqlParameter::class.java))
        val helper = CHouseFamilyDialect::class.java.getDeclaredMethod("invokeServerResolvedParameter", Method::class.java, SqlParameter::class.java)
            .apply { isAccessible = true }
        val pceMethod = CHouseFamilyDialectTest::class.java.getDeclaredMethod("throwPce", SqlParameter::class.java).apply { isAccessible = true }
        val errorMethod = CHouseFamilyDialectTest::class.java.getDeclaredMethod("throwError", SqlParameter::class.java).apply { isAccessible = true }
        val trueMethod = CHouseFamilyDialectTest::class.java.getDeclaredMethod("returnTrue", SqlParameter::class.java).apply { isAccessible = true }
        assertEquals(true, helper.invoke(family, trueMethod, parameter))
        val pce = try {
            helper.invoke(family, pceMethod, parameter)
            null
        } catch (e: InvocationTargetException) {
            e.targetException
        }
        assertTrue("ProcessCanceledException must unwrap from InvocationTargetException: $pce", pce is ProcessCanceledException)
        val err = try {
            helper.invoke(family, errorMethod, parameter)
            null
        } catch (e: InvocationTargetException) {
            e.targetException
        }
        assertTrue("Error must unwrap from InvocationTargetException: $err", err is AssertionError && err.message == "boom")
        // On 263+, also verify the real reflective call site unwraps PCE directly.
        if (runCatching { CHouseDialect::class.java.getMethod("isServerResolvedParameter", SqlParameter::class.java) }.isSuccess) {
            val throwingParam = Proxy.newProxyInstance(SqlParameter::class.java.classLoader, arrayOf(SqlParameter::class.java)) { _, _, _ ->
                throw ProcessCanceledException()
            } as SqlParameter
            var canceled = false
            try {
                family.isServerResolvedParameter(throwingParam)
            } catch (_: ProcessCanceledException) {
                canceled = true
            }
            assertTrue("ProcessCanceledException must propagate directly from isServerResolvedParameter", canceled)
        }
    }

    /** Fails when an IDE's platform dialect overrides a member this family does not delegate. */
    fun testEveryMemberTheStockDialectOverridesIsDelegated() {
        val missing = CHouseDialect::class.java.declaredMethods
            .filter { !Modifier.isStatic(it.modifiers) && !Modifier.isPrivate(it.modifiers) && !it.isSynthetic && it.name != "getDbms" }
            .filter { method ->
                runCatching { CHouseFamilyDialect::class.java.getDeclaredMethod(method.name, *method.parameterTypes) }.isFailure
            }
            .map { it.name }
        assertEquals(emptyList<String>(), missing)
        assertTrue(SqlLanguageDialect::class.java.isAssignableFrom(CHouseFamilyDialect::class.java))
    }

    companion object {
        @JvmStatic
        fun throwPce(@Suppress("UNUSED_PARAMETER") parameter: SqlParameter): Boolean = throw ProcessCanceledException()

        @JvmStatic
        fun throwError(@Suppress("UNUSED_PARAMETER") parameter: SqlParameter): Boolean = throw AssertionError("boom")

        @JvmStatic
        fun returnTrue(@Suppress("UNUSED_PARAMETER") parameter: SqlParameter): Boolean = true
    }
}
