# Review: sqlglot port — 2026-12-11

Review of the tree on `main`, focused on structural flaws in the approach of keeping the
Kotlin implementation somewhat in sync with upstream SQLGlot rather than making it fully
idomatic. Source review plus small probes against the built JVM artifacts; the full test
suite was not run.

## Verdict

The overall approach is sound. Given the explicit constraint—stay structurally close to
SQLGlot so upstream changes remain reviewable—I would **not** recommend an idiomatic
rewrite. The generated AST catalog, provenance comments, differential corpora, serde
compatibility, and reviewed known-failure ledgers are the right mitigation for that
constraint.

I found **three issues I consider substantial**, plus a few longer-term risks. The
existing `dev-docs/QUALITY-CHECK-fable.md` covers many tactical problems well; the first
two below are not really solved there.

## 1. Source dialect is not part of the tree, but some translations now require it

This is the most important design issue I found.

There are effectively two generation modes:

- `transpile(..., read = "duckdb", write = "clickhouse")`, `SqlFragment.transpileTo`, and
  `toStandardSql`, which pass `sourceDialect`.
- `parseOne(...).sql("clickhouse")`, `Expression.sql(dialect)`, and `Dialect.generate`
  with its default arguments, where `sourceDialect == null` is treated as
  “native/unknown” and therefore *faithful*.

That was reasonable when generation only needed the target dialect. It is no longer
safe now that there are explicitly semantic, source-dependent transforms. For example:

```text
transpile("SELECT lower(x), upper(y), translate(a,b,c), week(d) FROM t",
          read = "duckdb", write = "clickhouse")
→ SELECT lowerUTF8(x), upperUTF8(y), translateUTF8(a, b, c), toISOWeek(d) FROM t

parseOne(sql, "duckdb").sql("clickhouse")
→ SELECT lower(x), upper(y), translate(a, b, c), week(d) FROM t
```

Both are public, documented ways to render SQL. The second is not merely less optimized:
it assumes the AST is native ClickHouse even though the caller just parsed it as DuckDB.
The comment in `Generator.kt` calls source-unknown “faithful,” but an AST does not
intrinsically belong to a dialect; that assumption can silently choose the wrong
semantics.

This also affects `transpile(..., read = "", ...)`, which passes
`sourceDialect = null`. Since the quick-start documentation promotes
`ast.sql(dialect = ...)`, this is a user-facing correctness trap, not just an internal
distinction.

### Recommended direction

1. Make parsed-source provenance explicit and propagated through `copy`, `transform`,
   pipe lowering, and serde—likely as Brikk-native metadata excluded from
   SQLGlot-compatible dumps, similar to the existing position extensions.
2. Until that exists, do not treat source-unknown as native for source-dependent
   rewrites. Either:
   - require an explicit source when generating into another dialect, or
   - refuse/warn when the target generator encounters a node whose rendering depends
     on an unknown source.
3. Pass a `Dialect` object, or at least a canonical dialect identity, rather than a
   free-form `sourceDialect: String`. The current string is unvalidated and aliases such
   as `postgresql` make comparisons fragile.

This can be fixed without making the AST less SQLGlot-like.

## 2. The most convenient transpilation API discards the warning channel

`transpile` returns a `String`. Unsupported-but-emitted diagnostics remain on the
`Generator`, so callers who use the advertised one-line API cannot see them.

A concrete example:

```text
transpile("SELECT [1, 2, 3]", read = "duckdb", write = "mysql")
→ "SELECT ARRAY(1, 2, 3)"
```

Internally the MySQL generator records:

```text
Arrays are not supported by MySQL
```

But `transpile` returns only the SQL. `SqlFragment.transpileTo` does expose
`unsupportedMessages`, and certification/strict APIs exist, so the machinery is there.
The problem is that the headline API hides the distinction between “verified
translation” and “best-effort preview.” That distinction matters precisely for Brikk's
cross-engine use case.

`UnsupportedError` handling is much better—those fail closed. The remaining danger is
the WARN channel, especially since the README explicitly says best-effort output should
be reviewed.

### Recommended direction

- Make the result-bearing API the primary one, for example returning SQL plus
  diagnostics from the top-level convenience call.
- Alternatively, add a strict-by-default policy where unsupported warnings throw unless
  the caller explicitly requests preview mode.
- Keep the existing `String`-returning methods for compatibility if necessary, but mark
  them prominently as lossy previews and show that in the quick-start docs.

The current design is inherited from SQLGlot's `unsupported_level=WARN` behavior, but
Brikk's consumers may execute generated SQL, so the safer default deserves to differ.

## 3. The parser's stack-safety boundary is incomplete

`Parser.validateNesting` caps bracket/brace/parenthesis token nesting at 128. That does
not bound recursive descent where no bracket nesting occurs.

Small probes showed:

- At a 512 KiB thread stack, 100 nested parentheses already caused
  `StackOverflowError`; the guard permits up to 128, so the documented limit does not
  itself guarantee safety.
- `SELECT NOT NOT … x` overflowed around 300 levels at 512 KiB, and at 2,000 levels with
  the JVM default stack.
- Nested `CASE WHEN … THEN …` overflowed at roughly 200–300 levels at 512 KiB and around
  300 with the default stack.
- These escape as `StackOverflowError`, not `ParseError` or another `BrikkSqlError`.

This matters especially because the project is an editor/IDE component: worker-thread
stacks are not necessarily generous, and SQL can be pasted or generated by tooling.

A bracket counter cannot cover `NOT`, nested `CASE`, unary chains, or other recursive
grammar paths. The same class of issue should be checked in `copy`, transforms,
structural hashing/equality, and semantic passes over deep trees, even though some
generation paths—such as a 20,000-element left-deep binary expression—worked in my
probe.

### Recommended direction

- Add an explicit recursion-depth budget to the recursive-descent paths that brackets
  do not cover.
- Calibrate the bracket limit against a defined minimum supported stack, rather than
  treating 128 as an independent safety proof.
- Add regression tests running on a small explicit `-Xss`, including unbracketed forms.
- Establish a top-level failure boundary that converts anticipated resource/depth
  exhaustion into a structured SQL error. Catching `StackOverflowError` can be a
  last-resort boundary, but it should not replace depth budgeting.

## 4. Structural equality on a mutable AST remains a public footgun

`Expression.equals`/`hashCode` are structural, while `args`, `set`, parent pointers, and
type annotations are mutable. FQ-26 correctly fixed the internal identity-key uses, but
external callers can still write:

```kotlin
val map = mutableMapOf<Expression, Value>(node to value)
node.set("this", somethingElse)
map[node] // null
```

Two structurally equal nodes also hash expensively through their subtrees, and
mutations invalidate keys. Internal identity-sensitive code largely uses `IdentityKey`
or `IdentityHashMap`, which is the right approach.

This is difficult to eliminate while preserving SQLGlot semantics, and changing
`equals` to identity would break established behavior. I would therefore treat it as an
**API contract and enforcement task**, not a rewrite:

- Document that `Expression` must not be used as a mutable map/set key.
- Consider exposing a supported identity-key helper rather than leaving every consumer
  to discover `IdentityKey`.
- Audit public API entry points where caller-provided expressions are stored across
  mutations.

Relatedly, SQL-text-reachable optimizer failures still do not all use the documented
exception hierarchy; the already-noted `SELECT * FROM mystery GROUP BY 1` path throwing
a plain `IllegalStateException` is an example. A single documented error boundary would
improve all the higher-level APIs.

## Strategic risks to track, but not call defects

### Corpus parity is strong, but not complete

`corpus-policy.json` explicitly defers 2,657 named-dialect identity assertions and 1,498
base transpile directions because no assertion consumer executes them. The reviewed
known-failure ledgers are much better than silently skipped tests, and I would not
characterize this as hidden breakage. But “all gates green” should not be read as “the
upstream fixture corpus is fully executed.”

The larger long-term exposure is Brikk-native functionality: DuckDB 2.0, ClickHouse
semantic inference, DataFusion, Spice, pipe lowering, and certification have no
upstream oracle. Their protection depends on native-engine evidence, which is more
expensive and, in some configurations, optional or environment-dependent. That is
where future correctness regressions are most likely despite a green SQLGlot parity
suite.

### The sync burden is now in the hand-maintained core

Generating the ~1,050-class AST and checking `argTypes` exactly is an excellent solution
for the catalog. The harder part remains the roughly 17,000 lines of handwritten
`Parser.kt` and `Generator.kt`, plus dialect subclasses. The ledger tooling makes
refreshes reviewable; it does not make them cheap.

I would keep the shape and provenance comments rather than fragmenting these files for
aesthetics. The most valuable investment is further automation around *coverage and
drift reporting*, not structural refactoring.

### “Multiplatform later” is not entirely free

Core source imports `java.util.IdentityHashMap` and uses `System.identityHashCode` in a
few common-source files. That is fine while artifacts are JVM-only, as the module
configuration explicitly states. But it means restoring other targets is not just a
build-configuration change. If multiplatform remains a real goal, use
`Expression.objectId` or common-Kotlin identity wrappers now and prevent new `java.*`
dependencies in common source.

## What I would not change

- Do not replace `Args` with a fully typed/sealed hierarchy solely for elegance; it
  would substantially raise the cost of following upstream.
- Do not split `Parser.kt`/`Generator.kt` merely to reduce file size.
- Do not make the AST immutable across the board.
- Do not remove the known-failure ledger machinery. It is one of the project's
  strongest safeguards, provided deferrals remain visible and periodically revisited.

In short: the port strategy is not the major flaw. Address **source provenance,
diagnostic-losing defaults, and stack exhaustion**, then keep the existing discipline
around everything else.
