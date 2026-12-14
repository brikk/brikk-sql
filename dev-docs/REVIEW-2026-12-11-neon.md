# Code Review (Gemini 4 Neon), 2026-12-11

A review of `main` (at `6726fbec`, after the `quality-check-fixes` merge), respecting the
standing constraint that the core SQLGlot port keeps its upstream shape and `sqlglot:`
provenance comments, and excluding items already fixed or settled in
[QUALITY-CHECK-fable.md](QUALITY-CHECK-fable.md) (`FQ-01`–`FQ-31`) except where newly
committed code has regressions or missed edge cases.

## Verdict

The codebase is unusually disciplined for a ~170k-line SQLGlot port: the sync boundary with
upstream SQLGlot is well-maintained, binary compatibility is actively guarded, and
`quality-check-fixes` closed many structural and lifecycle issues.

The remaining major flaws are concentrated in the **Brikk-native layers**: pipe lowering,
scope/nullability/shape analysis, DataFusion/ClickHouse extensions, verifiers/oracle,
metadata codegen, and IntelliJ integration. None of them requires diverging from SQLGlot's
parser/generator architecture.

## Summary

| ID | Severity | Area | Summary |
| --- | --- | --- | --- |
| RN-01 | Critical | Oracle | `PostgresVerifier` executes `COPY ... TO/FROM PROGRAM` and `COPY ... TO <path>` as superuser on the host OS |
| RN-02 | Critical | IntelliJ | `HostSqlChannel.later` invokes `PsiManager.dropPsiCaches()` (`WriteAction`) inside `Application.runReadAction` |
| RN-03 | Critical | IntelliJ | FQ-09 regression: `StreamingCancel.awaitHandled` still checks `!engine.isDisposed`, releasing consoles early after any other project closes |
| RN-04 | Critical | IntelliJ | `MaskingSqlLexer` `starts` cache corrupts on non-monotonic `start()` / mutable buffers, and lookahead helpers read past `bufferEnd` |
| RN-05 | High | IntelliJ | Second-order SQL injection in `CatalogSchemaSearchPath.quoted` on backslash-escaping engines (`TextExplain` / schema switch) |
| RN-06 | High | Core | Catastrophic ReDoS in `DatafusionTypes.ARROW_FIELD`, reachable from SQL via `arrow_cast` |
| RN-07 | High | Core | `PipeDesugar` aliases mutable `Expression` nodes across `Select`/`Group`/`Order`, leaks correlated subquery columns, strips `PipeSet` quotes, and misorders `PipeJoin` after `ORDER BY` |
| RN-08 | High | Core | `CaretCompletion.complete()` indexes `edit.marked` with offsets from the recovered text (`StringIndexOutOfBoundsException`) |
| RN-09 | High | Core | `MappingSchema` mutates unsynchronized caches on read paths and returns shared mutable `DataType` AST nodes |
| RN-10 | High | Core | Uncanonicalized `sourceDialect` in `transpileAll`, `SqlFragment`, and `SourcePreserving` breaks dialect aliases and same-dialect checks |
| RN-11 | High | Core | `Serde.dump()` crashes with `IllegalStateException` on non-scalar `meta` entries written by `AnnotateTypes` (`query_type`) and `NormalizeIdentifiers` (`dot_parts`) |
| RN-12 | High | Core | `AnnotateNullability` collides cross-schema and `__slots` tables, marks `NullSafeEQ`/`NullSafeNEQ` nullable, and swallows all exceptions from `traverseScope` |
| RN-13 | High | Core | `expandStarModifiers` silently drops unknown `SET`/`REPLACE` columns if any alias anywhere in the query shares the lowercase name |
| RN-14 | High | IntelliJ | `EditorPolicies.coreParses` swallows `ProcessCanceledException` and `Error` inside `CachedValuesManager`, caching `false` |
| RN-15 | High | IntelliJ | `LiveCatalogService` debouncer + ticket ordering race silently drops fresh harvests; application-scoped coroutines leak `Project`/`DatabaseSession` |
| RN-16 | High | IntelliJ | `DataSourceVerification` caches `WeakReference(file.project)` per `LocalDataSource`, breaking global data sources when one project closes |
| RN-17 | High | IntelliJ | Synchronous JDBC / native verifier I/O on the EDT in `PipeActions.preview` and `PipeExecution.execute` |
| RN-18 | High | IntelliJ | Dynamic plugin unload blockers (`CooperativeAction` delegate chains and host `PsiFile` `UserData`) |
| RN-19 | High | Verifiers | Lost-cancellation race in `JdbcClickhouseQueryConnection` and `JdbcDuckdbQueryConnection` pins bounded worker pools |
| RN-20 | High | Verifiers | `DorisVerifier.errorAt` matches user SQL before `(line, pos)`, causing wrong positions and uncaught `NumberFormatException` |
| RN-21 | High | Verifiers | `ConnectionDuckdbVerifier` applies 256 nesting / 8 MB limits to expanded `json_serialize_sql` JSON, returning false `Unavailable` on valid flat SQL |
| RN-22 | High | Oracle | `PostgresVerifier` omits `PREPARE` prefix shift on non-`42601` error positions, misses `unavailableReason` pre-check, leaves `autoCommit` unguarded, and skips `finally` in `close()` |
| RN-23 | High | Oracle | `ClickhouseVerifier` misclassifies `"Syntax error"` substring as `Rejected` and resource/engine failures as `Accepted` |
| RN-24 | High | Metadata | `GeneratedSpiceFunctionCatalogKt.spiceEvidence18()` is at 44,807 B (68.4% of JVM's hard 65,535 B limit); unchunked `<clinit>`s grow linearly per release |
| RN-25 | High | Metadata | Eager `<clinit>` cascades (`HazardRegistry`, `GeneratedKeywords`, ClickHouse, DuckDB, Spice/DataFusion) defeat per-dialect isolation and bloat heap |
| RN-26 | Medium-High | Core | Unbounded recursion / `StackOverflowError` bypasses `Parser.validateNesting` on unary/CASE/`AT TIME ZONE` and in `Generator.sql` / `Expression` methods on flat binary chains |
| RN-27 | Medium | Secondary | Secondary correctness, performance, contract, and tooling items (see Section 6) |

---

## 1. Security & Unsafe Execution

### RN-01. Host OS command execution & arbitrary file I/O in `PostgresVerifier` (CRITICAL)

- **File:** `brikk-sql-oracle/src/dev.brikk.house.sql.verify/PostgresVerifier.kt:36-38, 152-161, 172-178`
- **Mechanism:** Any statement rejected by `PREPARE` with SQLSTATE `42601` (all DDL/utility statements) falls back to `verifyByRolledBackExecution(sql, conn)`, which executes `sql` directly inside `BEGIN; <sql>; ROLLBACK` as the embedded PostgreSQL superuser (`postgres`), running under the JVM's OS user.
  - `COPY (SELECT 1) TO PROGRAM '<cmd>'`, `COPY ... FROM PROGRAM '<cmd>'`, and `COPY ... TO '/arbitrary/host/path'` are non-preparable utility statements (`42601`), execute inside a transaction without raising `25001`, and run `/bin/sh -c` or read/write host files **before** `ROLLBACK`. Transaction rollback cannot undo OS command execution or external file writes.
  - `DO $$ ... $$` blocks likewise execute arbitrary PL/pgSQL.
  - The class KDoc (lines 36–38) states that any non-transactional side effect *"would run against the throwaway embedded instance only"*, which is false: `COPY ... PROGRAM` and `COPY ... TO <path>` escape the embedded instance onto the host OS.

### RN-05. Second-order SQL injection in `CatalogSchemaSearchPath.quoted` (HIGH)

- **Files:**
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.catalog/CatalogSearchPath.kt:65-97`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.catalog/TextExplain.kt:133-143, 214-217`
- **Mechanism:** `quoted(name)` (line 96) only doubles the quote character:
  ```kotlin
  private fun quoted(name: String): String = "$quote${name.replace("$quote", "$quote$quote")}$quote"
  ```
  - On engines that interpret backslash escapes inside quoted identifiers (e.g., ClickHouse backticks `` \` ``) or when `\` is active inside quotes, a server-supplied catalog/schema name ending in `\` or containing `` \` `` escapes the closing delimiter.
  - NUL (`\u0000`) and control characters (`\r`, `\n`) are not rejected.
  - `TextExplainService.explain()` feeds server-supplied `console.currentNamespace` into `strategy.switchSql(...)` and executes the resulting SQL directly on the helper connection (`connection.executeStatement(...)`).

---

## 2. Core Engine: Correctness, AST Integrity, Concurrency & DoS

### RN-06. Catastrophic ReDoS in `DatafusionTypes.ARROW_FIELD` reachable from SQL (HIGH)

- **File:** `brikk-sql/src/dev.brikk.house.sql/optimizer/DatafusionTypes.kt:12, 25, 56, 80, 163`
- **Mechanism:** Line 12 defines:
  ```kotlin
  private val ARROW_FIELD = Regex("^\"((?:[^\"]|\\\\.)*)\":\\s*(.*)$")
  ```
  Unlike `JSON_TOKEN` on line 13 (`[^\"\\\\]`), the negated class `[^\"]` does **not** exclude `\\`. Every `\\` pair matches either as `\\.` (one step) or `[^\"]` + `[^\"]` (two steps), causing $O(2^{N/2})$ backtracking whenever the input has repeated backslashes without a terminating `":`.
- **Impact:** Directly reachable from SQL via `arrow_cast(1, 'Struct("\\\\\\...\\')` (or `dataTypeFromStr(..., Dialects.DATAFUSION)`). With ~50–60 backslashes (well under the 100,000-character length guard on line 25), `DatafusionTypes.parse` hangs the calling or IDE highlighting thread indefinitely.

### RN-07. AST corruption & semantic bugs in `PipeDesugar` (HIGH)

- **File:** `brikk-sql/src/dev.brikk.house.sql/ast/PipeDesugar.kt:192-215, 330-349, 641, 768-793`
- **Mechanisms:**
  1. **Shared mutable child nodes across `Select`, `Group`, and `Order` (lines 768–793):** In `applyAggregateGroupOrderBy`, `element.set("this", inner.args["alias"])` (line 769) and `val groupExprs = aggregatesOrGroups.map { (it.args["alias"] ?: it) as Expression }; query.set("group", Group(...))` (lines 785–786) insert nodes without `.copy()`. `Expression.setParent()` overwrites `parent`/`argKey`/`index` each time. Desugaring `FROM t |> AGGREGATE COUNT(*) AS c GROUP BY a` leaves `Select.expressions[0]` and `Group.expressions[0]` pointing to the **same `Column` instance** with `parent === Group`. With `GROUP BY a + 1 AS k DESC`, the same `Identifier("k")` is shared by `Alias`, `Group`, and `Ordered`. Downstream passes checking `parent`, `findAncestor`, `replace()`, or `objectId` (`QualifyColumns`, `Scope`, `TypeAnnotator`) misclassify or mutate the wrong clause.
  2. **Correlated subqueries bypass `directProjection` boundary (lines 192–215):** `stageColumns` collects columns for `PipeWhere` / `PipeOrderBy` via `walkInScope`, which stops at subqueries. For `SELECT a FROM t |> WHERE EXISTS (SELECT 1 FROM u WHERE u.k = t.secret)` or `SELECT a FROM t |> ORDER BY (SELECT v FROM u WHERE u.k = t.secret LIMIT 1)`, `stageColumns` is empty, `stageColumns.all { ... }` is vacuously `true`, and `pipeInputCte` is skipped — exposing unprojected columns (`t.secret`) and old table namespaces across the projection boundary.
  3. **`PipeSet` strips quoting from quoted identifiers (line 336):** `toIdentifier((assignment.thisArg as Expression).name)` discards `Identifier.quoted`, turning `|> SET "CaseCol" = 1` or `|> SET "select" = 1` into unquoted `REPLACE (1 AS CaseCol)` / `REPLACE (1 AS select)`.
  4. **`PipeJoin` does not materialize an input `ORDER BY` (line 641):** `needsWholeRows` checks `query.args["order"] != null` for `PipeAggregate` (line 640) but omits it for `PipeJoin` (line 641), merging `JOIN u` into the same `SELECT` while keeping `ORDER BY x`.

### RN-08. `CaretCompletion.complete()` crashes on recovered pipe queries (HIGH)

- **File:** `brikk-sql/src/dev.brikk.house.sql/scope/ScopeAnalysis.kt:103, 226, 243-246, 379-398`
- **Mechanism:** `recover(edit.marked)` parses a modified string (`renamed` inserts `" AS brikk_target_7f3a"` at lines 387–388; `blanked` splices a clause; `balanced` appends closing brackets) and returns `Pair<ParsedRegion, List<Splice>>` where `parsed.tokens` carry offsets into the **recovered** string, discarding the recovered string itself. `complete()` then calls `lowerPipes(statement, dialect, names, edit.marked, range.first, checkCanceled)` (line 246) with the unrecovered `edit.marked`. Line 103 executes `text.substring(it.first - base, it.last + 1 - base)`.
- **Impact:** Calling `RelationScope.complete` on `FROM t |> RENAME a<caret> |> SELECT x` shifts the `SELECT` token's range past `edit.marked.length` and throws `StringIndexOutOfBoundsException`. When recovery shortens the text, `lowerPipes` silently slices the wrong substring as the stage keyword.

### RN-09. `MappingSchema` thread-safety & shared mutable `DataType` AST corruption (HIGH)

- **Files:**
  - `brikk-sql/src/dev.brikk.house.sql/optimizer/Schema.kt:495-525`
  - `brikk-sql/src/dev.brikk.house.sql/optimizer/AnnotateTypes.kt:359-365, 588-596, 1619, 1861, 1908, 1945`
- **Mechanisms:**
  1. **Unsynchronized cache mutations on read paths:** `MappingSchema` writes to unsynchronized `HashMap`s (`typeMappingCache`, `normalizedNameCache`) and mutable fields (`cachedDepth`, `supportedTableArgsCache`) during read operations (`getColumnType`, `columnNames`, `hasColumn`, `find`, `depth`). Sharing one constructed `MappingSchema` across concurrent threads risks data races and `ConcurrentModificationException`.
  2. **Uncopied mutable `DataType` AST nodes:** `toDataType` caches and returns the mutable `DataType` node directly without `.copy()`. `TypeAnnotator` assigns it to `expression.typeSlot` and embeds it directly inside `ColumnDef`, `DataType(ARRAY)`, and `DataType(MAP)`, mutating `parent`/`argKey`/`index` on the shared cached instance across expressions and queries even on a single thread.

### RN-10. Uncanonicalized `sourceDialect` breaks dialect aliases and same-dialect detection (HIGH)

- **Files:**
  - `brikk-sql/src/dev.brikk.house.sql/dialects/Dialect.kt:565`
  - `brikk-sql/src/dev.brikk.house.sql/shape/SqlFragment.kt:186, 651`
  - `brikk-sql/src/dev.brikk.house.sql/shape/SourcePreserving.kt:104`
  - `brikk-sql/src/dev.brikk.house.sql/generator/Generator.kt:87-88, 1687, 5806`
- **Mechanism:** `transpileAll` resolves `val source = Dialects.forName(read)` (which canonicalizes aliases and trims whitespace), yet passes raw `sourceDialect = read.ifBlank { null }` instead of `source.name.ifEmpty { null }` (and `SqlFragment` similarly passes raw `dialect.ifBlank { null }`).
  - Calling `transpile(sql, read = "postgresql", write = "postgres")` — or using `"sparksql"`, `"arrow-datafusion"`, `"sqlglot"`, or `" postgres "` — causes `isCrossDialectFrom("postgres")` to return **`true`** for same-dialect transpilation and breaks source-aware checks across `Generator.kt:1687` (`setOf("spark", "spark2")`), `Generator.kt:5806`, `ClickhouseGenerator.kt`, `DuckdbGenerator.kt`, and `ClickhouseSettings.kt`.
  - Conversely, `SourcePreserving.kt:104` passes `sourceDialect = sourceDialect.name`, which is `""` (non-null) for the base dialect, causing `isCrossDialectFrom(...)` to treat base-dialect input as cross-dialect.

### RN-11. `Serde.dump()` crashes on optimizer-produced `meta` entries (HIGH)

- **Files:**
  - `brikk-sql/src/dev.brikk.house.sql/ast/Serde.kt:215-218, 304-312`
  - `brikk-sql/src/dev.brikk.house.sql/optimizer/AnnotateTypes.kt:660`
  - `brikk-sql/src/dev.brikk.house.sql/optimizer/NormalizeIdentifiers.kt:41`
  - `brikk-sql/src/dev.brikk.house.sql/optimizer/QualifyColumns.kt:982`
- **Mechanism:** `Serde.dump()` passes every `Expression.meta` entry (except `line_start`/`col_start`) to `scalarToJson()`, which throws `IllegalStateException("Unsupported scalar in expression args/meta: ...")` on any non-scalar value.
  - `AnnotateTypes.kt:660` stores a `DataType` (`Expression`) in `scope.expression.meta["query_type"]` for every BigQuery (`queryResultsAreStructs`) query.
  - `NormalizeIdentifiers.kt:41` (`storeOriginalColumnIdentifiers = true`, enabled by `qualify()`) and `QualifyColumns.kt:982` store a `List<String>` in `node.meta["dot_parts"]`.
- **Impact:** Calling `Serde.dump()` on annotated BigQuery trees or qualified trees retaining `dot_parts` throws `IllegalStateException`.

### RN-12. `AnnotateNullability` cross-schema/slot collisions, wrong null-safe operator semantics, and swallowed cancellation (HIGH)

- **File:** `brikk-sql/src/dev.brikk.house.sql/optimizer/AnnotateNullability.kt:101-105, 269, 361-366, 418-435`
- **Mechanisms:**
  1. **Cross-schema and slot/table collisions (lines 361–366, 418–435):** `columnNullability` passes only `source.name` to `declaredNullability`, discarding `source.db` and `source.catalog`. `declaredNullability` iterates `inputs.tables` matching `catalogTableParts(tableName).last()` before checking `inputs.slots`. `SELECT id FROM db2.users` picks up `db1.users`, and `FROM events()` (bound to `__slots.events` by `SqlFragment.bindSlots`) picks up `public.events` from `inputs.tables` instead of the slot's nullability.
  2. **Null-safe comparisons wrongly marked nullable (line 269):** `NullSafeEQ` (`<=>` / `IS NOT DISTINCT FROM`) and `NullSafeNEQ` (`IS DISTINCT FROM`) extend `Binary` and have no dedicated branch in `NullabilityAnnotator.visit()`, falling through to `operatorRule(...)` and reporting `nullable = true` whenever either operand is nullable — causing false `HAS_LESS` nullability mismatches in `Shape.compare()`.
  3. **Broad exception swallowing (lines 101–105):** `val scopes = try { traverseScope(expression) } catch (_: Exception) { emptyList() }` catches runtime bugs and IDE `ProcessCanceledException`, silently falling back to `scope = null` and dropping outer-join/CTE nullability propagation.

### RN-13. `expandStarModifiers` silently drops unknown `SET`/`REPLACE` columns (HIGH)

- **File:** `brikk-sql/src/dev.brikk.house.sql/shape/SqlFragment.kt:1030-1066`
- **Mechanism:** After `qualify()`, `expandStarModifiers` validates `requestedReplaces - unresolvedReplaces` against `qualified.findAll(Alias::class).map { it.alias.lowercase() }.toSet()` — every `Alias` across all CTEs, subqueries, and earlier pipe stages, folded to lowercase.
- **Impact:** In `FROM t |> EXTEND 1 AS x |> DROP x |> SET x = 2` (or `WITH c AS (SELECT 1 AS nope) SELECT * REPLACE (2 AS nope) FROM t`), `qualify()` expands `*` without the unknown column and drops the replacement, while `expandStarModifiers` finds `"x"` / `"nope"` on the earlier CTE's `Alias` and returns SQL that silently omitted `SET` instead of throwing `ShapeError`.

### RN-26. Unbounded recursion / `StackOverflowError` bypasses `Parser.validateNesting` (MEDIUM-HIGH)

- **Files:**
  - `brikk-sql/src/dev.brikk.house.sql/parser/Parser.kt:1167-1180, 1844-1857`
  - `brikk-sql/src/dev.brikk.house.sql/generator/Generator.kt:638`
  - `brikk-sql/src/dev.brikk.house.sql/ast/Expression.kt:302, 511-565`
- **Mechanism:** `validateNesting` only counts `L_PAREN`, `L_BRACKET`, and `L_BRACE`. Chained unary operators (`NOT NOT ...`), nested `CASE ... END`, and recursive `parseAtTimeZone` bypass it and overflow the JVM stack in the parser. Additionally, flat chained binary expressions (`SELECT 1 + 1 + ...` with several thousand terms) parse iteratively into a deep left-leaning AST that overflows the JVM stack in recursive `Generator.sql()`, `Expression.equals()`, `Expression.hashCode()`, `Expression.toString()`, and `Expression.depth`.

---

## 3. IntelliJ Platform Support: Threading, Lifecycle, Cancellation & Lexer

### RN-02. `WriteAction` invoked inside `ReadAction` in `HostSqlChannel` (CRITICAL)

- **File:** `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.host/HostSql.kt:208-232`
- **Mechanism:** `later(file)` schedules `DumbService.runWhenSmart` on the EDT and wraps `reanalyze(current)` in `ApplicationManager.getApplication().runReadAction(...)` (line 214). The default `reanalyze(file)` (line 229) calls `PsiManager.getInstance(file.project).dropPsiCaches()`, which acquires a `WriteAction` (`PsiManagerImpl.dropPsiCaches()`). When `runWhenSmart` runs after indexing without an outer write-intent permit, IntelliJ throws `IllegalStateException("WriteAction can not be called from ReadAction")` (and logs invalid action-chain warnings otherwise). `HostSqlChannelTest` missed this because it overrides `reanalyze()` to a no-op.

### RN-03. FQ-09 regression: `StreamingCancel.awaitHandled` still checks `engine.isDisposed` (CRITICAL)

- **File:** `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij/StreamingCancel.kt:101, 143-148, 186, 200-220`
- **Mechanism:** Commit `2717d033` established that `JdbcEngine.isDisposed` (`myProjectClosing`) turns permanently `true` on a live console whenever **any other project** closes, and intentionally avoided it in `requestFinished` and `finishes(wait = true)`. However, `awaitHandled` (line 206) still checks `!engine.isDisposed`:
  ```kotlin
  while (!handled.await(RECHECK_MILLIS, TimeUnit.MILLISECONDS) && !engine.isDisposed && !retired())
  ```
  Once any unrelated project has closed, `awaitHandled` returns after 100 ms without waiting for the stock cancel to be handled, and `cancel()` releases the engine thread while the stock cancel is still pending.
- **Related gaps in the same file:**
  - `finishes(running, wait = false)` (line 186) waits the full `deadline` without checking `retired()`, stalling for the remaining deadline and sending a redundant disconnect after the user already deactivated the connection.
  - `watch = Disposer.newDisposable("streaming cancel")` (line 101) has no parent disposable, leaking `DataAuditor`, `StreamingRequest`, `session`, `engine`, and `connection` if a cancel hangs.
  - `retired()` (line 217) catches `RuntimeException`, which catches `ProcessCanceledException`/`CancellationException`.

### RN-04. `MaskingSqlLexer` cache corruption & out-of-range buffer probes (CRITICAL / HIGH)

- **Files:**
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.lexer/MaskingSqlLexer.kt:62-63, 86-114, 177-211, 318-327, 336-353, 400-421, 468-471`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.lexer/CoreStatements.kt:47-70`
- **Mechanisms:**
  1. **`starts` cache corruption (`MaskingSqlLexer.kt:86-114`):** `starts` clears only when `buffer !== startsBuffer` and only appends when `baseLexer.tokenStart > starts.last().offset`. Non-monotonic `start()` calls on the same buffer leave earlier offsets uncached (causing `restore()` to resume mid-statement with corrupted context), and in-place edits to a mutable `CharSequence` leave stale offsets/states.
  2. **Lookahead reads past `bufferEnd` (`MaskingSqlLexer.kt:177-211, 339, 402, 469`):** Every raw-buffer helper (`offsetAfterWhitespace`, `nextIs`, `nextIsDigit`, `wordsFollow`, `isWordAt`, `bufferWord`, `ifIsStatement`, `consumeBalancedIfNext`) bounds against `buffer.length` instead of `base.bufferEnd`, reading into following statements during sub-range / incremental lexing.
  3. **Related lexer hazards:** `CoreStatements.of` (`CoreStatements.kt:49, 58`) similarly trusts `text === this.text` on mutable `CharSequence`s and executes $O(N)$ `contentEquals` while holding a global `@Synchronized` lock. `MaskingSqlLexer.collapseRoutineBody` (line 321) and `DatafusionFamilyLexer.followedByNamedArrow` (line 41) read `base.tokenText` without checking `base.tokenType != null` at EOF. `MaskingSqlLexer.consumeBalancedIfNext` (lines 406–420) scans raw characters without ignoring strings/comments (so `CAST(x AS ENUM('a>b'))` terminates the mask early).

### RN-14. `ProcessCanceledException` & `Error` swallowed inside `CachedValuesManager` (HIGH)

- **Files:**
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.editor/EditorPolicies.kt:51-57`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.dialect/CHouseFamilyDialect.kt:108-114`
- **Mechanism:** `EditorPolicies.coreParses` runs `runCatching { parseOne(statement.text, dialect) }.getOrNull()` inside `CachedValuesManager.getCachedValue(statement)`. `runCatching` catches `Throwable` — swallowing `ProcessCanceledException`, `CancellationException`, and JVM `Error`s — and permanently caches `false` on the PSI element until the statement is edited.
- Additionally, `CHouseFamilyDialect.kt:108-114` calls `serverResolvedParameter?.invoke(...)` without unwrapping `InvocationTargetException`, turning a thrown `ProcessCanceledException` into a checked exception.

### RN-15. `LiveCatalogService` debouncer/ticket race & project lifecycle leaks (HIGH)

- **File:** `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.catalog/LiveCatalogService.kt:336-349, 381-410, 458-464, 553-556, 655-669`
- **Mechanisms:**
  1. **Silent catalog loss:** `inventoryChanged` acquires `ticket` **before** `debouncer.submit(...)`. If statement 1 queues `ticket1` (`order = 1`), a direct/connect harvest completes with `ticket2` (`order = 2`, setting `sharedAccepted = 2`), and statement 2 (`ticket3`, `order = 3`) is coalesced/dropped by `debouncer`'s `putIfAbsent`, then the debounced job runs with stale `ticket1`, harvests statement 2's fresh inventory, and `record()` rejects it as `Superseded` (`1 > 2` is false) — silently dropping the update (and dropping `notify = true` if statement 1 had `notify = false`). Issuing the ticket inside the debounced action avoids this.
  2. **Application-scoped coroutines capturing `Project` / `DatabaseSession`:** `LiveCatalogService` is an application-level service whose coroutines capture `Project`, `LocalDataSource`, and `DatabaseSession` without cancelling on project close or guarding `project.isDisposed` before `DatabaseConnectionManager.getInstance().build(project, ...)` (line 343). In `refresh(project, session, ticket)` (lines 381–394), if a session disposes before `request.promise` settles, `result.await()` suspends indefinitely on the application scope.

### RN-16. `DataSourceVerification` breaks global data sources across projects (HIGH)

- **File:** `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.diagnostics/DataSourceVerification.kt:57-90`
- **Mechanism:** `validators` is keyed only by `LocalDataSource` and caches a validator closing over `WeakReference(file.project)` from whichever project called `validator(file)` first. When Project A closes, Project B continues receiving that cached validator; `openHelper(projectA, ds)` sees `project.isDisposed == true` (or `null` after GC) and permanently returns `null`, breaking native verification for the global data source until IDE restart or URL/user edit. (Also, `login` at line 67 compares a 32-bit `Objects.hash(...)` `Int` instead of structural equality.)

### RN-17. Synchronous JDBC / native verifier I/O on the EDT in Pipe actions & execution (HIGH)

- **Files:**
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.pipe/PipeActions.kt:107-113`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.pipe/PipeEngine.kt:60-73`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.pipe/PipeExecution.kt:200-225`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.catalog/TextExplain.kt:295-303`
- **Mechanism:** `PipePreviewAction`, `PipePreviewIntention`, and `PipeDialect.execute` run on the EDT and synchronously call `lower()` / `check.validate(sql, file)`. When `PipeDialect.validator` uses `DataSourceVerification` (which invokes `runBlockingMaybeCancellable { builder.create() }` and remote JDBC queries) or multi-second engine verifiers, this blocks the EDT on network/JDBC I/O. Similarly, `TextExplainInterceptor.perform` runs `SqlScriptSnapshot.parse` over the full document synchronously on the EDT.

### RN-18. Dynamic plugin unload blockers (HIGH)

- **Files:**
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij/CooperativeAction.kt:31, 89-95`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij/CooperativeExecute.kt:20-24, 57-63`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.diagnostics/NativeErrorAnnotator.kt:198-213, 255`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.host/HostSql.kt:69-93, 148-163`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.relation/RelationAnalysis.kt:105-127`
- **Mechanism:**
  - When Plugin A and Plugin B wrap the same action ID and Plugin A unloads first, `actionManager.getAction(id) === action` is `false`; Plugin A only sets `detached = true`, leaving its wrapper (and `PluginClassLoader`) pinned inside Plugin B's `previous` chain forever.
  - `NativeErrorAnnotator`, `HostSqlChannel`, and `RelationAnalysis` attach plugin-class instances (and full script strings) to host `PsiFile` / host PSI `UserData` with no unload cleanup.

---

## 4. Verifiers & Oracle: Concurrency, Contracts & Recent-Fix Edge Cases

### RN-19. Lost-cancellation race in ClickHouse and DuckDB query connections (HIGH)

- **Files:**
  - `brikk-sql-verify-clickhouse/src/dev.brikk.house.sql.verify/ParseOnlyClickhouseVerifier.kt:94-125, 289-310`
  - `brikk-sql-verify-duckdb/src/dev.brikk.house.sql.verify/ConnectionDuckdbVerifier.kt:49-54, 97-120, 143-164`
- **Mechanism:** Both `JdbcClickhouseQueryConnection` (`@Volatile private var statement`) and `JdbcDuckdbQueryConnection` (`@Volatile private var running`) leave an unsynchronized window between `call.opened(opened)` and assigning the created `Statement`. A concurrent `cancel()` running during that window sees `null` and silently no-ops; the worker then creates and executes the statement uncanceled, pinning one of the bounded worker threads (only **2** threads in `ConnectionDuckdbVerifier`, 16 in `ParseOnlyClickhouseVerifier`). `cancel()` also races unsynchronized with `close()` on native JNI drivers.
- **Related ClickHouse gap (`ParseOnlyClickhouseVerifier.kt:66-70`):** Unlike `ConnectionDuckdbVerifier.verify()` (line 43), `ParseOnlyClickhouseVerifier.verify()` does not call `checkCanceled()` before UTF-8/hex allocation and worker submission.

### RN-20. `DorisVerifier.errorAt` crashes with `NumberFormatException` and misreports positions (HIGH)

- **File:** `brikk-sql-verify-doris/src/dev.brikk.house.sql.verify/DorisVerifier.kt:60-64, 99-104, 152, 167-202`
- **Mechanisms:**
  1. Doris's `ParseException.getMessage()` echoes the offending SQL **before** appending `(line N, pos P)`. `errorAt` matches the **first** occurrence of `Regex("""line\s+(\d+),\s*pos\s+(\d+)""")` and calls `.toInt()`. Invalid SQL such as `SELECT 'line 99999999999, pos 0' FROM` throws an uncaught **`NumberFormatException`** out of `verify()`/`verifyExpression()`/`verifyScript()`, violating `SqlVerifier`'s contract; `SELECT 'line 1, pos 0' FROM` maps the diagnostic to the wrong offset.
  2. `verifyScript` (lines 99–104) unconditionally passes `token.startIndex` to `VerifyError.atCodePoint`, dropping valid `line`/`charPositionInLine` when ANTLR synthesizes a missing token (`startIndex == -1`).
  3. `loadFromJar` (line 192) caches `Class<*>` in `JAR_CLASSES` *before* `LinkedParser` runs `<clinit>` and resolves reflective methods (line 170), permanently caching broken classes and leaking the `URLClassLoader` on init/linkage failure.

### RN-21. `ConnectionDuckdbVerifier` falsely returns `Unavailable` on valid flat SQL (HIGH)

- **Files:**
  - `brikk-sql-verify-duckdb/src/dev.brikk.house.sql.verify/DuckdbParseLimits.kt:4-23`
  - `brikk-sql-verify-duckdb/src/dev.brikk.house.sql.verify/SerializedSql.kt:61-85, 93-116`
- **Mechanism:** `duckdbParserResponseWithinBudget` applies `MAX_DUCKDB_PARSE_NESTING = 256` to **JSON `{`/`[` depth** and caps response text at 8 MB. Because DuckDB's `json_serialize_sql` nests ~2 JSON levels per chained binary operator and expands literals ~40–60x, a completely flat 0-paren query with ~125 additions (or a ~150 KB `IN` list) fails the budget and returns `VerifyResult.Unavailable("DuckDB verification is unavailable: invalid parser response.")`, while `ParseOnlyDuckdbVerifier` returns `Accepted`.

### RN-22. Missed edge cases in `PostgresVerifier` (HIGH / MEDIUM)

- **File:** `brikk-sql-oracle/src/dev.brikk.house.sql.verify/PostgresVerifier.kt:138-149, 152-162, 172-176, 225, 229-243`
- **Mechanisms:**
  1. **Unshifted error positions on `PREPARE` rejections (lines 152, 161, 225):** Non-`42601` rejections from `"PREPARE $name AS $sql"` pass `serverErrorMessage.position - 1` directly into `VerifyError.atCodePoint(sql, ...)` without subtracting `"PREPARE $name AS ".length` (21+ chars off, or dropped as `null` past `sql.length`).
  2. **Missing `unavailableReason != null` guard (line 138):** `if (closed) return unavailableResult()` ignores `unavailableReason != null`. After a cleanup failure or failed startup, `verify("")` or `verify("SELECT 1; SELECT 2")` still returns `Rejected` instead of `Unavailable`.
  3. **Unguarded `autoCommit` calls (lines 173–174):** `conn.autoCommit` reads/writes run outside `try` in `verifyByRolledBackExecution`, throwing raw `PSQLException` and leaving a dead `lazyConnection` installed on disconnect.
  4. **Non-`finally` `close()` (lines 230–243):** Unlike `markUnavailable()`, `close()` does not wrap `embedded?.close()` in `finally`, risking a leaked `postgres` OS subprocess on a non-`Exception` `Throwable`/`Error`.

### RN-23. `ClickhouseVerifier` (oracle) classification & multi-statement gaps (HIGH)

- **File:** `brikk-sql-oracle/src/dev.brikk.house.sql.verify/ClickhouseVerifier.kt:43, 78, 81-87`
- **Mechanisms:**
  1. `message.contains("Syntax error", ignoreCase = true)` falsely classifies valid SQL whose non-syntax error echoes an identifier/literal containing `"Syntax error"` (e.g., `SELECT * FROM "Syntax error"`) as `VerifyResult.Rejected`.
  2. `if (!syntaxError) return VerifyResult.Accepted` turns parser/engine resource limits (`TOO_DEEP_AST` 167, `TOO_BIG_AST` 168, `TOO_DEEP_RECURSION` 306, `TIMEOUT_EXCEEDED` 159, `MEMORY_LIMIT_EXCEEDED` 241) and internal failures into `VerifyResult.Accepted` (contrast with `ParseOnlyClickhouseVerifier.kt:211-214`).
  3. Direct `"EXPLAIN AST $sql"` concatenation performs no single-statement check.

---

## 5. Metadata Module: JVM Bytecode Limits & Startup Footprint

Measured directly on compiled bytecode in `build/artifacts/CompiledJvmArtifact/brikk-sql-metadatajvm/kotlin-output/` (143 `.class` files, 3.26 MB uncompressed bytecode, 1.18 MB JAR).

### RN-24. Generated method at 68.4% of JVM's 65,535-byte limit & unchunked `<clinit>`s (HIGH)

- **Files:**
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/GeneratedSpiceFunctionCatalog.kt:824-840`
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/GeneratedClickhouseFunctionCatalog.kt:10-14, 1682-1686, 3441-3610, 5442-5616`
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/GeneratedTrinoDuckdbHazards.kt:3407-4107`
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/GeneratedDorisProperties.kt:9-691`
- **Mechanism:**
  - `GeneratedSpiceFunctionCatalogKt.spiceEvidence18()` compiles to **44,807 bytes (68.4% of JVM's hard 65,535-byte `Code` limit)** because chunking counts functions (15 per chunk) rather than overload/sample weight — line 838 (`make_interval`) alone is 60,270 chars of source. One more combinatorial function in that chunk will break compilation with `Method code too large`.
  - Unchunked `<clinit>` methods grow linearly with releases/entries: `GeneratedClickhouseFunctionCatalogKt.<clinit>` is **14,663 B** (all 3 ClickHouse versions in one class; +5–7 KB per capture), `GeneratedTrinoDuckdbHazardsKt.<clinit>` is **14,382 B**, and `GeneratedDorisPropertiesKt.<clinit>` is **13,922 B**.

### RN-25. Eager `<clinit>` cascades defeat per-dialect isolation & bloat heap (HIGH)

- **Files:**
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/Hazards.kt:86-105`
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/GeneratedKeywords.kt:7, 682, 1321, 1988, 2559, 2878`
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/GeneratedClickhouseFunctionCatalog.kt:7, 10, 1682, 3606`
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/DuckdbMetadata.kt:4-8` & `GeneratedDuckdbDumps.kt:6`
  - `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/GeneratedSpiceFunctionCatalog.kt:2369-2542` & `GeneratedDatafusionFunctionCatalog.kt:1970-2133`
- **Mechanism:**
  1. `HazardRegistry.pairs` is an eager `mapOf(...)` referencing all 14 directional maps, loading all 7 `Generated*HazardsKt` classes (~515 KB bytecode) on any single-pair lookup, allocating two copies of every `FunctionHazard`, and retaining all 14 `*_HAZARD_ENTRIES` lists permanently.
  2. `GeneratedKeywords.kt` places all 6 keyword catalogs across ClickHouse, Doris, and Trino in one `<clinit>` (including dead `TRINO_483_KEYWORDS`).
  3. `GeneratedClickhouseFunctionCatalog.kt` eagerly builds all 3 historical ClickHouse catalogs (5,199 `FunctionDef` objects + 3 `byName` maps) when touching the default.
  4. `DuckdbMetadata.kt` eagerly loads and converts both 1.5.6 and 2.0.0 dumps and retains raw `DUCKDB_DUMPS` (~6,200 rows) permanently alongside the snapshots.
  5. `GeneratedSpiceFunctionCatalog.kt` / `GeneratedDatafusionFunctionCatalog.kt` put function catalogs and all 30 profile-evidence chunks in the same `<clinit>`, and allocate duplicate `SemanticProfile(notes = "...")` instances per row.

---

## 6. Secondary Flaws (RN-27, Medium / Low-Medium)

- **DataFusion diagnostics (`brikk-sql/src/dev.brikk.house.sql/diagnostics/DatafusionFunctionDiagnostics.kt:14, 33, 41-57`):**
  - Case-sensitive dialect check skips `"arrow-datafusion"` and mixed-case names.
  - Token-based arity counting counts commas inside `ORDER BY a, b` within aggregate calls (`stddev(x ORDER BY a, b)` produces a false arity `ERROR`).
  - Calls `datafusionCallSite(text, start, dialect)` per `Func` node without forwarding `checkCanceled`, causing $O(N^2)$ prefix re-tokenization (plus `tokens.drop(index + 1)` suffix copying).
- **ClickHouse semantic analysis (`brikk-sql/src/dev.brikk.house.sql/optimizer/ClickhouseDivisionTyping.kt:18-28`, `ClickhouseHigherOrderContracts.kt:23-36`, `ClickhouseCompositionValidation.kt:216-221, 954-972`, `AnnotateTypes.kt:382-386, 670-678`):**
  - Missing `node.parent is Dot` guard causes qualified UDF calls (`my_db.divideExact(1, 0)`) to be misclassified as builtins.
  - `TypeAnnotator.annotate` calls `inferClickhouseCompositionResultsWithSettings` once per scope, and on CTE queries `ClickhouseCompositionValidator` climbs to `root.root()` and recomputes `traverseScope(owner)` from scratch every time ($O(S \cdot N)$).
- **Scope/Shape/Certify edge cases:**
  - `ScopeEvaluator.kt:1042-1050`: `SELECT * REPLACE (1 AS A)` passes `replace.alias` (`String`) rather than `Identifier` to `same()`, bypassing identifier case-folding on `LOWERCASE`/`UPPERCASE` dialects.
  - `DdlCatalog.kt:43-44` vs `Shapes.kt:234-259`: `DdlCatalog.fromDdl` renders table parts with the DDL dialect's generator (e.g., `[dbo].[orders]`), which `catalogTableParts` (only supporting `"` and `` ` ``) cannot parse.
  - `SourcePreserving.kt:151-211, 290-305`: Unmemoized subtree `sameSyntax()`/`needsRewrite()` walks and linear token scans ($O(N^2)$), plus `nameToken` refuses braced parameters `${name}`.
  - `Certify.kt:450`: `setOf(dialect, target) != PROMOTION_PAIR` is case-sensitive on raw dialect strings (`"Trino"` / `"DuckDB"` bypass the `DATE +/- INTERVAL` hazard).
- **Verifier/Metadata secondary items:**
  - `verifyExpression(sql)` across 7 verifiers (ClickHouse, DuckDB x3, ShardingSphere, Postgres, chDB) wraps input as `"SELECT $sql"`, falsely accepting clauses (`1 FROM t`, `1, 2`, `1 UNION SELECT 2`) and (in DuckDB) multi-statement scripts (`1; SELECT 2`).
  - `DuckdbVerifier.kt:41-58, 83-92`: never retires a broken `lazyConnection` and maps prepare connection errors to `Unverified` instead of `Unavailable`.
  - `ParseOnlyClickhouseVerifier.kt:343, 403-414`: `hasInlineData` flips `query = true` on unquoted tables named `select`/`with`, and `POSITION` lazy `(.*?)` can terminate early when a token contains `): `.
  - `SemanticCoverage.kt:45-68`: `"spice"` is missing from `engineClass` (misclassified as `REAL_ENGINE`).
  - `FunctionCatalog.kt:206-211`: `isTableFunction` depends on input list ordering if a scalar def follows a TVF def.
  - `DialectMetadata.kt:38-52, 146-151`: `MetadataSnapshot.type` inherits function case-sensitivity policy; `parseVersion` marks `-release` / `-<sha>` suffixes (e.g., Doris `4.1.5-release`, StarRocks `4.1.4-4a9848e`) as prereleases.
- **IntelliJ secondary items:**
  - `DatafusionFamilyParser.kt:46-53, 84-94`: catches only `ParseError` (letting `TokenError`/`UnsupportedError` crash PSI building) and runs `datafusionCallSite` per Spice function argument ($O(N^2)$).
  - `HostSqlLayout.kt:88-91, 122`: does not guard `-1` from `LiteralTextEscaper.getOffsetInHost` before constructing `TextRange`.
  - `NativeErrorAnnotator.kt:334-339`: concurrent highlighting across two editors sharing one data source drops verification on the second editor without rescheduling.
  - `DasRelationFacts.kt:53`: `built.keys.retainAll(...)` uses only the current project's data sources, evicting other open projects' cached facts.
  - `AutoIntrospect.kt:374-390, 419-428, 487-496, 547`: rollback on project close hits `AlreadyDisposedException` without checking `project.isDisposed`; `refreshChanged` omits `readAction`; `Worker.offer` returns `true` on a cancelled scope.
  - `LiveHarvest.kt:136-140`: completes `result` before `finished`, causing `stop()` to interrupt pooled threads on normal completion.
  - `PlatformTests.kt:126-144`: downloads JetBrains `test-framework*` JARs without checksum verification.

---

## Suggested Order of Work

1. **Immediate (regressions, crashes, security):**
   - `RN-03` (`StreamingCancel.kt:206`: remove `!engine.isDisposed` from `awaitHandled`)
   - `RN-02` (`HostSql.kt:214, 229`: do not call `dropPsiCaches()` inside `runReadAction`)
   - `RN-01` (`PostgresVerifier.kt`: block/sandbox `COPY ... PROGRAM` / file I/O before rolled-back execution, plus `RN-22` fixes)
   - `RN-06` (`DatafusionTypes.kt:12`: exclude `\\` in `ARROW_FIELD`)
   - `RN-14` (`EditorPolicies.kt:54`: stop swallowing PCE/`Error` inside `CachedValuesManager`)
   - `RN-05` (`CatalogSearchPath.kt:96`: handle backslash escaping and reject NUL/control characters)
2. **Next (core correctness & editor reliability):**
   - `RN-07` (`PipeDesugar.kt`: `.copy()` in `applyAggregateGroupOrderBy`, subquery boundary, `PipeSet` quoting, `PipeJoin` ordering)
   - `RN-08` (`ScopeAnalysis.kt`: pass recovered text to `lowerPipes`)
   - `RN-10` (`Dialect.kt`, `SqlFragment.kt`, `SourcePreserving.kt`: canonicalize `sourceDialect`)
   - `RN-04` (`MaskingSqlLexer.kt`: `bufferEnd` bounds + `starts` reset; `CoreStatements.kt` snapshot)
   - `RN-15` & `RN-16` (`LiveCatalogService.kt` ticket inside debouncer + project lifecycle; `DataSourceVerification.kt` key by `(LocalDataSource, Project)`)
   - `RN-09`, `RN-11`, `RN-12`, `RN-13` (`MappingSchema`, `Serde`, `AnnotateNullability`, `expandStarModifiers`)
3. **Soon (verifiers, EDT responsiveness & metadata headroom):**
   - `RN-19`, `RN-20`, `RN-21`, `RN-23` (synchronized cancel/create/close, Doris `errorAt`, DuckDB JSON budget, ClickHouse oracle classification)
   - `RN-17` & `RN-18` (off-EDT Pipe validation, dynamic unload cleanup)
   - `RN-24` & `RN-25` (weight-based metadata chunking + lazy per-dialect/version initialization before the next Spice/ClickHouse capture hits the 64 KB JVM bytecode ceiling)
