# December 11 review triage

Baseline: `6726fbec` (critical-pass fixes committed and pushed to `origin/main` at `4bf7fddb`).
RN numbers refer to the Neon review; § numbers refer to Ergo.
The queue consolidates overlapping reports. An unchecked item is a lead, not a confirmed bug.

## Critical pass

- [x] RN-01/22 (`4bf7fddb`): reworked `PostgresVerifier` to send raw PostgreSQL V3 `Parse`
  (`numParams = 0`) + `Sync` over loopback under the unprivileged read-only `brikk_verifier`
  role (no `Describe`, `Bind`, `Execute`, or rolled-back execution). Reviewed by fresh Neon and
  Sol with strict preflight budgets (1 MiB UTF-8 SQL, NUL/unpaired UTF-16 rejection, raw
  `$N` > 65535 cap), strict V3 wire framing and startup `ParameterStatus` role invariants,
  socket/exchange timeouts, no-side-effect utility/`COPY` handling, and `57014` per-input
  `Unavailable` without retiring a healthy idle session. Verified in oracle unfiltered gate
  (69 pass, 1 optional chDB abort, 0 fail), including PG corpus (488 accepted / 26 ledgered)
  and no-side-effect `COPY`/role/wire/`57014` coverage.
- [x] RN-02/14 (`2bc85384`): `HostSqlChannel` releases its read action before `reanalyze()` so
  `dropPsiCaches()` runs outside a read action; `SubstrateErrorFilter` checks cancellation and
  catches only `BrikkSqlError` so `ProcessCanceledException`/`Error` never poison
  `CachedValuesManager`; `CHouseFamilyDialect.isServerResolvedParameter` unwraps
  `InvocationTargetException`. Verified in `HostSqlClaimsTest`, `SubstrateErrorFilterTest`, and
  `CHouseFamilyDialectTest` (IntelliJ 261 full unfiltered gate 892/892).
- [x] RN-03 (`2bc85384`): `StreamingCancel` tracks real engine disposal via a `CheckedDisposable`
  child (`watch`) instead of `JdbcEngine.isDisposed` (which flips when an unrelated project
  closes), checks connection retirement during the initial cancel wait, and avoids redundant
  disconnect after retirement. Verified in `StreamingCancelTest` (unrelated project closure and
  actual retirement; IntelliJ 261 full unfiltered gate 892/892).
- [x] RN-04 (`bf6e45bc`): bounded lexer lookahead probes to the active range and isolated restart
  checkpoints and mutable statement buffers (`MaskingSqlLexer`, `DatafusionFamilyLexer`,
  `CoreStatements`). Verified in `MaskingSqlLexerTest` and `StatementBoundedSqlLexerTest`
  (IntelliJ 261 full unfiltered gate 892/892).
- [x] RN-05 (`fac8f92b`): `CatalogSchemaSearchPath` rejects empty, NUL, control, and line-break
  identifiers plus blank templates in both `switchSql` and `readBack`; `TextExplainService`
  refuses unsafe control characters and backslash-bearing namespaces on backslash-escaping
  dialects before invoking strategies while preserving literal backslashes on standard peers.
  Verified in `CatalogSearchPathSecurityTest` (IntelliJ 261 full unfiltered gate 892/892).
- [x] RN-06 (`12b72df9`, `6ee7214e`): replaced regex-based Arrow field-name and JSON-string
  scanning in `DatafusionTypes` with iterative scanners; malformed and long inputs are covered
  while generic SQL type parsing keeps its fallback. Verified in core full suite.
- [x] RN-26/§3 (`12b72df9`, `ff93f3e2`): budgeted unbracketed parser recursion across the base
  parser and dialect-specific statement/timezone overrides, converting remaining exhaustion to a
  positioned error, and made AST `equals`, `hashCode`, `toString`, and `depth` stack-safe. At
  512 KiB the 20,000-term addition passes rendering, equality, hashing, and debug printing.
  Verified in core full suite.
- [x] RN-07/08 (`ed247cfb`, `68e69064`): protected pipe node ownership and scope boundaries,
  materialized ordered pipe inputs before `PIVOT`/`UNPIVOT` (`PipeDesugar`), and fixed
  recovered-text offsets (`ScopeAnalysis`). Verified in core full suite.
- [x] RN-10/§1–2 (`bd59da62`): canonicalized `sourceDialect` across dialect/generator/fragment
  entry points and documented AST rendering vs preview vs diagnostic-bearing translation in
  `README.md`, preserving existing return types. Verified in core full suite.
- [x] §4 (`12b72df9`): documented structural equality/mutable key hazards and `IdentityKey` /
  `IdentityHashMap` on `Expression`.

## Follow-up queue

All items below were verified against `main` (`90ede662`) and consolidated into verdicts, repro evidence, and prioritized work packages in [December 15 follow-up verification and action plan](REVIEW-2026-12-15-verification.md) (verification/planning only; fixes remain unimplemented).

- [ ] RN-09/11: test concurrent schema reads, mutable type ownership and optimizer metadata
  round trips before changing cache or SQLGlot wire contracts.
- [ ] RN-12/13: test schema/slot resolution, null-safe comparisons, cancellation, and
  replacement validation scoped to the actual star, including quoted names.
- [ ] RN-15/16: reproduce debounced catalog loss and validator reuse across two projects.
- [ ] RN-17/18: trace real action threads and unload two plugins in both orders before
  changing execution or wrapper lifetimes.
- [ ] RN-19–21/23: exercise cancellation during statement creation, Doris error positions,
  DuckDB response limits and ClickHouse classification. Preserve resource limits.
- [ ] RN-24/25: measure generated method sizes and first-access memory before changing generators.
- [ ] RN-27: split secondary diagnostics, typing, shape, verifier, metadata and IDE cases
  into individual reproductions. Include §4's optimizer error-boundary example.
- [ ] §1–3: evaluate opt-in source provenance across copy/transform/serde, a top-level
  diagnostic result, and stack safety for remaining optimizer operations on deep trees.

## Compatibility and verification gate

All six `../../sortdev/*-intellij-plugin` settings defaulted to core and common support 1.0.1
during pre-release qualification, and have since been updated to released `1.0.2` on `main`.

- [x] **Core full suite**: **1935/1935 passed**.
- [x] **IntelliJ 261 full unfiltered gate**: **892/892 passed**, including
  `InternalApiContainmentTest` and the new RN-02/14, RN-03, RN-04, and RN-05 tests.
- [x] **ABI & plugin linkage vs 1.0.1 jars**: core zero new public/protected breaks; support
  ABI zero new public breaks; six compiled `../../sortdev/*-intellij-plugin` artifacts checked
  with **1773 refs, zero unresolved** (existing internal-only deltas distinguished from new
  changes).
- [x] **Oracle & non-core gates**: oracle unfiltered **69 pass / 1 optional chDB abort /
  0 fail** (PG corpus **488 accepted / 26 ledgered**, plus no-side-effect `COPY`, role, wire,
  and `57014` tests); all non-core **836 pass / 74 optional fixture aborts / 0 fail**.
- [x] **Final integrated diff review**: fresh Neon review of `6726fbec..4bf7fddb` clean with
  no blockers; `origin/main` pushed at `4bf7fddb`.
- [x] **Local `1.0.2-SNAPSHOT` `mavenLocal` publication & audits**: local-only publication
  passed for all 13 modules / 15 coordinates; Java 17, IntelliJ, and verifier publication audits
  and 299 offline tool tests passed.
- [x] **Local `1.0.2-SNAPSHOT` plugin trials**: all six `../../sortdev/*-intellij-plugin`
  repos passed against `mavenLocal` with zero failures/errors — ClickHouse **140**, DuckDB
  **417** (9 skipped), SQL Transpiler **173**, Doris **658** default + **59** Kotlin host,
  DataFusion/Spice **85**, Trino **290** (25 skipped). Temporary settings reverted (ClickHouse
  and Doris clean; only pre-existing `mise.toml` edits remain in the other four repos).
- [x] **Final shared `1.0.2` release**: all 15 SQL and IntelliJ support artifacts are live on
  Maven Central from `47c7f161` on `main` (SQL run `49186003470`, IntelliJ support retry
  `49191475492`); recorded in [docs/sql-1.0.2.md](../docs/sql-1.0.2.md) and development
  advanced to `1.0.3-SNAPSHOT`.
- [x] **Plugin stable `1.0.2` adoption**: all six `../../sortdev/*-intellij-plugin` repos
  adopted Maven Central `1.0.2` on `main` (ClickHouse `1a990cd`, Doris `fe7f379`, DuckDB
  `14f170a`, SQL Transpiler `7a3bb55`, DataFusion/Spice `f2c28b5`, Trino `fdb8d33`) with all
  stable test suites and `verifyDistribution` passing, plus SQL Transpiler isolation `2/2`
  passing; no plugins were published.
