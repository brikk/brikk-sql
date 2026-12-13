package dev.brikk.house.sql.intellij.catalog

import com.intellij.database.Dbms
import com.intellij.database.console.JdbcConsole
import com.intellij.database.dataSource.DatabaseConnectionCore
import com.intellij.database.dataSource.LocalDataSource
import com.intellij.database.model.ObjectKind
import com.intellij.database.util.ObjectPath
import com.intellij.database.util.SearchPath
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.brikk.house.sql.dialects.Dialects
import dev.brikk.house.sql.intellij.testing.BackgroundErrors
import dev.brikk.house.sql.intellij.testing.RecordingConsole
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking

/** Regressions for namespace control-character rejection, peer backslash quoting, and TextExplain namespace guards (RN-05). */
class CatalogSearchPathSecurityTest : BasePlatformTestCase() {
    private val connections = ArrayList<Connection>()

    private val doris = CatalogSchemaSearchPath(
        quote = '`',
        useSchema = "use {catalog}.{schema}",
        useBareSchema = "use {schema}",
        useCatalog = "SWITCH {catalog}",
        catalogProbes = emptyList(),
        schemaProbes = emptyList(),
        defaultCatalog = "internal",
    )

    private val trino = CatalogSchemaSearchPath(
        quote = '"',
        useSchema = "USE {catalog}.{schema}",
        catalogProbes = emptyList(),
        schemaProbes = emptyList(),
        schemaRequired = true,
    )

    private val duckdb = CatalogSchemaSearchPath(
        quote = '"',
        useSchema = "USE {catalog}.{schema}",
        useBareSchema = "USE {schema}",
        useCatalog = "USE {catalog}",
        catalogProbes = listOf(NamespaceProbe.Column(DUCKDB_READ_BACK, "catalog")),
        schemaProbes = listOf(NamespaceProbe.Column(DUCKDB_READ_BACK, "schema")),
    )

    override fun tearDown() {
        try {
            connections.forEach(Connection::close)
        } finally {
            super.tearDown()
        }
    }

    private fun catalog(name: String): ObjectPath = ObjectPath.create(name, ObjectKind.DATABASE)

    private fun path(vararg names: String): SearchPath =
        SearchPath.of(names.drop(1).fold(catalog(names[0])) { parent, name -> parent.append(name, ObjectKind.SCHEMA) })

    private fun connection(engine: Connection) =
        databaseConnection(engine.also { connections += it }, LocalDataSource(), Dbms.POSTGRES, otherRequestor())

    fun testControlCharactersNulAndEmptyNamesAreRejectedInSwitchSql() {
        val badNames = listOf(
            "",
            "web\u0000evil",
            "web\n; DROP TABLE t",
            "web\r; DROP TABLE t",
            "web\tname",
            "web\u007Fname",
            "web\u2028name",
            "web\u2029name",
        )
        for (strategy in listOf(doris, trino, duckdb)) {
            for (bad in badNames) {
                assertNull("schema '$bad' must be refused", strategy.switchSql(path("catalog", bad)))
                assertNull("catalog '$bad' must be refused", strategy.switchSql(path(bad, "schema")))
                assertNull("bare catalog '$bad' must be refused", strategy.switchSql(path(bad)))
                assertNull("bare schema '$bad' must be refused", strategy.switchSql(SearchPath.of(ObjectPath.create(bad, ObjectKind.SCHEMA))))
            }
        }
        val blankTemplate = CatalogSchemaSearchPath('"', "", catalogProbes = emptyList(), schemaProbes = emptyList())
        assertNull(blankTemplate.switchSql(path("a", "b")))
    }

    fun testReadBackRejectsServerValuesWithControlCharacters() {
        val engine = embeddedDuckdb()
        val conn = connection(engine)
        val badSchema = CatalogSchemaSearchPath(
            quote = '"',
            useSchema = "USE {catalog}.{schema}",
            catalogProbes = listOf(NamespaceProbe.Value("SELECT 'memory'")),
            schemaProbes = listOf(NamespaceProbe.Value("SELECT 'web' || chr(10) || 'evil'")),
        )
        assertNull(badSchema.readBack(conn))

        val badCatalog = CatalogSchemaSearchPath(
            quote = '"',
            useSchema = "USE {catalog}.{schema}",
            catalogProbes = listOf(NamespaceProbe.Value("SELECT 'cat' || chr(13) || 'evil'")),
            schemaProbes = listOf(NamespaceProbe.Value("SELECT 'main'")),
        )
        assertNull(badCatalog.readBack(conn))
    }

    fun testStandardDoubledQuoteEnginesKeepLiteralBackslashesOnRealDuckdb() {
        val engine = embeddedDuckdb()
        val conn = connection(engine)
        engine.createStatement().use {
            it.execute("CREATE SCHEMA \"a\\b\"\"c\"")
        }
        val target = path("memory", "a\\b\"c")
        val sql = checkNotNull(duckdb.switchSql(target))
        assertEquals("USE \"memory\".\"a\\b\"\"c\"", sql)
        engine.createStatement().use { it.execute(sql) }
        assertEquals(target.current, duckdb.readBack(conn)?.current)

        assertEquals("use `a\\`.`b`", doris.switchSql(path("a\\", "b")))
        assertEquals("USE \"a\\\".\"b\"", trino.switchSql(path("a\\", "b")))
    }

    fun testTokenizerIdentifierEscapesDistinguishStandardAndBackslashDialects() {
        for (dialect in listOf("doris", "trino", "duckdb", "datafusion", "spice")) {
            assertFalse(dialect, '\\' in Dialects.forName(dialect).tokenizerConfig.identifierEscapes)
        }
        for (dialect in listOf("clickhouse", "bigquery")) {
            assertTrue(dialect, '\\' in Dialects.forName(dialect).tokenizerConfig.identifierEscapes)
        }
    }

    fun testTextExplainRefusesControlCharactersBeforeStrategyAndKeepsStandardAndCustomBehavior() {
        val errors = BackgroundErrors(testRootDisposable)
        // Use an in-memory LightVirtualFile (not VirtualFileWithId) so JdbcConsole.setSearchPath
        // updates console.currentNamespace without persisting through VFS attribute enumerators
        // (SimpleStringPersistentEnumerator rejects multi-line strings before TextExplainService sees them).
        val file = LightVirtualFile("explain-sec-${UUID.randomUUID()}.sql", "SELECT 1")
        val engine = embeddedDuckdb().also { connections += it }
        engine.createStatement().use { it.execute("CREATE SCHEMA \"a\\b\"") }

        RecordingConsole(project, file, "h2.unified").use { recording ->
            val opened = AtomicInteger()
            val switchCalls = AtomicInteger()
            val executed = CopyOnWriteArrayList<String>()
            val helper = recordingStatements(
                databaseConnection(engine, recording.console.dataSource, recording.console.dataSource.dbms, otherRequestor()),
                executed,
            )

            fun explainWith(strategy: CatalogSearchPathStrategy): ExplainOutcome {
                val profile = object : TextExplainProfile {
                    override val dbms = recording.console.dataSource.dbms
                    override val productLabel = "SecurityFixture"
                    override val dialect = "trino"
                    override val enabled = true
                    override val searchPath = strategy
                }
                val service = object : TextExplainService(project, errors.newScope(testRootDisposable)) {
                    override val profile = profile
                    override suspend fun <T> withHelperConnection(console: JdbcConsole, use: suspend (DatabaseConnectionCore) -> T): T {
                        opened.incrementAndGet()
                        return use(helper)
                    }
                }
                return runBlocking { service.explain(recording.console, "SELECT 1") }
            }

            try {
                // Control characters in console namespace are refused before calling the strategy or opening a helper connection.
                val spyStrategy = object : CatalogSearchPathStrategy {
                    override fun switchSql(path: SearchPath): String {
                        switchCalls.incrementAndGet()
                        return "USE \"memory\".\"main\""
                    }
                    override fun readBack(connection: DatabaseConnectionCore): SearchPath? = null
                }
                for (bad in listOf("web\u0000", "web\n; DROP TABLE t", "web\r", "\n")) {
                    recording.console.setSearchPath(path("memory", bad))
                    assertEquals(bad, recording.console.currentNamespace?.name)
                    val outcome = explainWith(spyStrategy)
                    assertTrue("$bad: $outcome", outcome is ExplainOutcome.Refused)
                }
                assertEquals("strategy not called for unsafe namespaces", 0, switchCalls.get())
                assertEquals("no helper connection opened for unsafe namespaces", 0, opened.get())

                // Literal backslashes remain supported on standard (non-backslash-escaping) dialects like Trino.
                recording.console.setSearchPath(path("memory", "a\\b"))
                assertEquals(ExplainOutcome.Plan("physical_plan"), explainWith(trino))
                assertEquals(listOf("USE \"memory\".\"a\\b\"", "EXPLAIN SELECT 1"), executed.toList())

                // Trusted custom strategies keep their contract without keyword filtering.
                executed.clear()
                recording.console.setSearchPath(path("memory", "main"))
                val customStrategy = object : CatalogSearchPathStrategy {
                    override fun switchSql(path: SearchPath): String = "SET SCHEMA 'memory.main'"
                    override fun readBack(connection: DatabaseConnectionCore): SearchPath? = null
                }
                assertEquals(ExplainOutcome.Plan("physical_plan"), explainWith(customStrategy))
                assertEquals(listOf("SET SCHEMA 'memory.main'", "EXPLAIN SELECT 1"), executed.toList())
                assertEmpty(recording.requests)
            } finally {
                recording.console.setSearchPath(null)
            }
        }
        errors.awaitScopes()
        errors.assertNone()
    }

    private companion object {
        const val DUCKDB_READ_BACK = "SELECT current_database() AS catalog, current_schema() AS schema"
    }
}
