# SQL and IntelliJ support 1.0.2 release

Published to Maven Central on 2026-12-14 UTC from `47c7f161` on `main`. All 15 SQL and IDE
helper artifacts are live at `1.0.2`, cut from `main` under the release-ancestry rule
([AGENTS.md](../AGENTS.md)). Development resumes at `1.0.3-SNAPSHOT`.

## Coordinates

Group `dev.brikk.house`, resolved from `mavenCentral()`, the same 15 coordinates as 1.0.1:

- `brikk-sql`, `brikk-sql-jvm`
- `brikk-sql-metadata`, `brikk-sql-metadata-jvm`
- `brikk-sql-verify-api`
- `brikk-sql-verify-trino`, `brikk-sql-verify-duckdb`, `brikk-sql-verify-doris`
- `brikk-sql-verify-shardingsphere`, `brikk-sql-verify-clickhouse`
- `brikk-sql-verify`, `brikk-sql-oracle`
- `brikk-sql-intellij-support`
- `brikk-sql-intellij-jdbc-support`
- `brikk-sql-intellij-test-support`

IntelliJ support references released core, metadata and verification API at `1.0.2`
(`publish_core=false`).

## What changed since 1.0.1

1.0.2 delivers the November quality-check hardening (`6726fbec`) and the December 11
critical-pass review fixes (`ed247cfb`..`4bf7fddb`, tracked in
[dev-docs/REVIEW-2026-12-11-triage.md](../dev-docs/REVIEW-2026-12-11-triage.md)).

### Verification, lifecycle and oracle hardening

- `SqlVerifier` now extends `AutoCloseable` with a JVM-default no-op `close()`. Closed
  resource-holding verifiers return `VerifyResult.Unavailable`; callers own registry results
  and should reuse then close them (or use `use {}`).
- `PostgresVerifier` (`brikk-sql-oracle`) was reworked to send raw PostgreSQL V3 `Parse`
  (`numParams = 0`) + `Sync` over loopback under the unprivileged read-only `brikk_verifier`
  role, with no `Describe`, `Bind`, `Execute`, or rolled-back execution. It enforces preflight
  budgets (1 MiB UTF-8 SQL, NUL/unpaired UTF-16 rejection, raw `$N` > 65535 cap), strict V3
  wire framing and startup `ParameterStatus` role invariants, socket/exchange timeouts,
  no-side-effect utility/`COPY` handling, and per-input `57014` `Unavailable` without retiring
  a healthy idle session.
- `ParseOnlyClickhouseVerifier` enforces deadline, worker and input-size bounds; the
  ShardingSphere PostgreSQL grammar check is time-bounded; internal parser failures no longer
  report as invalid SQL.
- `brikk-sql-verify` and `brikk-sql-oracle` now compile with `-Xexplicit-api=strict`.

### Core parser, AST, pipe and transpilation fixes

- Budgeted unbracketed parser recursion across the base parser and dialect-specific statement
  and timezone overrides, converting exhaustion into positioned errors.
- Made AST `equals`, `hashCode`, `toString` and `depth` stack-safe (verified at 512 KiB on a
  20,000-term addition), hashed `IdentityKey` by identity, keyed the type cache by dialect,
  reset the synthetic alias counter per generation, and documented structural-equality /
  mutable-key hazards on `Expression`.
- Replaced regex-based Arrow field-name and JSON-string scanning in `DatafusionTypes` with
  iterative scanners.
- Protected pipe projection boundaries and tree ownership, materialized ordered pipe inputs
  before `PIVOT`/`UNPIVOT` (`PipeDesugar`), and fixed recovered-text offsets (`ScopeAnalysis`).
- Canonicalized `sourceDialect` (known aliases, case and whitespace) across dialect, generator
  and fragment entry points, and documented AST rendering vs preview vs diagnostic-bearing
  `SqlFragment` APIs in [README.md](../README.md).
- Moved DuckDB node renderers out of ported generator files and escaped newlines/control
  characters in generated function tables.

### IntelliJ support hardening

- Bounded lexer lookahead probes to the active range and isolated restart checkpoints and
  mutable statement buffers (`MaskingSqlLexer`, `DatafusionFamilyLexer`, `CoreStatements`).
- `HostSqlChannel` releases its read action before `reanalyze()` so `dropPsiCaches()` runs
  outside read actions; `SubstrateErrorFilter` checks cancellation and catches only
  `BrikkSqlError` so `ProcessCanceledException`/`Error` never poison `CachedValuesManager`;
  `CHouseFamilyDialect.isServerResolvedParameter` unwraps `InvocationTargetException`.
- `StreamingCancel` tracks real engine disposal via a `CheckedDisposable` child (`watch`)
  instead of `JdbcEngine.isDisposed`, checks connection retirement during the initial cancel
  wait, avoids redundant disconnect after retirement, and detects dropped connections when
  cancellation stalls.
- `CatalogSchemaSearchPath` rejects empty, NUL, control and line-break identifiers plus blank
  templates in both `switchSql` and `readBack`; `TextExplainService` refuses unsafe control
  characters and backslash-bearing namespaces on backslash-escaping dialects while preserving
  literal backslashes on standard peers.
- Capped automatic catalog harvest on a console's engine thread at 5 seconds, rolled back
  introspection scope when a typed path fails to load, and avoided rewriting unchanged
  introspection scopes.

### Release safety

- Central release workflows and launchers enforce `tools/release_ancestry.py`: `HEAD` must be
  contained in `origin/main` (unless the repository owner grants a per-release exception) and
  tracked files must have no uncommitted changes.

## Release qualification

Both workflows passed their full gates on `47c7f161` without a `preverified` bypass:

- [SQL release](https://github.com/brikk/brikk-sql/actions/runs/49186003470)
- [IntelliJ support release](https://github.com/brikk/brikk-sql/actions/runs/49191475492)
  (retry; the first attempt, [run 49189185186](https://github.com/brikk/brikk-sql/actions/runs/49189185186),
  hit an intermittent timing flake in
  `TextExplainServiceTest.testCancellingWhileTheStatementIsCreatedRunsNothing`, and the clean
  retry passed all 892 platform tests and published with `publish_core=false`)

In CI (`49186003470`), the JVM gate ran 2,845 tests with 2,773 successful (1,935 core + 838
non-core), 0 failed and 72 optional-engine assumption aborts, plus all 892/892 IntelliJ
platform tests on `261.25134.95`.

Locally on `47c7f161`, pre-release verification passed:

- Core full suite: 1,935/1,935 passed
- IntelliJ 261 unfiltered platform gate: 892/892 passed
- Oracle unfiltered gate: 69 pass / 1 optional chDB abort / 0 fail (PostgreSQL corpus 488
  accepted / 26 ledgered, plus no-side-effect `COPY`, role, wire and `57014` coverage)
- Non-core modules: 836 pass / 74 optional fixture aborts / 0 fail
- Tooling & publication audits: 299 offline Python tool tests plus Java 17, IntelliJ and
  verifier publication audits on all 13 modules / 15 coordinates

## Consumer verification

ABI and linkage were checked against the published 1.0.1 jars with zero new public/protected
breaks in core or IntelliJ support and 1,773 references / zero unresolved symbols across all
six compiled IntelliJ plugins.

Before release, each of the six IntelliJ plugins was tested against `1.0.2-SNAPSHOT` of
`47c7f161` from Maven Local with zero failures or errors:

- ClickHouse: 140 passed
- DuckDB: 417 passed (9 skipped)
- SQL Transpiler: 173 passed
- Doris: 658 default + 59 Kotlin host passed
- DataFusion/Spice: 85 passed
- Trino: 290 passed (25 skipped)

## Stable plugin adoption

All six IntelliJ plugins adopted released `1.0.2` from Maven Central on `main` (with all
stable tests and `verifyDistribution` passing, SQL Transpiler isolation `2/2` passing, and
no plugin publishing performed):

- ClickHouse: `1a990cd`
- Doris: `fe7f379`
- DuckDB: `14f170a`
- SQL Transpiler: `7a3bb55`
- DataFusion/Spice: `f2c28b5`
- Trino: `fdb8d33`

## Adopting 1.0.2

- Set all `dev.brikk.house` pins to `1.0.2`; IntelliJ support shares the SQL version line.
- `SqlVerifier` now extends `AutoCloseable` with a JVM-default no-op `close()`: existing
  bytecode links unchanged (including on Java 17), while Kotlin implementers that already
  declare `close()` must add `override` and Java implementers' `close()` cannot declare
  checked exceptions. Callers that obtain verifiers from `SqlVerifiers` should reuse and close
  them (or use `use {}`).
- Plugins that bundle the jars must update third-party notices to the `1.0.2` coordinates.
