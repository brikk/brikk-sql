# December 15 Follow-Up Verification & Action Plan

- **Baseline:** `main` at `90ede662` (post-`1.0.2` release `47c7f161`).
- **Status:** **Verification and planning only.** No production fixes or repository builds were performed during verification.
- **Method:** Source inspection, bytecode inspection (`intellij-sql-api.jar`, cached verifier and metadata jars), and standalone OpenJDK `25.0.5.1` reproduction probes against prebuilt `brikk-sql-jvm.jar` and `brikk-sql-metadata-jvm.jar`.
- **Verdict key:** `confirmed` (reproduced or proven by code/bytecode), `partial` (partly confirmed with material scope nuance or unconfirmed subclaim), `refuted-or-design` (disproven on `main` or accepted architectural tradeoff), `needs-fixture` (requires live engine, multi-plugin unload, or platform fixture).

---

## 1. Per-Item Verification Matrix

### 1.1 Core Optimizer, Schema & Serde (RN-09, RN-11, RN-12, RN-13)

| ID | Claim | Verdict | Minimal Repro & Actual Outcome |
| --- | --- | --- | --- |
| **RN-09.1** | Unsynchronized `MappingSchema` read-path caches | `confirmed` | 8 reader threads calling `hasColumn`/`getColumnType` corrupted `normalizedNameCache` on attempt 1 (`size=15581`, 16,140 iterated vs 16,202 expected; 62 lost entries). |
| **RN-09.2** | Uncopied mutable `DataType` AST nodes | `confirmed` | `getColumnType("t","a") === getColumnType("t","a")`; second `STRUCT(t.a AS y)` overwrites first `colDef.kind.parent` and cached `dtA.parent`; `MAP_FROM_ARRAYS(ARRAY(t.v), ARRAY(t.v))` aliases `expressionsArg[0] === [1]` (`key.index == 1`); `TO_MAP(STRUCT(...))` reparents `structType.colDef.kind`. |
| **RN-11.1** | `Serde.dump()` crashes on BigQuery `meta["query_type"]` | `confirmed` | `Serde.dump(annotateTypes(BIGQUERY.parseOne("SELECT 1 AS a")))` throws `IllegalStateException: Unsupported scalar ... DataType` (upstream Python `json.dumps` also raises `TypeError`; 83 skipped corpus cases). |
| **RN-11.2** | `Serde.dump()` crashes on `meta["dot_parts"]` (`List<String>`) | `confirmed` | Throws `IllegalStateException` (`ArrayList`/`SingletonList`) after `normalizeIdentifiers(storeOriginalColumnIdentifiers=true)`, `qualify` + `annotateTypes` on `STRUCT` dot access (`AnnotateTypes.kt:865` only pops `dot_parts` for `JSON`), and unexpanded `Star.rename`. Upstream Python serializes `list[str]` cleanly. |
| **RN-12.1** | `AnnotateNullability` cross-schema & slot/table collisions | `confirmed` | `db1.users(true)`+`db2.users(false)`: `SELECT id FROM db2.users` returns `true` (expected `false`); same for `cat2.db.users`, PG `"Users"`, ambiguous `users`, and `events()` colliding with `public.events` or depth-1 `events`. |
| **RN-12.2** | `NullSafeEQ`/`NullSafeNEQ` wrongly marked nullable | `confirmed` | PG `a IS [NOT] DISTINCT FROM b` and MySQL/Doris `a <=> b` return `nullable=true` (`Shape.compare` reports false `HAS_LESS`; `RelationScope.analyze` returns `NULLABLE`). `SELECT NULL IS NOT DISTINCT FROM NULL` returns `true`. |
| **RN-12.3** | Broad `catch (_: Exception)` around `traverseScope` | `partial` | Broken `CTE(this=null)` + `LEFT JOIN b` throws NPE in `traverseScope`, swallowed at `AnnotateNullability.kt:103`, silently dropping `LEFT JOIN` nullability (`b.x -> false`). However, `traverseScope` has no `checkCanceled` hook today, so PCE cannot fire inside it yet. |
| **RN-13** | `expandStarModifiers` silently drops unknown `SET`/`REPLACE` | `confirmed` | Silent drop on Doris `FROM t \|> EXTEND 1 AS x \|> DROP x \|> SET x = 2`, CTE/sibling alias shadowing, PG quoted `"ID"`, two-star `t.* REPLACE (2 AS b), u.*`, and resolved+unresolved mix. **Bonus inverse defect:** valid `SELECT * REPLACE (2 AS id) RENAME (id AS renamed_id) FROM t` throws `ShapeError`. |

### 1.2 Core Secondary, Ergo §1–§4 & Newly Found Residuals

| ID | Claim | Verdict | Minimal Repro & Actual Outcome |
| --- | --- | --- | --- |
| **RN-27.C1a** | `DatafusionFunctionDiagnostics` / `DatafusionCallSite` alias & case | `confirmed` | `"DataFusion"`, `"DATAFUSION"`, `"arrow-datafusion"`, `" datafusion "` return `[]` instead of diagnostics; `datafusionCallSite(..., "Spice")` returns `null` (vs `DATASET` for `"spice"`). |
| **RN-27.C1b** | `DatafusionFunctionDiagnostics` `ORDER BY` arity miscount | `confirmed` | `stddev(x ORDER BY a, b)` emits `expects 1 arguments; found 2`; `corr(x, y ORDER BY a, b)` emits `expects 2 arguments; found 3`. |
| **RN-27.C1c** | `DatafusionFunctionDiagnostics` $O(N^2)$ & missing `checkCanceled` | `confirmed` | Warmed `N` calls `stddev(1)` vs `unknown_udf(1)`: `N=200`: 18.3 vs 5.7 ms (3.2x); `N=1600`: 321.9 vs 14.3 ms (22.6x); `N=3200`: 1078.9 vs 20.3 ms (53.2x). `DatafusionFunctionDiagnostics` fails to forward `checkCanceled` to `datafusionCallSite` (which already honors the callback). |
| **RN-27.C2a** | ClickHouse qualified UDF missing `Dot` guard | `confirmed` | `my_db.divideExact(1, 0)` types `UInt8` + emits `DIVISION_BY_ZERO(153)`; `my_db.arrayMap`/`mapApply` emit `ARRAY_INPUT_TYPE`/`MAP_INPUT_TYPE`; inside `arrayMap`, `scalarCall` types `my_db.lower('a')` as `String` and bypasses `multiply`'s guard (`my_db.multiply(1, 2)` -> `UInt16`). |
| **RN-27.C2b** | ClickHouse composition recomputation $O(S \cdot N)$ | `confirmed` | `annotateClickhouseSemanticTypes` on $S$ CTEs: `S=10` 5.1 ms (1,635 cancels) -> `S=80` 34.0 ms (68,835) -> `S=160` 113.4 ms (256,418) vs single-pass 2.7 ms (1,945) at `S=80`. Nested subqueries also scale $O(D^2)$. |
| **RN-27.C3** | `ScopeEvaluator` `* REPLACE` case folding | `confirmed` | On PG/DataFusion, `t(a,b)` with `* REPLACE (1::TEXT AS A)` or `\|> SET A = 'hi'` leaves `a` unchanged; on `t(a, "A", b)` replaces `"A"` instead of `a`, producing duplicate `a`. |
| **RN-27.C4** | `DdlCatalog` vs `catalogTableParts` quoting | `partial` | `[dbo].[orders]` is **refuted** for built-in dialects (none emit `[...]`). **Confirmed** for BigQuery `` `a\`b` `` (throws `ShapeError`), BigQuery/ClickHouse `a\\b` (silently misses lookup -> `UNKNOWN`), and dotted `defaultSchema = "my.schema"` (split into 3 parts). |
| **RN-27.C5a** | `SourcePreserving` $O(N^2)$ token scans & tree walks | `confirmed` | `parseParameterOccurrences` `N=250..4000`: 10.5 -> 82.1 ms; nested `SELECT` wrapping pipe `D=10..80`: 6.8 -> 49.7 ms; binary chain `N=100..800`: 10.9 -> 57.2 ms. |
| **RN-27.C5b** | `SourcePreserving` braced params `${name}` | `confirmed` | `spark`/`spark2`/`hive` `SELECT ${name}` & `${hiveconf:name}` throw `UnsupportedError: Cannot prove the identifier interval...` (`{name:Int32}` and `{name}` already pass). |
| **RN-27.C6** | `Certify` dialect case/whitespace/alias handling | `confirmed` | `Trino->DuckDB` returns `[]` for `DATE + INTERVAL` (vs `REFUSAL` for `trino->duckdb`); `trino->' duckdb '` bypasses `lower(x)` hazard; `arrow-datafusion->duckdb` and `postgresql->postgres` falsely emit `SEMANTIC_COVERAGE_UNKNOWN`. |
| **Ergo §4** | `SELECT * FROM mystery GROUP BY 1` throws `IllegalStateException` | `confirmed` *(+ design)* | Confirmed across all tested dialects (`qualifyColumns`, `outputShape`, `contract` hit `check(select is Alias)` at `QualifyColumns.kt:844`). Converting to `OptimizeError` vs leaving unexpanded is a design choice. |
| **Ergo §1–2** | Implicit AST provenance & breaking `transpile(): String` | `refuted-or-design` | Accepted design tradeoffs; `SqlFragment.transpileTo`/`toExecutable`/`certify`/`transpileStrict` already ship diagnostic/strict channels. (Revealed residual **RES-1** + README drift.) |
| **Ergo §3** | Broad deep-tree overflow in `copy`/`transform`/`Serde`/optimizer | `refuted-or-design` | `copy`, `transform`, `equals`, `hashCode`, `toString`, `Serde`, `AnnotateTypes`, `AnnotateNullability`, `ScopeEvaluator`, `PipeDesugar` all pass 20,000-deep `Add`/`Paren`/`Cast(ARRAY)` on `-Xss512k`. (Revealed residuals **RES-2/3/4**.) |
| **RES-1** *(new)* | Blank `sourceDialect` (`""`/`"   "`) fires cross-dialect rewrites | `confirmed` | `CLICKHOUSE.generate(ast, sourceDialect="")` rewrites `lower`->`lowerUTF8` (disagreeing with `transpile(read="", write="clickhouse")`); Doris `QUALIFY` throws `UnsupportedError`; DuckDB `SECURE VIEW` emits warning ending `"from "`. |
| **RES-2** *(new)* | `Generator.binary` overflows on alternating `Add`/`Sub`, `Mul`/`Div` | `confirmed` | Homogeneous 20k `Add` passes; alternating `Mul`/`Div` hits `StackOverflowError` at `n=500` on `-Xss512k` (`n=1000` default); `Add`/`Sub` overflows at `n=1000` on both `-Xss512k` and default stack. |
| **RES-3** *(new)* | `Lineage.toNode` flat CTE chain & cyclic `expand` overflow | `confirmed` | `parseOne`/`qualify`/`buildScope` pass 2,000 flat CTEs; `lineage()` throws `StackOverflowError` at `n=500` (`-Xss512k`) / `n=1000` (default). `expand` / `lineage` with `a->a` or `a->b->a` throws `StackOverflowError`. |
| **RES-4** *(new)* | `SourcePreserving.patchNativeParent` deep `compare` overflow | `confirmed` | Reachable via `SqlFragment("SELECT (FROM t \|> SELECT 1)" + " + 1".repeat(N), "postgres").toSourcePreservingExecutable("postgres")`: overflows at `N=1000` (`-Xss512k`) and `N=5000` (default). |

### 1.3 Metadata & Generators (RN-24, RN-25, RN-27 Metadata)

| ID | Claim | Verdict | Minimal Repro & Actual Outcome |
| --- | --- | --- | --- |
| **RN-24.1** | `spiceEvidence18()` near 65,535 B JVM method limit | `confirmed` | Measured **44,807 B (68.4%)** in `brikk-sql-metadata-jvm.jar`; `make_interval` (256 samples) alone is **38,971 B (59.5%)**. (`StarRocks` `chunk10`/`chunk13` are 22,659 B.) |
| **RN-24.2** | Unchunked `<clinit>`s grow linearly | `confirmed` | ClickHouse `<clinit>` **14,663 B (22.4%, +6.0–6.7 KB/release)**; Trino↔DuckDB Hazards **14,382 B (21.9%)**; DorisProperties **13,922 B (21.2%)**. Constant pools are safe (max 8.7%). |
| **RN-25** | Eager `<clinit>` cascades across metadata catalogs | `confirmed` *(optional)* | Full module retained heap is **6.4 MiB** (6,581 KB, 115 ms). Cold single entry points: DuckDB **2,387 KB** / 17.5 MB alloc / 83 ms (1,128 KB raw dumps + 1,074 KB snapshots); ClickHouse **1,086 KB** across 3 versions (5,191 defs vs ~340 KB for 26.10); `HazardRegistry` **703 KB** (loads all 7 classes, 514 KB bytecode, vs 156 KB for 1 pair); Spice **502 KB** (~350 KB evidence); Keywords **306 KB** (incl. dead `TRINO_483_KEYWORDS`). |
| **RN-27.M1** | `SemanticCoverage` missing `"spice"` | `confirmed` | `coverage("duckdb", "spice")` returns `UNRESEARCHED` -> hard `Severity.REFUSAL` in `Certify.kt:255` (vs `NOT_APPLICABLE` for `"datafusion"`). |
| **RN-27.M2** | `FunctionCatalog.isTableFunction` depends on list order | `confirmed` | `FunctionCatalog(listOf(tvf, scalar)).isTableFunction("foo")` returns `false`; 19 bundled dual-kind TVFs only work by generator sort order. |
| **RN-27.M3a** | `MetadataSnapshot.type` inherits function case policy | `partial` | Dialect default fallback is explicit **design**; however `functions.nameKey(...)` leaks per-function `caseInsensitiveNames` onto `TypeDef(..., caseInsensitive=null)` (0 bundled failures today; confirmed synthetically). |
| **RN-27.M3b** | `parseVersion` flags `-release`/`-<sha>` as prereleases | `confirmed` | `forServerVersion(...).exact == false` on Doris `4.1.5-release`, StarRocks `4.1.4-4a9848e`, ClickHouse `26.10.2.103-stable`/`-lts` (`.exact` gates IDE pipe lowering and inspection severity). |

### 1.4 Verifiers & Oracle (RN-19, RN-20, RN-21, RN-23, RN-27 Verifiers)

| ID | Claim | Verdict | Minimal Repro & Actual Outcome |
| --- | --- | --- | --- |
| **RN-19a** | Lost-cancellation race in ClickHouse & DuckDB `Jdbc*QueryConnection` | `confirmed` | Uninterruptible `createStatement()` while `checkCanceled` trips: both report `callerEx=CancellationException, enteredExecuteQueryUncanceled=true, stmtCancelCount=0`. DuckDB 2.0 `cancel()` also no-ops before `execute()` locks `stmtRefLock`. |
| **RN-19b** | Unsynchronized `cancel()` vs `close()` on drivers | `partial` | Unsynchronized in both `Jdbc*QueryConnection`s and `clickhouse-jdbc-0.9.8` `ClickHouseStatementImpl`; however `duckdb_jdbc-2.0.0.0` `DuckDBPreparedStatement.cancel()` acquires `connRefLock` and catches NPE (older/other drivers still exposed). |
| **RN-19c** | `ParseOnlyClickhouseVerifier.verify()` omits entry `checkCanceled()` | `confirmed` | Pre-canceled probe returns `Accepted (connects=1)` on fast SQL and `Unverified` on oversized SQL (DuckDB control throws `CancellationException`, `connects=0`). |
| **RN-20a** | `DorisVerifier.errorAt` matches user SQL before `(line, pos)` | `confirmed` | `verify("SELECT * FROM 'line 99999999999, pos 0'")` (and `verifyExpression`/`verifyScript` equivalents) throw raw `NumberFormatException`; `SELECT 1\nFROM 'line 1, pos 0'` misreports `(line=1, col=1, off=0)` instead of `(2, 5)`. |
| **RN-20b** | `DorisVerifier.verifyScript` drops position on synthetic missing tokens | `partial` | Live missing-token SQL probes pass real tokens (`startIndex >= 0`); direct `tokenError` probe with `CommonToken(..., -1, -1)` drops `line`/`charPositionInLine` to all-`null`. |
| **RN-20c** | `DorisVerifier.loadFromJar` caches `Class<*>` before `<clinit>` & leaks loader | `confirmed` | Broken jar `<clinit>` throws `ExceptionInInitializerError` yet caches class in `JAR_CLASSES` on unclosed `URLClassLoader`; replacing jar at same path fails permanently with `NoClassDefFoundError`. |
| **RN-21** | `ConnectionDuckdbVerifier` 256-depth / 8 MB JSON budget false `Unavailable` | `confirmed` | On real `duckdb_jdbc-2.0.0.0`: 85 flat `1 + 1 + ...` additions (344 chars, depth 259) and 60,000-item `IN` list (8.7 MB) return `Unavailable("...invalid parser response")` while `ParseOnlyDuckdbVerifier` returns `Accepted`. Server-side projection yields 31 B / depth 2 on both DuckDB 1.5.4 & 2.0.0. |
| **RN-23a** | `ClickhouseVerifier` `"Syntax error"` substring & `"Code: 62"` prefix | `confirmed` *(classifier)* / `needs-fixture` *(live `EXPLAIN AST`)* | `classifyClickhouseFailure` returns `Rejected` on `Code: 60` (`UNKNOWN_TABLE`) / `Code: 115` (`UNKNOWN_SETTING`) containing `"Syntax error"`, and on `Code: 620` (`Cannot compile code.`). |
| **RN-23b** | `ClickhouseVerifier` classifies limit & internal errors as `Accepted` | `confirmed` | Returns `Accepted` for codes `167`, `168`, `306`, `159`, `241`, `718`, `49` (`LOGICAL_ERROR`), and `Rejected` for `Code: 62 Max query size exceeded`. |
| **RN-23c** | `ClickhouseVerifier` `"EXPLAIN AST $sql"` lacks single-statement check | `confirmed` *(code gap)* / `needs-fixture` *(live `libchdb`)* | `ClickhouseVerifier.kt:43` passes `"EXPLAIN AST $sql"` straight to `chdb_query` without statement-count validation or NUL guard. |
| **RN-27.V1** | `verifyExpression` wraps as `"SELECT $sql"` across 7 verifiers | `confirmed` | Unlike `TrinoVerifier`/`DorisVerifier` (`Rejected` on all 6), DuckDB (x3) and ShardingSphere accept `1 FROM t`, `1, 2`, `1 UNION SELECT 2`, `1 AS a` (plus `1; SELECT 2` on DuckDB/SS-MySQL/Hive). Naive `SELECT ($sql)` still accepts `1, 2`, `SELECT 1`, and `1) FROM t --`. |
| **RN-27.V2** | `DuckdbVerifier` never retires broken `lazyConnection` & misclassifies prepare | `confirmed` | After connection breaks, calls 2 & 3 stay `Unavailable` with `totalOpens=1`; `prepareStatement` throwing `Connection was closed` returns `Unverified` instead of `Unavailable`. |
| **RN-27.V3** | `ParseOnlyClickhouseVerifier` `hasInlineData` & `POSITION` truncation | `confirmed` | `hasInlineData` returns `false` on `INSERT INTO select/with VALUES (1)` (and qualified / `FORMAT TSV` / `EXPLAIN`). `syntaxError` on `'foo): bar'` truncates span to `'foo` and drops `Expected one of...`. |

### 1.5 IntelliJ Catalog & IDE Support (RN-15, RN-16, RN-17, RN-18, RN-27 IDE/Catalog)

| ID | Claim | Verdict | Minimal Repro & Actual Outcome |
| --- | --- | --- | --- |
| **RN-15.1a/b** | `LiveCatalogService` pre-acquired ticket drops coalesced refresh & `notify=true` | `confirmed` | `inventoryChanged` mints `ticket1` before `debouncer.submit`; intervening harvest sets `sharedAccepted=2`; subsequent `notify=true` is dropped by `putIfAbsent`; timer fires with `ticket1(1 <= 2)` -> `Superseded`, silently dropping fresh catalog and notification. |
| **RN-15.2a/b/c** | App-scope leaks, missing `project.isDisposed`, `session` disposal hang | `confirmed` | No `ProjectCloseListener` cancellation; `DatabaseConnectionManager.build(disposedProject, ...)` throws `AlreadyDisposedException` (re-thrown); `Disposer.dispose(session)` empties `SimpleRequestBroker.myProducers` so `processRequest` returns without settling `request.promise`, hanging `result.await()` forever. |
| **RN-16.1/2** | `DataSourceVerification` single-project key & 32-bit login hash | `confirmed` | Global `LocalDataSource` is identity-shared across projects; closing Project A breaks Project B permanently (`WeakReference(projectA)` disposed). `Objects.hash` collides `"Aa"`/`"BB"` (2112), reusing stale validator. |
| **RN-17a/b** | `PipeDialect.lower` / `execute` run validators synchronously on EDT | `confirmed` | **Live peer hit:** `DuckdbPipeDialect` (`Submission`) opens in-memory DuckDB JDBC/JNI + `json_serialize_sql` on EDT; `DorisPipeDialect` loads JAR + runs ANTLR on EDT; `TranslatingScriptModel` lowers & validates parameterless statements twice on EDT. *(Nuance: no peer wires remote JDBC `DataSourceVerification` into `PipeDialect.validator` today.)* |
| **RN-17c** | `TextExplainInterceptor.perform` parses full doc on EDT | `confirmed` *(perf suspicion)* | `TextExplain.kt:303-312` runs uncancellable full-doc `SqlScriptSnapshot.parse` on EDT before handing off to `scope` (CPU-only suspicion; Trino & Doris). |
| **RN-18a** | `CooperativeAction` / `CooperativeExecute` pin unloaded wrappers | `confirmed` *(worse)* | Immutable `previous`; `detach()` neither clears `interceptor` nor unlinks outer peer; unloading peer B later calls `replaceAction(id, action.delegate)`, **re-installing A's detached wrapper** into `ActionManager`. |
| **RN-18b/c** | `NativeErrorAnnotator` & `HostSqlChannel` pin plugin state on host PSI | `confirmed` | Both attach plugin-class objects (`Outcome`, `HostSqlState`, `CachedClaim`) to foreign `KtFile` / `KtStringTemplateExpression` / `.bsql` `UserData` with no unload cleanup across ClickHouse/Trino/Doris/DuckDB. |
| **RN-18d** | `RelationAnalysis` pins plugin state on host PSI | `partial` | Line 102 rejects `file.language != profile.language`, so `.kt` host files are unaffected today; still strongly pins `RelationAnalysis` + `PipeText` on SQL/injected `PsiFile`s without soft-ref/unload eviction. |
| **RN-18e** | Two-plugin dynamic unload in both orders | `needs-fixture` | All 6 `plugin.xml`s omit `require-restart="true"`, but dialect plugins also register `SqlLanguageDialect`/`Dbms` singletons; full unloadability requires a real two-plugin fixture. |
| **RN-27.I1** | `DasRelationFacts` cross-project eviction & revision thrashing | `confirmed` | `built.keys.retainAll(DbPsiFacade(projectB).dataSources)` evicts Project A's entries and bumps `revision` on every alternating call, invalidating `RelationAnalysis`; `DbDataSourceImpl.getModificationTracker()` is per-project. |
| **RN-27.I2a/b/c** | `DatafusionFamilyParser`: `TokenError` crash, `UnsupportedError`, $O(N^2)$ Spice | `confirmed` (a, c) / `refuted-or-design` (b) | `SELECT /*+ 'unclosed */ 1` throws uncaught `TokenError` from `Parser.parseHint()` -> PSI crash. `UnsupportedError` is **refuted** (no `*Parser` throws it). `parseFunctionArgument` re-tokenizes statement prefix per Spice arg ($O(N^2)$). |
| **RN-27.I3** | `HostSqlLayout` unguarded `-1` from `LiteralTextEscaper` | `confirmed` | `decode()` return ignored; `SqlStringLiteralEscaper.getOffsetInHost` returns `-1` -> `TextRange(start, end)` / `hostRange` throws `IllegalArgumentException`. |
| **RN-27.I4** | `NativeErrorAnnotator` drops verification on concurrent editor | `confirmed` | All 4 native-verifying peers share one `NativeSqlValidator` across editors; `!running.add(validator)` returns non-final `NoVerdict` without rescheduling Editor 2 on completion. |
| **RN-27.I5a/b/c/d** | `AutoIntrospect` disposal throw, `refreshChanged` readAction, `Worker.offer`, `modelOf` | `confirmed` (a, c) / `partial` (b, d) | `getProjectStorage(disposed)` throws `AlreadyDisposedException` (extends PCE), aborting rollback; `Worker.offer` on cancelled scope marks engine `Failed` yet returns `true` (setting `rootsListed=true`). `refreshChanged` lacks `readAction` (doesn't assert on 261); line 547 skips `modelOf(...)`. |
| **RN-27.I6** | `LiveHarvest` completes `result` before `finished` | `confirmed` | Caller's `finally { running.stop() }` races ahead of `finished.complete(Unit)`, invoking `rows.cancel()` + `task.cancel(true)` on a normal completion and interrupting `AppExecutorUtil` workers. |
| **RN-27.I7** | `PlatformTests` downloads `test-framework*` JARs without checksum | `confirmed` | `PlatformTests.kt:126-144` (also called by `PrepareApi.kt:52`) checks only HTTP 200 and non-empty zip (skipping checks on cache hit), unlike `PrepareApi.kt:80-95` SHA-256 verification. |

---

## 2. Newly Found Residuals & Documentation Drift

Independent probes uncovered four strategic residuals (RES-1..4), five bonus defects inside audited items, and two concrete documentation drifts:

1. **RES-1 — Blank `sourceDialect` (`""`/`"   "`) mismatch (`Dialect.kt:558-562`, `Generator.kt:89-90`, `DuckdbExecutableGuards.kt:119`):** `canonicalizeSourceDialect("")` returns `""`, so `isCrossDialectFrom(...)` evaluates `true` in `Dialect.generate`, firing ClickHouse UTF-8 rewrites, Doris `QUALIFY` refusal, and DuckDB `SECURE VIEW` warnings (`"...from "`), while `transpile(read="", ...)` maps blank to `null` (`false`).
2. **RES-2 — `Generator.binary` alternating operator overflow (`Generator.kt:957-984`):** `Parser.parseTerm`/`parseFactor` iterate flat chains cleanly, but `Generator.binary` only flattens exact-same `node::class`. Alternating `Add`/`Sub` or `Mul`/`Div` throws `StackOverflowError` by `n=500–1000` (even on default JVM stack).
3. **RES-3 — `Lineage.toNode` & cyclic `Lineage.expand` (`Lineage.kt:257-284, 304-650`):** Flat CTE chains overflow `toNode` at `n=500` (`-Xss512k`) / `n=1000` (default); cyclic `sources` (`a->a`, `a->b->a`) overflow `expand` instead of throwing `SqlglotError`.
4. **RES-4 — `SourcePreserving.patchNativeParent` deep `compare` (`SourcePreserving.kt:212-231`):** Intermediate binary spine nodes have `syntaxOrigin == null`, driving recursive `compare` to `StackOverflowError` via `SqlFragment.toSourcePreservingExecutable` at `n=1000` (`-Xss512k`).
5. **Bonus defects inside verified items:** `expandStarModifiers` falsely rejects valid `SELECT * REPLACE (2 AS id) RENAME (id AS renamed_id) FROM t` (RN-13); `ClickhouseVerifier` `"Code: 62"` matches `Code: 620..629` (RN-23a); `CooperativeAction` peer B unload re-installs A's detached wrapper (RN-18a); ClickHouse `scalarCall` bypasses `multiply`'s `Dot` guard inside `arrayMap` (RN-27.C2a); `Certify` misses untrimmed whitespace and aliases (`arrow-datafusion`, `postgresql`) (RN-27.C6).
6. **Documentation drift:**
   - `brikk-sql/README.md:21-41`: quick-start still promotes `ast.sql(dialect="duckdb")` / `transpile(...)` without root `README.md:67-99` warnings on `sourceDialect = null` and discarded `unsupportedMessages`.
   - `brikk-sql/README.md:197-198`: claims `54-case` lineage parity; actual `lineage-corpus/base.json` has **57** cases, **1** ledgered intentional divergence (`known-failures.json`), and **43** skipped entries.
   - `docs/corpus-coverage.md:57, 63-90`: claims empty `qualify-corpus/known-failures.json` (actual `v30.29.0`: **22** qualify, **1** lineage) and stale `v30.18.0` Base deferral counts vs live `brikk-sql/testResources/corpus-policy.json`: non-pipe identities **59** (doc 40), `base.json` transpile entries **298** (doc 282), supported directions **1,498** (doc 1,479), excluded directions **788** (doc 766), `base.json` `skipped_dynamic` **47** (doc 38), all-32 `skipped_dynamic` **405** (doc 249), `named_identity_deferral` **2,657** (doc 2,265).

---

## 3. Refuted Claims, Design Tradeoffs & Accepted Long-Term Work

### Refuted on `main` (`90ede662`)
- **`DatafusionFamilyParser` `UnsupportedError` crash (RN-27.I2b):** No `*Parser` throws `UnsupportedError` (only generators and `shape`). Catching `BrikkSqlError` still hardens future parser changes.
- **`DdlCatalog` `[dbo].[orders]` bracket quoting (RN-27.C4):** No built-in dialect emits `[...]` identifiers (all 15 use `"` or `` ` ``); only hand-crafted `ShapeCatalog` keys hit the raw split.
- **Remote `DataSourceVerification` inside `PipeDialect.validator` (RN-17a nuance):** No peer plugin wires remote JDBC into `PipeDialect.validator` today (`ClickHousePipeDialect.validator == null`). RN-17 remains confirmed via live `DuckdbPipeDialect` JNI/JDBC and `DorisPipeDialect` JAR+ANTLR on EDT.
- **Broad deep-tree overflow across `copy`/`transform`/`Serde`/optimizer (Ergo §3):** All core tree utilities and iterative passes pass 20,000-deep `Add`/`Paren`/`Cast(ARRAY)` on `-Xss512k`. (Only a synthetic, non-SQL `typeSlot`-of-`typeSlot` chain recurses in `Expression.copy`.)

### Partial / Context-Bounded Claims
- **`AnnotateNullability` PCE swallowing (RN-12.3):** `traverseScope` currently has no `checkCanceled` hook, so PCE cannot fire inside it today; narrowing to `OptimizeError` still fixes NPE swallowing and future-proofs cancellation.
- **`DuckDB 2.0.0.0` `cancel()` vs `close()` (RN-19b):** `duckdb_jdbc-2.0.0.0` locks `connRefLock` and catches NPE internally; locking in `Jdbc*QueryConnection` still protects `clickhouse-jdbc` and older/custom drivers.
- **`DorisVerifier` synthetic missing token (RN-20b):** Live ANTLR 4.13.2 missing-token paths pass real tokens (`startIndex >= 0`); fallback protects custom/synthetic `startIndex == -1` tokens.
- **`RelationAnalysis` host-PSI retention (RN-18d):** Language guard prevents attaching to `.kt` files today, though SQL/injected `PsiFile`s still retain plugin state without soft/unload cleanup.
- **`AutoIntrospect.refreshChanged` & `modelOf` (RN-27.I5b/d):** Does not assert on IntelliJ 261 today (`DbPsiFacadeImpl` omits `assertReadAccessAllowed`); worth aligning for contract consistency.
- **`MetadataSnapshot.type` dialect fallback (RN-27.M3a):** Inheriting dialect default `functions.caseSensitive` when `TypeDef.caseInsensitive == null` is explicit design; only the `caseInsensitiveNames` leak is a latent bug (0 bundled failures).

### Accepted Design Tradeoffs & Long-Term Tracking (Not Bugs)
- **AST provenance (Ergo §1):** Keeping `Expression` provenance-free preserves SQLGlot serde parity; `SqlFragment` + canonicalized `sourceDialect` is the right boundary.
- **`transpile(): String` preview API (Ergo §2):** Preserving `1.0.x` ABI/source contracts is intentional; diagnostic and strict workflows belong on `SqlFragment.transpileTo`/`toExecutable`/`certify`/`transpileStrict`.
- **Hand-maintained `Parser.kt` / `Generator.kt` / `dialects/*.kt` (~47.5k LOC):** Kept parallel to upstream SQLGlot for exact-ID refresh auditing (`tools/review_sqlglot_refresh.py` should merely parameterize `BASE`/`target` before the next catch-up).
- **Deferred SQLGlot corpus gates:** All 2,657 named identities and 1,498 base transpile directions are explicitly pinned and CI-gated by `corpus-policy.json` + `CorpusCoverageTest`.
- **JVM-only `brikk-sql/src` (future KMP):** Intentional while `platforms: [jvm]`. Four JVM-only couplings to track for future KMP restoration: `IdentityHashMap` (`ScopeEvaluator`, `SqlFragment`, `AnnotateNullability`), `System.identityHashCode` (`Scope.kt:69` `IdentityKey`), `BigDecimal`/`BigInteger` (`BigqueryGenerator`, `HiveParser`), and `Map.putIfAbsent` (`ClickhouseCompositionValidation`). `brikk-sql-metadata/src` has zero JVM-only imports.

---

## 4. Fixture & Live-Environment Gaps

1. **Live `chDB` (`libchdb`) fixture (RN-23a/c, RN-27.V1):** Without loading native `libchdb` (currently 1 optional assumption abort in `ClickhouseVerifierTest`), the following remain `needs-fixture`: exact `EXPLAIN AST` behavior on multi-statement `SELECT 1; SELECT 2`, whether `EXPLAIN AST SELECT 1 SETTINGS "Syntax error" = 1` echoes `"Syntax error"`, and whether `formatQuery(unhex(...))` is available in the pinned `libchdb` binary.
2. **Real two-plugin dynamic unload fixture (RN-18e):** Unit tests can verify `CooperativeAction` unlinking and removal of host-PSI `UserData` leaks, but proving full dynamic unloadability in both orders (A then B, B then A) across plugins that also register `SqlLanguageDialect`/`Dbms` singletons requires a real two-plugin `DynamicPlugins.unloadPlugin` test fixture.
3. **IntelliJ multi-project, EDT & large-statement platform fixtures (RN-15, RN-16, RN-17, RN-27.I1/I2c):** Existing platform suites are single-project for `LiveCatalogService`, `DataSourceVerification`, and `DasRelationFacts`, do not assert `!isDispatchThread` inside `PipeDialect` validators or `TextExplainInterceptor`, and test `DatafusionFamilyParser` only on 400 small statements (leaving real-world wall-clock impact of Spice $O(N^2)$ unmeasured on a large single-statement fixture).

---

## 5. Public ABI, Wire & Contract Constraints

Per `AGENTS.md`, `brikk-sql` and `brikk-sql-intellij-support` jars are linked independently by six downstream IntelliJ plugins (`1.0.x` line):
- **Zero breaking public ABI changes:** Keep all existing public/protected signatures and Kotlin `$default` synthetic bridges byte-for-byte intact. Never add parameters (even defaulted) to existing public functions; instead add separate `internal` overloads/helpers (e.g., separate `internal` helper/overload for `validateStarReplace` in `QualifyColumns`, separate `internal` overload for depth-1 bound slot set in `AnnotateNullability`, `non-suspend` `refreshChanged` in `AutoIntrospect`). Keep `brikk-sql-metadata` `GeneratedClickhouseFunctionCatalogKt` / `Generated*Evidence` / `DUCKDB_*` top-level `val` getters binary-compatible (preserving `DUCKDB_DUMPS` as public API).
- **Platform & test invariants:** Never attach idle child `SupervisorJob`s to `LiveCatalogService.scope` (`BackgroundErrors.awaitScopes()` at `BackgroundErrors.kt:56` would hang); never use a plain `WeakHashMap<PsiElement, ...>` when cached values strongly reference the key (e.g., `RelationAnalysis` -> `PipeText.file`, `HostSql` payloads -> host PSI), which defeats GC; keep all added platform APIs public/non-internal (`InternalApiContainmentTest`); preserve `DuckdbVerifierLifecycleTest`'s strict `Proxy` `Connection` (only `createStatement` + `close`, `closes == 1`); keep `Serde` scalar/comment/type payloads byte-identical.
- **Behavioral contract tightening & design decisions to flag in release notes:**
  - `ClickhouseVerifier` (RN-23b/c): parser/resource limits (`159, 167, 168, 241, 306, 718`, `Max query size exceeded`) return `Unverified`, internal failures (`49`) return `Unavailable`, and NUL input returns `Rejected` instead of `Accepted` / raw `IllegalArgumentException`.
  - `DuckdbVerifier` (RN-27.V2): closed/broken connection in `verifyByPrepare` returns `Unavailable` instead of `Unverified` and retires `lazyConnection`.
  - `verifyExpression` across 7 wrapped verifiers (RN-27.V1): tightening rejects aliased projections (`1 AS a`) and expression lists (`1, 2`), matching `TrinoVerifier`/`DorisVerifier` and `SqlVerifier.verifyExpression` KDoc.
  - Blank `sourceDialect` (RES-1): `canonicalizeSourceDialect` must map blank strings (`""`/`"   "`) to `null` (updating `SourceDialectCanonicalizationTest.kt:26`) because 6 other generator `sourceDialect != null` checks exist beyond `isCrossDialectFrom` and `DuckdbExecutableGuards`.
  - `DdlCatalog` `defaultSchema` (RN-27.C4): decide explicitly before quoting whether `defaultSchema` is a single schema identifier (quote dots literally) or a dotted `catalog.schema` prefix (split and quote per part).
  - `QualifyColumns.kt:844` (Ergo §4): Option A (recommended, upstream-faithful) throws `OptimizeError` (`BrikkSqlError`) instead of `IllegalStateException`; Option B leaves positional `Literal` unexpanded in `outputShape`/`contract`.

---

## 6. Prioritized Actionable Work Packages

### Track A — Correctness (P1–P3)

#### WP-C1 (P1): Core Schema, Serde, Nullability & Star Modifiers (RN-09, RN-11, RN-12, RN-13)
- **Files:** `brikk-sql/src/dev.brikk.house.sql/optimizer/{Schema.kt, AnnotateTypes.kt, AnnotateNullability.kt, QualifyColumns.kt}`, `ast/Serde.kt`, `shape/SqlFragment.kt`.
- **Changes:**
  - `Schema.kt` + `AnnotateTypes.kt`: `ConcurrentHashMap` (`computeIfAbsent`) for `typeMappingCache`/`normalizedNameCache`; `@Volatile` for `supportedTableArgsCache`/`cachedDepth`; `.copy() as DataType` on schema returns and before embedding in `ColumnDef`/`ARRAY`/`MAP`/`setType`.
  - `Serde.kt`: add `metaValueToJson`/`jsonToMetaValue` for `List<*>` <-> `JsonArray`, `Map<*, *>` <-> `JsonObject`, and `Expression` <-> nested `dump(expr)`; optionally pop `dot_parts` on non-JSON nodes in `AnnotateTypes.kt:864-885`.
  - `AnnotateNullability.kt` + `SqlFragment.kt`: pass full `Table` node to `declaredNullability` preserving `quoted` + `__slots` (via a separate `internal` overload for the depth-1 bound-slot set), return `null` on ambiguous unqualified names; add `NullSafeEQ`/`NullSafeNEQ` to non-null branch (`:237`); narrow `catch (_: Exception)` (`:103`) to `catch (_: OptimizeError)`.
  - `QualifyColumns.kt` + `SqlFragment.kt`: validate `REPLACE` targets per expanded star before `RENAME` rewrites aliases via a separate `internal` helper/overload (`validateStarReplace = true`) invoked only by `expandStarModifiers` (preserving public `qualify`/`qualifyColumns` signatures and `$default` bridges); remove global `Alias` scan in `SqlFragment.kt:1042-1076`.
- **Regression tests:** `SchemaTest` (8-thread read stress + detached `parent`), `AnnotateTypesTest` (`STRUCT`/`ARRAY`/`MAP_FROM_ARRAYS`/`TO_MAP`/BigQuery `TableColumn`), `Serde` round-trip tests (BigQuery `annotateTypes`, `storeOriginalColumnIdentifiers`, `STRUCT` dot access, `Star.rename`), `NullabilityTest` + `ExpressionNullabilityTest` (cross-schema/catalog/quoted/ambiguous/slot collisions, `IS [NOT] DISTINCT FROM`, `<=>`, `OptimizeError` vs NPE), `PipeRenameTest` (all 7 `SET`/`REPLACE` cases including valid `REPLACE`+`RENAME`).

#### WP-C2 (P1–P2): Core Secondary & Stack-Safety Residuals (RN-27 Core, Ergo §4, RES-1..4)
- **Files:** `brikk-sql/src/dev.brikk.house.sql/{diagnostics/DatafusionFunctionDiagnostics.kt, shape/DatafusionCallSite.kt, optimizer/ClickhouseDivisionTyping.kt, optimizer/ClickhouseHigherOrderContracts.kt, optimizer/ClickhouseCompositionValidation.kt, scope/ScopeEvaluator.kt, shape/DdlCatalog.kt, shape/SourcePreserving.kt, shape/Certify.kt, optimizer/QualifyColumns.kt, dialects/Dialect.kt, generator/Generator.kt, optimizer/Lineage.kt}`.
- **Changes:**
  - Canonicalize dialect once in `DatafusionFunctionDiagnostics`/`DatafusionCallSite` and `Certify.kt`; stop `ORDER BY` comma counting at `depth == 1` and forward `checkCanceled`.
  - Add `if (node.parent is Dot) return null` in `ClickhouseDivisionTyping`, `ClickhouseHigherOrderContracts`, and `ClickhouseCompositionValidation.scalarCall` (also pass `sessionSettings` at `:695`).
  - `ScopeEvaluator.kt:1046`: match `replace.args["alias"] as? Identifier` with `same(Identifier, String, columns = true)`.
  - `DdlCatalog.kt:43-44`: render table parts with `Dialects.BASE.generate(...)`; first settle the explicit `defaultSchema` contract (single identifier vs dotted `catalog.schema` prefix) and quote accordingly.
  - `SourcePreserving.kt:303-308`: for braced `${name}`, require the simple 4-token `[PARAMETER, L_BRACE, VAR, R_BRACE]` shape (`parts[2]`) and explicitly handle or reject compound `node.args` `expression` forms like `${hiveconf:name}` so `hiveconf` is never misidentified as the parameter name; convert `patchNativeParent`'s `compare` (`:212-232`) to `ArrayDeque`.
  - `QualifyColumns.kt:844`: throw `OptimizeError` instead of `check(select is Alias)` (Option A).
  - `Dialect.kt:559`: map blank `sourceDialect` (`name.isNullOrBlank()`) to `null` in `canonicalizeSourceDialect` (the only complete fix across all generator `sourceDialect != null` checks; update `SourceDialectCanonicalizationTest.kt:26`).
  - `Generator.kt:957-984`: iteratively flatten compatible `{Add, Sub}` chains, and flatten `{Mul, Div}` only when `Div` renders as plain `"/"` — or run all `divSql` / DuckDB `forExecution` (`IntDiv`/cast/guard) transformations iteratively before emitting.
  - `Lineage.kt`: make `toNode` iterative (`ArrayDeque`) and add `active` cycle detection throwing `SqlglotError` in `expand`.
- **Regression tests:** `DatafusionEditorContextTest`, ClickHouse `Dot`-guard tests, `ScopeEvaluator` PG/DataFusion `REPLACE`/`SET` tests, `DdlCatalogTest` (BigQuery/ClickHouse escapes + decided `defaultSchema` behavior), `SourcePreservingTest` (`${name}`, explicit `${hiveconf:name}` handling/rejection, + 2,000-term `-Xss512k`), `CertifyTest` (case/whitespace/aliases), `QualifyColumns` `GROUP BY 1` `OptimizeError`, `SourceDialectCanonicalizationTest` (blank `sourceDialect`), `ExpressionStackSafetyTest`/`ParserSmallStackSafetyTest` (20k alternating `Add`/`Sub` & `Mul`/`Div` on 512 KiB), `LineageTest` (2k CTEs on 512 KiB + cyclic `expand` + diamond DAG).

#### WP-C3 (P1): Metadata Correctness (RN-27 Metadata)
- **Files:** `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/{SemanticCoverage.kt, FunctionCatalog.kt, DialectMetadata.kt}`, `brikk-sql/src/dev.brikk.house.sql/shape/Certify.kt`.
- **Changes:** Add `"spice" to EngineClass.BRIKK_NATIVE` in `SemanticCoverage`; precompute order-independent `tableFunctionNames` in `FunctionCatalog`; split `exactTypes`/`insensitiveTypes` in `MetadataSnapshot` without `functions.nameKey`; allowlist release/channel/commit hyphen suffixes (`release`, `stable`, `lts`, `ga`, `final`, hex SHA) in `parseVersion` while keeping prerelease/unknown suffixes conservative.
- **Regression tests:** `SemanticCoverageSyncTest` (iterate `Dialects.NAMES` + `""`), `FunctionCatalogTest` (`listOf(tvf, scalar)`), `DialectMetadataTest` (release vs prerelease strings + synthetic `caseInsensitiveNames` isolation).

#### WP-C4 (P1–P2): Verifiers & Oracle Hardening (RN-19, RN-20, RN-21, RN-23, RN-27 Verifiers)
- **Files:**
  - `brikk-sql-verify-clickhouse/src/dev.brikk.house.sql.verify/ParseOnlyClickhouseVerifier.kt`
  - `brikk-sql-verify-duckdb/src/dev.brikk.house.sql.verify/{ConnectionDuckdbVerifier.kt, SerializedSql.kt, DuckdbVerifier.kt, ParseOnlyDuckdbVerifier.kt}`
  - `brikk-sql-verify-doris/src/dev.brikk.house.sql.verify/DorisVerifier.kt`
  - `brikk-sql-oracle/src/dev.brikk.house.sql.verify/{ClickhouseVerifier.kt, PostgresVerifier.kt}`
  - `brikk-sql-verify-shardingsphere/src/dev.brikk.house.sql.verify/ShardingSphereVerifier.kt`
  - Optional companion guard: `brikk-sql/src/dev.brikk.house.sql/parser/Tokenizer.kt` (`:197`)
- **Changes:**
  - Synchronize `canceled`/`closed`/`statement` state transitions in `JdbcClickhouseQueryConnection` & `JdbcDuckdbQueryConnection` (calling `statement.cancel()` outside lock); add entry & loop-top `checkCanceled()` in `ParseOnlyClickhouseVerifier`.
  - `DorisVerifier`: strip `"\n== SQL ==\n"` before anchoring `(line N, pos P)\z` with `.toIntOrNull()`; fall back to `VerifyError.at` when `token == null || token.startIndex < 0`; construct `LinkedParser` inside `loadFromJar`'s `try` before caching and close `URLClassLoader` on failure.
  - `SerializedSql.kt`: project compact 31-byte verdict JSON server-side in `serializeSqlQuery(sql)` while keeping local 256-depth / 8 MB defense-in-depth budgets.
  - `ClickhouseVerifier.kt`: add a NUL precheck returning `Rejected` (preventing raw `IllegalArgumentException`); parse `Code:\s*(\d+)\.\s`, map limit codes + `Max query size exceeded` to `Unverified`, internal/missing code to `Unavailable`, anchor `failed at position (\d+)`; validate single statement (and evaluate `formatQuery(unhex(...))` with live `libchdb`).
  - `DuckdbVerifier.kt`: retire broken `lazyConnection` on `SQLException` and map closed-connection `verifyByPrepare` to `Unavailable`.
  - `ParseOnlyClickhouseVerifier.kt`: guard `SELECT`/`WITH` after `INTO`/`TABLE`/`DOT` in `hasInlineData`; anchor `syntaxError` to `(line L, col C): ` / offset echo instead of lazy `(.*?)`.
  - `verifyExpression`: for DuckDB (x3), add a dedicated server-side `serializeExpressionQuery(sql)` / projection that validates the single unaliased scalar `SELECT_NODE` (empty `FROM`, no clauses/CTE/modifiers) **inside DuckDB** and returns a compact verdict JSON without returning the full AST; for ShardingSphere, inspect the parsed `ParseASTNode` / visitor `SelectStatement` (not raw `ParseContext`); for Postgres/ClickHouse/chDB, add a depth-0 token guard (rejecting empty, `;`, `,`, unbalanced `)`, top-level clause keywords).
- **Regression tests:** `ClickhouseWorkBoundsTest`, `ConnectionDuckdbVerifierTest` (cancel race, 150+ flat adds, 60k `IN`, macro shadowing, compact expression verdict), `DorisParserFailureTest` (overflow/misposition, synthetic token, broken-then-replaced jar), `ClickhouseVerifierTest` (NUL `Rejected`, unit classifier matrix + live `libchdb` follow-up), `DuckdbVerifierLifecycleTest`, `ParseOnlyClickhouseVerifier` (`select`/`with` tables + `): ` tokens), shared negative `verifyExpression` suite.

#### WP-C5 (P1–P3): IntelliJ Catalog, IDE Crashes, EDT Blocking & Unload Retention (RN-15, RN-16, RN-17, RN-18, RN-27 IDE)
- **Files:**
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.catalog/{LiveCatalogService.kt, DasRelationFacts.kt, AutoIntrospect.kt, LiveHarvest.kt}`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.diagnostics/{DataSourceVerification.kt, NativeErrorAnnotator.kt}`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.parser/DatafusionFamilyParser.kt`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.host/{HostSqlLayout.kt, HostSql.kt}`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.relation/RelationAnalysis.kt`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.pipe/{PipeActions.kt, PipeExecution.kt}`
  - `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij/{TranslatingScriptModel.kt, CooperativeAction.kt, CooperativeExecute.kt}`
  - `brikk-sql/src/dev.brikk.house.sql/parser/Parser.kt` (`parseHint`)
- **Changes (ordered P1 -> P3):**
  - **P1 crashes/races/catalog:** `DatafusionFamilyParser` catch `BrikkSqlError` + `Parser.parseHint()` catch `TokenError`; `HostSqlLayout` emit synthetic origin on negative/inverted escaper offsets; `LiveHarvest` complete `finished` before `result` in `finally`; `AutoIntrospect` guard `project.isDisposed` in `storageOf`/rollback, fix `Worker.offer` with `CoroutineStart.LAZY` + `!scope.isActive`, wrap `refreshChanged` in `runReadAction` + `modelOf`; `LiveCatalogService` coalesce inside `HarvestState` (promoting `notify`, minting ticket when timer fires, fencing `forget`, tracking active project jobs via `ProjectCloseListener`, guarding `project.isDisposed` and `Disposer.tryRegister(session, ...)` to unblock `result.await()`); `DataSourceVerification` nest `WeakHashMap<Project, WeakHashMap<LocalDataSource, ...>>` + structural `ValidatorLogin`; `DasRelationFacts` scope `ConcurrentHashMap` per `Project` in `WeakHashMap<Project, ...>`.
  - **P2 lost diagnostics & EDT:** `NativeErrorAnnotator` queue/reschedule waiting `PsiFile`s on `release()`; move `PipeDialect.lower()`, `Submission` validation, and `TranslatingScriptModel` constructor lowering off EDT (eliminating parameterless statement double-lowering in `TranslatingScriptModel` and rechecking `model.isActual`/`destination.requireCurrent` on EDT return).
  - **P3 unload retention:** make `CooperativeAction`/`CooperativeExecute` `previous` `@Volatile` mutable, clear `interceptor` on `detach()`, unlink inner wrappers across classloaders, skip detached heads on restore; eliminate permanent foreign-host `UserData` retention in `NativeErrorAnnotator`/`HostSqlChannel`/`RelationAnalysis` via `DynamicPluginListener` unload eviction combined with `SoftReference` / `CachedValuesManager` / key-free value shapes (never a plain `WeakHashMap<PsiElement, ...>` whose value strongly retains its key, such as `RelationAnalysis` -> `PipeText.file` or `HostSql` payloads).
- **Regression tests:** `brikk-sql-intellij-test-support/platform-test/`: `LiveCatalogRefreshRaceTest` (4 tests), `DataSourceVerificationTest` (2 multi-project/collision tests), `DasRelationFactsTest` (multi-project revision stability), `DatafusionIdeTest` (malformed hint), `HostSqlLayoutTest` (negative offsets), `NativeErrorAnnotatorTest` (concurrent editors + unload/host `UserData` eviction), `AutoIntrospectScopeRollbackTest` (2 tests), `LiveHarvestTest` (200x zero-cancel/interrupt loop), `PipeExecutionTest` (off-EDT assertions + single validation for parameterless statements), `CooperativeActionTest` (unlink + stock restore; update line 116), `HostSqlChannelTest` (unload/host `UserData` eviction).

### Track B — Performance (Proven Scaling Defects vs. Suspicions)

#### WP-P1 (P2): Core Quadratic Passes
- **Files:** `brikk-sql/src/dev.brikk.house.sql/diagnostics/DatafusionFunctionDiagnostics.kt` (`:33, 44`), `brikk-sql/src/dev.brikk.house.sql/optimizer/AnnotateTypes.kt` (`:382-389, 670-699`), `brikk-sql/src/dev.brikk.house.sql/optimizer/ClickhouseCompositionValidation.kt` (`:216-221`), `brikk-sql/src/dev.brikk.house.sql/shape/SourcePreserving.kt` (`:135-248, 289-313`).
- **Changes:** Skip `SEARCH_INPUT` check on `"datafusion"` and use AST parent / single token pass on `"spice"` + indexed loop (no `tokens.drop`); pass precomputed `scopes` / cache root ClickHouse composition inference once per `annotate()`; binary-search sorted tokens by `start` and memoize `needsRewrite`/`sameSyntax` by `objectId` in `SourcePreserving`.
- **Regression tests:** Linear-scaling checks for 2,000 `stddev(1)` calls, 100-CTE ClickHouse `checkCanceled` count, and 4,000-param / 80-deep `SourcePreserving`.

#### WP-P2 (P2–P3): IDE Scaling & EDT CPU Suspicion
- **Files:** `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.parser/DatafusionFamilyParser.kt` (`:84-94`, proven $O(N^2)$), `brikk-sql-intellij-support/src/dev.brikk.house.sql.intellij.catalog/TextExplain.kt` (`:303-312`, CPU-only EDT parse suspicion). *(Note: `TranslatingScriptModel.kt:80, 148` parameterless double-lowering is folded into WP-C5 alongside off-EDT constructor lowering.)*
- **Changes:** Precompute Spice `DATASET` arg-0 offsets once per statement in $O(T)$ (`O(1)` lookup); move `TextExplainInterceptor.perform`'s `SqlScriptSnapshot.parse` into `explainAndShow`'s background scope.
- **Regression tests:** `DatafusionIdeTest` (500 function calls + `vector_search` in one statement), `TextExplainActionTest` (off-EDT parse).

### Track C — Build Hardening & Documentation Sync

#### WP-B1 (P1): Metadata Bytecode Ceilings (RN-24)
- **Files:** `tools/{generate_datafusion_metadata.py, generate_hazards_registry.py, generate_doris_properties.py, generate_clickhouse_functions.py}` (+ regenerated `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/Generated*.kt` files).
- **Changes:** Weight-chunk Spice/DataFusion evidence **and** chunk per-function `samples` (brings `make_interval` well below 15 KB); chunk `buildMap` fills in hazards (~150/helper); move Doris property lists/keys into private helpers; split ClickHouse per-version data into `GeneratedClickhouse_<ver>.kt` behind zero-ABI-break getter facade in `GeneratedClickhouseFunctionCatalog.kt` (also solves RN-25.3).
- **Regression tests:** 500-sample test in `tools/test_generate_datafusion_metadata.py`; JVM bytecode ceiling test asserting every `brikk-sql-metadata` method `Code` <= 24,576 B and `<clinit>` <= 16,384 B.

#### WP-B2 (P2): Build Tooling Download Integrity (RN-27.I7)
- **Files:** `brikk-sql-intellij-tooling/src/dev.brikk.house.sql.intellij.tooling/PlatformTests.kt` (`:126-144`).
- **Changes:** Pin SHA-256 checksums for compile-SDK `test-framework*` JARs (matching `PrepareApi.kt:80`), verify both download and cache hit, check `.sha256` sidecars for non-pinned runtime SDKs, and set HTTP timeouts.
- **Regression tests:** `brikk-sql-intellij-tooling` unit test against loopback `HttpServer` verifying tampered cache and digest mismatch rejection.

#### WP-B3 (P3): Documentation Drift Sync
- **Files:** `brikk-sql/README.md` (`:21-41, 197-198`), `docs/corpus-coverage.md` (`:57, 63-90`).
- **Changes:** Align `brikk-sql/README.md` quick-start with root `README.md:67-99` and update lineage counts (57 cases, 1 known failure, 43 skipped); sync `docs/corpus-coverage.md` Base deferral counts with `brikk-sql/testResources/corpus-policy.json` and note `v30.29.0` ledger counts (22 qualify, 1 lineage).

### Track D — Optional Footprint Optimizations (Deferrable)

#### WP-F1 (Optional): Lazy `brikk-sql-metadata` Initialization (RN-25)
- **Context:** Total module retained heap is only ~6.4 MiB, so this is optional unless startup/memory budgets tighten (ClickHouse split is already handled by WP-B1).
- **Files:** `brikk-sql-metadata/src/dev.brikk.house.sql.metadata/{Hazards.kt, DuckdbMetadata.kt, GeneratedDuckdbDumps.kt, GeneratedDuckdb_1_5_6.kt, GeneratedDuckdb_2_0_0.kt, GeneratedKeywords.kt, GeneratedSpiceFunctionCatalog.kt, GeneratedDatafusionFunctionCatalog.kt}` and their `tools/generate_*.py` generators.
- **Changes (ABI-safe):** Make `DUCKDB_METADATA`, `DUCKDB_FUNCTION_CATALOG`, and `DUCKDB_DUMPS` themselves lazy / split-holder facades backed by `internal fun buildDuckdb<ver>Dump()` (so touching `DUCKDB_FUNCTION_CATALOG` does not eagerly initialize `DUCKDB_METADATA`, `1.5.6`, or `DUCKDB_DUMPS`; ~1.6 MB retained / ~9 MB alloc saved); split Spice/DataFusion `*_PROFILE_EVIDENCE` behind facade getters and hoist 2 shared `SemanticProfile`s (~350 KB saved); replace `HazardRegistry.pairs` with `when` dispatch (~500 KB / 6 classloads saved); make `GeneratedKeywords` `by lazy` and remove dead `TRINO_483_KEYWORDS` (update `tools/test_generate_keywords.py`).
- **Verification test:** Optional classloading isolation test confirming `DORIS_FUNCTION_CATALOG`/`SPICE_FUNCTION_CATALOG` does not initialize unrelated dialects, `HazardRegistry`, or `GeneratedSpiceEvidenceKt`.
