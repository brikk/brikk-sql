package dev.brikk.house.sql.ast

import dev.brikk.house.sql.generator.UnsupportedError
import dev.brikk.house.sql.dialects.Dialect
import dev.brikk.house.sql.dialects.Dialects
import dev.brikk.house.sql.optimizer.OptimizeError
import dev.brikk.house.sql.optimizer.Scope
import dev.brikk.house.sql.optimizer.buildScope
import dev.brikk.house.sql.optimizer.normalizeIdentifiers
import dev.brikk.house.sql.optimizer.walkInScope

// Explicit imports shield the kotlin builtins from same-package expression classes.
import kotlin.String
import kotlin.collections.List
import kotlin.collections.MutableList

/**
 * Explicit pipe-syntax desugaring: rewrites every [PipeQuery] in the tree into the
 * `WITH __tmpN AS (...)` CTE chain sqlglot's parser would have produced directly.
 *
 * This is a direct port of the desugar semantics in reference/sqlglot/sqlglot/parser.py
 * (`_build_pipe_cte` and the `_parse_pipe_syntax_*` methods, ~9869-10061), operating on
 * brikk's first-class stage nodes post-parse instead of on the token stream, with
 * SELECT/DISTINCT/WHERE input boundaries where merging would change rows or bindings:
 *
 *  - stages that mutate the current Select in place: WHERE (AND-merge), ORDER BY
 *    (replace, not append), LIMIT/OFFSET (checked row-slice composition), DISTINCT,
 *    TABLESAMPLE, JOIN;
 *  - stages that wrap into CTEs: SELECT, AGGREGATE, EXTEND, AS (user alias), set
 *    operations, PIVOT/UNPIVOT;
 *  - head normalization: Subquery / FROM-less heads become `SELECT * FROM (...)`.
 *
 * The extended GoogleSQL operators (NO sqlglot counterpart; hand-derived from
 * reference/googlesql/docs/pipe-syntax.md) desugar as:
 *
 *  - SET (~664)    -> CTE + `SELECT * REPLACE (expr AS col, ...)`;
 *  - DROP (~713)   -> CTE + `SELECT * EXCEPT (col, ...)`;
 *  - RENAME (~763) -> CTE + `SELECT * RENAME (old AS new, ...)`;
 *  - CALL (~1323)  -> the input query becomes the TVF's first table argument:
 *                     `SELECT * FROM f((<input>), args...)`;
 *  - WINDOW (~2361)-> EXTEND-like CTE + `SELECT *, w AS a, ...`.
 *
 * The star EXCEPT/REPLACE/RENAME modifiers are BigQuery-isms: for engines without
 * them, qualify()'s star expansion resolves them to explicit column lists when a
 * schema is available (shape/SqlFragment.toStandardSql(expandStars=true) and
 * shape/expandStarModifiers).
 *
 * The `__tmp{N}` counter is per top-level statement and follows sqlglot's parse-order
 * numbering: a stage's nested subpipelines are desugared before the stage itself builds
 * its CTEs, and the pipeline head before any stage.
 */
fun desugarPipes(expression: Expression, copy: kotlin.Boolean = true): Expression =
    desugarPipes(expression, Dialects.BASE, copy)

/** Uses the input dialect's identifier rules for namespace proofs; preserves SQL spelling. */
fun desugarPipes(expression: Expression, dialect: Dialect, copy: kotlin.Boolean = true): Expression =
    desugarPipes(expression, dialect, copy, refused = null)

/**
 * With [refused], lowers leniently for editor scopes what execution refuses: an input boundary
 * that cannot keep its namespaces drops them, so old qualifiers stop resolving (a scope finding of
 * its own); a slice that is no plain literal and a qualified RENAME source lower as written and
 * are reported to [refused] with the stage and execution's reason.
 */
internal fun desugarPipes(
    expression: Expression,
    dialect: Dialect,
    copy: kotlin.Boolean,
    refused: ((stage: Expression, message: String) -> Unit)?,
    checkCanceled: () -> Unit = {},
): Expression {
    val root = if (copy) expression.copy() else expression
    // sqlglot: Parser._pipe_cte_counter (per-statement)
    val counter = PipeCteCounter(root.findAll(Table::class, TableAlias::class)
        .flatMap { listOf(it.name.lowercase(), it.alias.lowercase()) }.toSet(), dialect, refused, checkCanceled)
    return desugarNode(root, counter)
}

private class PipeCteCounter(
    val takenNames: kotlin.collections.Set<String>,
    val dialect: Dialect,
    val refused: ((Expression, String) -> Unit)?,
    val checkCanceled: () -> Unit,
) {
    var n: Int = 0
    val lenient: kotlin.Boolean get() = refused != null
}

private fun desugarNode(node: Expression, counter: PipeCteCounter): Expression {
    if (node is PipeQuery) return desugarPipeQuery(node, counter).also { it.syntaxOrigin = node.syntaxOrigin }
    desugarChildren(node, counter)
    return node
}

/**
 * Desugars nested PipeQueries in arg-insertion order (approximates parse order). Iterative, so a
 * long expression chain (thousands of ANDs) does not exhaust the stack; only pipe nesting recurses.
 */
private fun desugarChildren(node: Expression, counter: PipeCteCounter) {
    class Slot(val node: Expression, val parent: Expression, val key: String, val index: Int?)
    val pending = ArrayDeque<Slot>()
    fun pushChildren(parent: Expression) {
        val children = ArrayList<Slot>()
        for ((key, value) in parent.args.entries) {
            if (value is Expression) children += Slot(value, parent, key, null)
            else if (value is List<*>) value.forEachIndexed { i, item -> if (item is Expression) children += Slot(item, parent, key, i) }
        }
        for (child in children.asReversed()) pending.addLast(child)
    }
    pushChildren(node)
    var visited = 0
    while (pending.isNotEmpty()) {
        if (++visited % 1024 == 0) counter.checkCanceled()
        val slot = pending.removeLast()
        if (slot.node !is PipeQuery) {
            pushChildren(slot.node)
            continue
        }
        val desugared = desugarNode(slot.node, counter)
        if (slot.index == null) slot.parent.set(slot.key, desugared) else slot.parent.set(slot.key, desugared, index = slot.index)
    }
}

// sqlglot: Parser._parse_pipe_syntax_query (head normalization + stage loop)
private fun desugarPipeQuery(pipeQuery: PipeQuery, counter: PipeCteCounter): Expression {
    var query = desugarNode(pipeQuery.thisArg as Expression, counter)

    if (query is Subquery) {
        query = selectStarFrom(query)
    }

    if (query.args["from_"] == null) {
        query = selectStarFrom(Subquery(args("this" to query)))
    }

    for (stage in pipeQuery.expressionsArg) {
        counter.checkCanceled()
        stage as Expression
        // A stage's nested subpipelines were parsed (and therefore numbered) before the
        // stage's own CTEs — desugar them first to reproduce sqlglot's __tmpN order.
        desugarChildren(stage, counter)
        query = applyPipeStage(query, stage, counter)
    }

    return query
}

// sqlglot: Parser._build_pipe_cte
private fun buildPipeCte(
    query: Expression,
    expressions: List<Expression>,
    counter: PipeCteCounter,
    aliasCte: TableAlias? = null,
): Select {
    val newCte: TableAlias = aliasCte ?: run {
        do { counter.n += 1 } while ("__tmp${counter.n}" in counter.takenNames)
        TableAlias(args("this" to Identifier(args("this" to "__tmp${counter.n}", "quoted" to false))))
    }

    val ctes = (query.args["with_"] as? With)?.also { it.pop() }

    // sqlglot: exp.select(*expressions, copy=False).from_(new_cte, copy=False). A string
    // cte name parses to a Table; a TableAlias instance is used verbatim (From(this=alias)).
    val fromThis: Expression = if (aliasCte != null) {
        aliasCte.copy()
    } else {
        Table(args("this" to (newCte.thisArg as Expression).copy()))
    }
    val newSelect = Select(
        args(
            "expressions" to expressions.toMutableList(),
            "from_" to From(args("this" to fromThis)),
        )
    )
    if (ctes != null) newSelect.set("with_", ctes)

    // sqlglot: new_select.with_(new_cte, as_=query, copy=False)
    val cte = CTE(args("this" to query, "alias" to newCte))
    val with_ = newSelect.args["with_"] as? With
    if (with_ == null) {
        newSelect.set("with_", With(args("expressions" to mutableListOf<Expression>(cte))))
    } else {
        with_.append("expressions", cte)
    }

    return newSelect
}

private fun applyPipeStage(input: Expression, stage: Expression, counter: PipeCteCounter): Expression {
    var query = input
    val star = query.expressionsArg.singleOrNull() as? Star
    var hasNestedQuery = false
    val stageColumns = when (stage) {
        is PipeWhere, is PipeOrderBy -> walkInScope(stage.thisArg as Expression).filter {
            if (it is Query || it is CTE) hasNestedQuery = true
            it is Column
        }.toList()
        else -> stage.expressionsArg.filterIsInstance<Expression>()
    }
    val directProjection = (star != null && star.args.values.all {
        it == null || it == false || (it is List<*> && it.isEmpty())
    }) || (
        !hasNestedQuery &&
            query.expressionsArg.all { it is Column && !it.isStar } &&
            // A qualified name reads an old namespace, which a projection's output no longer has.
            stageColumns.all { it is Column && it.table.isEmpty() && it in query.expressionsArg }
        )
    val positionalOrder = (query.args["order"] as? Order)?.expressionsArg.orEmpty().any {
        ((it as? Ordered)?.thisArg as? Expression)?.unnest()?.isInt == true
    }
    // brikk extension: projection, deduplication and filtering consume the previous stage's rows,
    // not its FROM clause. Keep prior row selection and projected aliases intact.
    if ((stage is PipeSelect || stage is PipeDistinct || stage is PipeWhere) && (
            listOf("limit", "offset", "distinct", "group", "having", "qualify").any { query.args[it] != null } ||
                (stage is PipeSelect && (!directProjection || positionalOrder)) ||
                (stage is PipeWhere && !directProjection)
            ) || stage is PipeOrderBy && (!directProjection || query.args["limit"] != null || query.args["offset"] != null)) {
        query = pipeInputCte(query, stage, counter)
    }
    if (needsWholeRows(query, stage)) query = wholeRowInput(query, stage, counter)
    return when (stage) {
        // sqlglot: Parser._parse_pipe_syntax_select
        is PipeSelect -> {
            if (stage.args["distinct"] != null) {
                query.set("distinct", stage.args["distinct"])
                // Explicit DISTINCT replaces any preserved SELECT ALL on the head.
                val modifiers = query.args["operation_modifiers"] as? List<*>
                if (modifiers != null) {
                    query.set("operation_modifiers", modifiers.filterNot { it is Var && it.name == "ALL" })
                }
            }
            query.set("expressions", stage.args["expressions"])
            buildPipeCte(query, listOf(Star()), counter)
        }

        // sqlglot: Parser._parse_pipe_syntax_extend
        is PipeExtend -> {
            val exprs = mutableListOf<Expression>(Star())
            for (e in stage.expressionsArg) exprs.add(e as Expression)
            query.set("expressions", exprs)
            buildPipeCte(query, listOf(Star()), counter)
        }

        // sqlglot: PIPE_SYNTAX_TRANSFORM_PARSERS["AS"]
        is PipeAs -> buildPipeCte(query, listOf(Star()), counter, aliasCte = stage.args["alias"] as TableAlias)

        // sqlglot: PIPE_SYNTAX_TRANSFORM_PARSERS["WHERE"] — query.where(...) AND-merges
        is PipeWhere -> {
            val where = stage.thisArg as Where
            val existing = query.args["where"] as? Where
            if (existing == null) {
                query.set("where", where)
            } else {
                existing.set(
                    "this",
                    and_(existing.thisArg as Expression, where.thisArg as Expression),
                )
            }
            query
        }

        // sqlglot: PIPE_SYNTAX_TRANSFORM_PARSERS["ORDER BY"] — replace, not append
        is PipeOrderBy -> {
            query.set("order", stage.thisArg)
            query
        }

        // A combined LIMIT/OFFSET skips rows of the input before taking its limit.
        is PipeLimit -> {
            lenientSlice(query, stage, counter) {
                val limit = stage.thisArg as? Limit
                    ?: throw UnsupportedError("Pipe LIMIT requires a non-negative signed 64-bit integer literal")
                applyPipeOffset(query, stage.args["offset"] as? Offset, limit)
            }
            query
        }

        is PipeOffset -> {
            lenientSlice(query, stage, counter) { applyPipeOffset(query, stage.thisArg as? Offset) }
            query
        }

        // sqlglot: PIPE_SYNTAX_TRANSFORM_PARSERS["DISTINCT"] — query.distinct(copy=False)
        is PipeDistinct -> {
            query.set("distinct", Distinct())
            val modifiers = query.args["operation_modifiers"] as? List<*>
            if (modifiers != null) query.set("operation_modifiers", modifiers.filterNot { it is Var && it.name == "ALL" })
            query
        }

        // sqlglot: Parser._parse_pipe_syntax_tablesample
        is PipeTableSample -> {
            val sample = stage.thisArg
            val with_ = query.args["with_"] as? With
            if (with_ != null) {
                val lastCte = with_.expressionsArg.last() as CTE
                (lastCte.thisArg as Expression).set("sample", sample)
            } else {
                query.set("sample", sample)
            }
            query
        }

        // sqlglot: Parser._parse_pipe_syntax_pivot
        is PipePivot, is PipeUnpivot -> {
            val from = query.args["from_"] as? From
            if (from != null) {
                (from.thisArg as Expression).set("pivots", stage.args["expressions"])
            }
            buildPipeCte(query, listOf(Star()), counter)
        }

        // sqlglot: Parser._parse_pipe_syntax_join
        is PipeJoin -> {
            if (query is Select) query.append("joins", stage.thisArg)
            query
        }

        // sqlglot: Parser._parse_pipe_syntax_aggregate
        is PipeAggregate -> {
            var q: Expression = query
            q = applyAggregateGroupOrderBy(q, stage.expressionsArg, groupByExists = false)
            val group = stage.args["group"] as? List<*>
            if (group != null) {
                q = applyAggregateGroupOrderBy(q, group, groupByExists = true)
            }
            buildPipeCte(q, listOf(Star()), counter)
        }

        // googlesql: pipe SET (docs/pipe-syntax.md ~664) — NO sqlglot counterpart.
        // `|> SET col = expr, ...` replaces the column's value keeping its position,
        // exactly Star.replace semantics: CTE the input and select
        // `SELECT * REPLACE (expr AS col, ...)` from it.
        is PipeSet -> {
            val replaceList = stage.expressionsArg.map { assignment ->
                assignment as EQ
                val target = assignment.thisArg as Expression
                val alias = ((target as? Column)?.thisArg as? Identifier ?: target as? Identifier)?.copy()
                    ?: toIdentifier(target.name)
                Alias(
                    args(
                        "this" to assignment.expressionArg,
                        "alias" to alias,
                    )
                ) as Expression
            }
            // New values may read the input by its name: FROM t e |> SET a = e.a + 1.
            val namespace = if (stage.findAll<Column>().any { it.table.isNotEmpty() }) keptNamespace(query, stage, counter) else null
            buildPipeCte(
                query,
                listOf(Star(args("replace" to replaceList.toMutableList()))),
                counter,
            ).also { replaced ->
                if (namespace != null) ((replaced.args["from_"] as From).thisArg as Table).set("alias", TableAlias(args("this" to namespace.copy())))
            }
        }

        // googlesql: pipe DROP (docs/pipe-syntax.md ~713) — NO sqlglot counterpart.
        // `|> DROP col, ...` ≡ `SELECT * EXCEPT (col, ...)` from the CTE'd input.
        is PipeDrop -> buildPipeCte(
            query,
            listOf(Star(args("except_" to stage.expressionsArg.toMutableList()))),
            counter,
        )

        // googlesql: pipe RENAME (docs/pipe-syntax.md ~763) — NO sqlglot counterpart.
        // `|> RENAME old AS new, ...` ≡ `SELECT * RENAME (old AS new, ...)` from the
        // CTE'd input (the stage's Alias elements are exactly Star.rename's shape).
        is PipeRename -> {
            for (rename in stage.expressionsArg) {
                val alias = rename as? Alias
                val column = alias?.thisArg as? Column
                if (alias == null || column == null || column.thisArg !is Identifier || alias.args["alias"] !is Identifier ||
                    column.table.isNotEmpty() || column.db.isNotEmpty() || column.catalog.isNotEmpty()) {
                    val message = "Pipe RENAME requires unqualified source and target column identifiers"
                    counter.refused?.invoke(stage, message) ?: throw UnsupportedError(message)
                }
            }
            val renamed = buildPipeCte(query, listOf(Star(args("rename" to stage.expressionsArg.toMutableList()))), counter)
            // Later filters, projections and joins refer to the renamed output,
            // not to the FROM clause beneath the modified star.
            buildPipeCte(renamed, listOf(Star()), counter)
        }

        // googlesql: pipe CALL (docs/pipe-syntax.md ~1323) — NO sqlglot counterpart.
        // The pipe input becomes the TVF's FIRST TABLE ARGUMENT (spec: "The first table
        // argument comes from the input table and must be omitted in the arguments"):
        // `x |> CALL f(a, b) AS t` ≡ `SELECT * FROM f((<x>), a, b) AS t`.
        //
        // The call lands in table position as an unresolved function (Anonymous) — the
        // same shape SqlFragment's slot mechanism keys on, so a CALLed function that is
        // unknown to the dialect becomes a tableSlots candidate. That is desirable:
        // callers can bind the TVF's output shape like any other table-valued input.
        is PipeCall -> {
            // Keep the CTE chain flat, like buildPipeCte: hoist the input's WITH onto
            // the new enclosing select.
            val ctes = (query.args["with_"] as? With)?.also { it.pop() }

            val call = stage.thisArg as Expression
            val callArgs = mutableListOf<Expression>(Subquery(args("this" to query)))
            for (arg in call.expressionsArg) callArgs.add(arg as Expression)
            call.set("expressions", callArgs)

            val table = Table(args("this" to call, "alias" to stage.args["alias"]))
            val newSelect = Select(
                args(
                    "expressions" to mutableListOf<Expression>(Star()),
                    "from_" to From(args("this" to table)),
                )
            )
            if (ctes != null) newSelect.set("with_", ctes)
            newSelect
        }

        // googlesql: pipe WINDOW (docs/pipe-syntax.md ~2361, deprecated alias of EXTEND
        // for window functions) — NO sqlglot counterpart. EXTEND-like: append the window
        // projections after `*`, then CTE.
        is PipeWindow -> {
            val exprs = mutableListOf<Expression>(Star())
            for (e in stage.expressionsArg) exprs.add(e as Expression)
            query.set("expressions", exprs)
            buildPipeCte(query, listOf(Star()), counter)
        }

        // sqlglot: Parser._parse_pipe_syntax_set_operator
        is PipeSetOperation -> {
            var q: Expression = buildPipeCte(query, listOf(Star()), counter)
            val ctes = (q.args["with_"] as? With)?.also { it.pop() }

            for (setop in stage.expressionsArg) {
                q = makeSetOperation(stage, q, setop as Expression)
            }
            if (ctes != null) q.set("with_", ctes)

            buildPipeCte(q, listOf(Star()), counter)
        }

        else -> error("Unknown pipe stage node: ${stage::class.simpleName}")
    }
}

private fun pipeInputCte(query: Expression, stage: Expression, counter: PipeCteCounter): Select {
    val (namespace, rankingOrder) = try {
        pipeInputBoundary(query, stage, counter)
    } catch (e: UnsupportedError) {
        if (!counter.lenient) throw e
        null to null
    }
    val outer = buildPipeCte(query, listOf(Star()), counter)
    // Retain the single input namespace, including references inside correlated
    // stage expressions, without stripping qualifiers or changing source positions.
    if (namespace != null) {
        ((outer.args["from_"] as From).thisArg as Table).set("alias", TableAlias(args("this" to namespace.copy())))
    }
    // Ranking still needs the input order; the original stays with its restriction.
    if (rankingOrder != null) outer.set("order", rankingOrder)
    return outer
}

/**
 * The input namespace a boundary preserves and the ranking order DISTINCT ON keeps, or why it cannot.
 *
 * [references] holds the stage's column references that must still resolve past the boundary.
 * With [wholeRows] (a stage reading whole rows: JOIN, AGGREGATE, EXTEND, ...) the input may span
 * several sources or repeat a name: only a qualifier the boundary cannot keep is refused.
 */
private fun pipeInputBoundary(
    query: Expression,
    stage: Expression,
    counter: PipeCteCounter,
    references: Expression = stage,
    wholeRows: kotlin.Boolean = false,
): Pair<Identifier?, Expression?> {
    val operation = when (stage) {
        is PipeWhere -> "WHERE"
        is PipeOrderBy -> "ORDER BY"
        is PipeSelect, is PipeDistinct -> "SELECT/DISTINCT"
        else -> stage::class.simpleName.orEmpty().removePrefix("Pipe").uppercase()
    }
    fun bindingName(identifier: kotlin.Any?): String? = (identifier as? Identifier)?.let {
        normalizeIdentifiers(it.copy(), dialect = counter.dialect).name
    }
    val projections = query.expressionsArg.filterIsInstance<Expression>()
    val hasStar = projections.any { (it is Star || it is Column || it is Dot) && it.isStar }
    val inputScope = pipeScope(query, counter.dialect)
    val rowsetName = try {
        val references = inputScope.references
        // A reference absent from selectedSources means ownership is incomplete,
        // not that the unregistered source (e.g. an attached lateral) is harmless.
        references.singleOrNull()?.first?.takeIf { inputScope.selectedSources.keys == setOf(it) }
    } catch (error: OptimizeError) {
        throw UnsupportedError("Cannot preserve pipe input namespaces: ${error.message}")
    }
    val singleRowset = rowsetName != null
    if (!singleRowset && hasStar && !wholeRows) {
        throw UnsupportedError("Cannot preserve a pipe $operation input boundary over multiple or unresolved source namespaces and stars; project uniquely named input columns first")
    }
    if (!wholeRows && !hasStar && (projections.any { it.outputName.isEmpty() } ||
            projections.map { it.outputName.lowercase() }.toSet().size != projections.size)) {
        throw UnsupportedError("Pipe $operation input boundaries require uniquely named input columns; add explicit aliases")
    }

    val source = (query.args["from_"] as? From)?.thisArg as? Expression
    val sourceAlias = (source?.args?.get("alias") as? TableAlias)?.thisArg as? Identifier
        ?: if (source is Table || source is TableAlias) source.thisArg as? Identifier else null
    val projection = projections.singleOrNull()
    val fullStar = when {
        projection is Star -> projection
        projection is Column && bindingName(projection.args["table"]) == bindingName(sourceAlias) &&
            projection.db.isEmpty() && projection.catalog.isEmpty() -> projection.thisArg as? Star
        else -> null
    }
    val wholeRowset = fullStar != null && fullStar.args.values.all {
        it == null || it == false || (it is List<*> && it.isEmpty())
    }
    // Compare declarations in their original scope context: BigQuery preserves
    // qualified physical table case but folds alias/column identifiers separately.
    val scopedSource = (inputScope.expression.args["from_"] as? From)?.thisArg as? Expression
    val namespace = sourceAlias.takeIf { singleRowset && wholeRowset && scopedSource?.aliasOrName == rowsetName }
    val stageScope = pipeScope(Select(args("expressions" to listOf(references.copy()))), counter.dialect)
    val stageAnalysis = stageScope.expression.expressionsArg.single() as Expression
    val stageColumns = mutableListOf<Column>()
    // Scope.columns omits child-CTE correlations and stars. Inspect direct
    // references in every child scope, excluding bindings local to those scopes.
    for (scope in stageScope.traverse()) {
        for (reference in scope.columnIndex + scope.stars) {
            val owner = (reference as? Column)?.table ?: reference.find<Column>()?.table
            var current: Scope? = scope
            var local = false
            while (current != null && current !== stageScope) {
                if (current.references.any { (name, node) ->
                        name == owner || (node is Table && !owner.isNullOrEmpty() && bindingName(
                            (node.args["alias"] as? TableAlias)?.thisArg ?: node.thisArg
                        ) == owner)
                    }) {
                    local = true
                    break
                }
                current = current.parent
            }
            if (!local) {
                if (reference !is Column) throw UnsupportedError("Cannot preserve an unresolved compound star across a pipe input boundary; use explicit columns")
                stageColumns.add(reference)
            }
        }
    }
    if (stageColumns.any { it.db.isNotEmpty() || it.catalog.isNotEmpty() }) {
        throw UnsupportedError("Pipe $operation input boundaries require table aliases rather than database-qualified column references")
    }
    // Scope's table-name lookup cannot distinguish db1.t from db2.t. Check full
    // names in child queries before considering a multipart reference locally bound.
    for (col in stageAnalysis.findAll<Column>().filter { it.db.isNotEmpty() || it.catalog.isNotEmpty() }) {
        var ancestor = col.parent
        var local = false
        while (ancestor != null && ancestor !== stageAnalysis) {
            if (ancestor is Select && walkInScope(ancestor).filterIsInstance<Table>().any {
                    it.alias.isEmpty() && it.name == col.table && it.db == col.db && it.catalog == col.catalog
                }) {
                local = true
                break
            }
            ancestor = ancestor.parent
        }
        if (!local) throw UnsupportedError("Cannot preserve a correlated database-qualified reference across a pipe input boundary; use distinct table aliases")
    }
    if (stageColumns.any { it.table.isNotEmpty() && it.table != bindingName(namespace) }) {
        throw UnsupportedError("Cannot preserve source-qualified references across this pipe input boundary; use explicit output names or give the whole rowset a pipe AS alias")
    }

    val rankingOrder = if ((stage.args["distinct"] as? Distinct)?.args?.get("on") is Tuple) {
        (query.args["order"] as? Order)?.copy()?.also { order ->
            for (key in order.expressionsArg.filterIsInstance<Expression>()) {
                val value = if (key is Ordered) key.thisArg as Expression else key
                if (value.unnest().isInt) {
                    throw UnsupportedError("Pipe DISTINCT ON input boundaries require named ORDER BY expressions, not positional references")
                }
                val projected = if (value is Column && value.table.isEmpty()) {
                    projections.firstOrNull { !it.isStar && it.outputName == value.name }
                        ?: projections.firstOrNull { it.unalias() == value }
                } else projections.firstOrNull { it.unalias() == value }
                val identifier = if (!hasStar && projected != null) {
                    (projected.args["alias"] as? Identifier ?: projected.thisArg as? Identifier)?.copy()
                } else if (singleRowset && wholeRowset && value is Column &&
                    value.db.isEmpty() && value.catalog.isEmpty() &&
                    (value.table.isEmpty() || bindingName(value.args["table"]) == bindingName(namespace))) {
                    (value.thisArg as? Identifier)?.copy()
                } else null
                if (identifier == null) {
                    throw UnsupportedError("Pipe DISTINCT ON cannot preserve an ORDER BY expression across its input boundary; expose the computed sort key with a unique alias")
                }
                identifier.updatePositions(if (value is Column) value.thisArg as Expression else value)
                val bound = Column(args("this" to identifier))
                bound.updatePositions(value)
                value.replace(bound)
            }
        }
    } else null
    return namespace to rankingOrder
}

private fun pipeScope(expression: Expression, dialect: Dialect): Scope {
    // Namespaces come from the query's own clauses: copying its hoisted CTE chain as well would make
    // every boundary of a long pipe cost the whole chain.
    val ctes = expression.args["with_"] as? With
    val analysis = try {
        ctes?.let { expression.set("with_", null) }
        normalizeIdentifiers(expression.copy(), dialect = dialect)
    } finally {
        ctes?.let { expression.set("with_", it) }
    }
    // Pipe AS uses From(TableAlias) as a CTE reference, including inside scalar
    // stages. Adapt both input and consumer analysis without changing the public AST.
    for (from in analysis.findAll<From>()) {
        val alias = from.thisArg as? TableAlias ?: continue
        if ((alias.args["columns"] as? List<*>).isNullOrEmpty()) {
            from.set("this", Table(args("this" to (alias.thisArg as Expression).copy())))
        }
    }
    return try {
        buildScope(analysis) ?: throw UnsupportedError("Cannot determine pipe input namespaces")
    } catch (error: OptimizeError) {
        throw UnsupportedError("Cannot determine pipe input namespaces: ${error.message}")
    }
}

private fun Expression.isPlainStar(): kotlin.Boolean {
    val star = expressionsArg.singleOrNull() as? Star ?: return false
    return star.args.values.all { it == null || it == false || (it is List<*> && it.isEmpty()) }
}

/**
 * brikk extension: whether [stage], which rewrites [query]'s projection or FROM clause in place,
 * must instead read [query]'s finished rows: after a projection that is not a plain `*` (a
 * SELECT-first head, a SET or DROP star), or after clauses that would otherwise apply later
 * (an aggregate or window over a LIMIT, a JOIN or PIVOT after DISTINCT, WHERE or ORDER BY).
 * A WHERE or ORDER BY merged below a JOIN would apply to the joined rows: an outer join's
 * null-extended rows are lost, ordering leaks past the join, and unqualified names may meet the
 * joined relation's. PIVOT and UNPIVOT can also consume the columns an input ORDER BY references.
 */
private fun needsWholeRows(query: Expression, stage: Expression): kotlin.Boolean {
    val shaped = listOf("limit", "offset", "distinct", "group", "having", "qualify").any { query.args[it] != null }
    return when (stage) {
        // EXTEND is per row, unless a window function reads the rows a slice or grouping left.
        is PipeExtend -> !query.isPlainStar() || query.args["distinct"] != null ||
            shaped && stage.expressionsArg.any { it is Expression && it.find<Window>() != null }
        is PipeWindow -> !query.isPlainStar() || shaped
        // The input ordering must not become an ORDER BY on the aggregate's output columns.
        is PipeAggregate -> !query.isPlainStar() || shaped || query.args["order"] != null
        is PipeJoin -> !query.isPlainStar() || shaped || query.args["where"] != null || query.args["order"] != null
        is PipePivot, is PipeUnpivot -> !query.isPlainStar() || shaped || query.args["where"] != null ||
            query.args["order"] != null || !(query.args["joins"] as? List<*>).isNullOrEmpty() ||
            !(query.args["laterals"] as? List<*>).isNullOrEmpty()
        else -> false
    }
}

private fun wholeRowInput(query: Expression, stage: Expression, counter: PipeCteCounter): Select {
    val namespace = keptNamespace(query, stage, counter)
    val outer = buildPipeCte(query, listOf(Star()), counter)
    if (namespace != null) ((outer.args["from_"] as From).thisArg as Table).set("alias", TableAlias(args("this" to namespace.copy())))
    return outer
}

/**
 * The namespace a whole-row boundary before [stage] keeps, by WHERE's rule (a single source,
 * aliased or a bare table, read whole); a stage qualifying by any other old namespace is refused,
 * or in a lenient lowering loses it.
 */
private fun keptNamespace(query: Expression, stage: Expression, counter: PipeCteCounter): Identifier? = try {
    pipeInputBoundary(query, stage, counter, references = stageReferences(stage), wholeRows = true).first
} catch (e: UnsupportedError) {
    if (!counter.lenient) throw e
    null
}

/** The part of [stage] whose columns read the stage's input: a JOIN's condition, without the joined relation's own columns. */
private fun stageReferences(stage: Expression): Expression {
    val join = (stage as? PipeJoin)?.thisArg as? Join ?: return stage
    val condition = (join.args["on"] as? Expression)?.copy() ?: return Null()
    val joined = (join.thisArg as? Expression)?.aliasOrName?.lowercase()
    if (condition is Column) return if (condition.table.lowercase() == joined) Null() else condition
    for (column in condition.findAll<Column>().toList()) {
        if (column.table.isNotEmpty() && column.table.lowercase() == joined) column.replace(Null())
    }
    return condition
}

/** Slices change rows, not scopes: a lenient lowering keeps a slice it cannot compose as written. */
private inline fun lenientSlice(query: Expression, stage: Expression, counter: PipeCteCounter, compose: () -> Unit) {
    try {
        compose()
    } catch (e: UnsupportedError) {
        val refused = counter.refused ?: throw e
        refused(stage, e.message.orEmpty())
        (stage.thisArg as? Expression)?.let { query.set(if (it is Offset) "offset" else "limit", it) }
        (stage.args["offset"] as? Offset)?.let { query.set("offset", it) }
    }
}

/** Compose row slices, applying the stage's offset before its optional limit. */
private fun applyPipeOffset(query: Expression, offset: Offset?, limit: Limit? = null) {
    val currentLimit = query.args["limit"] as? Expression
    val currentOffset = query.args["offset"] as? Expression
    val currLimit = pipePaginationValue(currentLimit)
    val currOffset = pipePaginationValue(currentOffset) ?: 0L
    val nextLimit = pipePaginationValue(limit)
    val commaOffset = limit?.args?.get("offset") as? Expression
    if (commaOffset != null && offset != null) {
        throw UnsupportedError("Pipe LIMIT cannot combine comma and OFFSET forms")
    }
    if (currentLimit?.args?.get("offset") != null) {
        throw UnsupportedError("Pipe pagination requires a normalized input LIMIT/OFFSET")
    }
    val nextOffset = offset ?: commaOffset?.let {
        Offset(args("expression" to it.copy())).also { clause -> clause.updatePositions(it) }
    }
    val skip = pipePaginationValue(nextOffset) ?: 0L

    // Validate even empty slices and limits that would lose the minimum comparison.
    checkedPipePaginationSum(currOffset, currLimit ?: 0L)
    checkedPipePaginationSum(skip, nextLimit ?: 0L)
    val totalOffset = checkedPipePaginationSum(currOffset, skip)
    val remaining = currLimit?.let { (it - skip).coerceAtLeast(0L) }
    val limitSource = if (nextLimit != null && (remaining == null || nextLimit <= remaining)) limit else currentLimit
    val totalLimit = nextLimit?.let { minOf(it, remaining ?: it) } ?: remaining
    checkedPipePaginationSum(totalOffset, totalLimit ?: 0L)

    // Copy the contributing nodes so arithmetic retains their comments and positions.
    if (limitSource != null && totalLimit != null) {
        val merged = limitSource.copy()
        merged.set("offset", null)
        merged.set("expression", (limitSource.expressionArg as Literal).copy().also {
            it.set("this", totalLimit.toString())
        })
        query.set("limit", merged)
    }
    if (nextOffset != null) {
        val merged = nextOffset.copy()
        merged.set("expression", (nextOffset.expressionArg as Literal).copy().also {
            it.set("this", totalOffset.toString())
        })
        query.set("offset", merged)
    }
}

private fun pipePaginationValue(clause: Expression?): Long? {
    if (clause == null) return null
    if ((clause !is Limit && clause !is Offset) || clause.args["limit_options"] != null ||
        clause.expressionsArg.isNotEmpty()) {
        throw UnsupportedError("Pipe LIMIT/OFFSET only supports plain literal row counts without modifiers")
    }
    return literalLong(clause.expressionArg)
}

private fun checkedPipePaginationSum(left: Long, right: Long): Long {
    if (right > Long.MAX_VALUE - left) {
        throw UnsupportedError("Pipe LIMIT/OFFSET arithmetic exceeds the signed 64-bit integer range")
    }
    return left + right
}

// sqlglot: Parser._parse_pipe_syntax_aggregate_group_order_by
private fun applyAggregateGroupOrderBy(
    query: Expression,
    elements: List<kotlin.Any?>,
    groupByExists: kotlin.Boolean,
): Expression {
    val aggregatesOrGroups = mutableListOf<Expression>()
    val orders = mutableListOf<Expression>()

    for (element in elements) {
        element as Expression
        val this_: Expression
        if (element is Ordered) {
            val inner = element.thisArg as Expression
            this_ = inner
            val orderTarget = if (inner is Alias) inner.args["alias"] else inner
            element.set("this", if (orderTarget is Expression) orderTarget.copy() else orderTarget)
            orders.add(element)
        } else {
            this_ = element
        }
        aggregatesOrGroups.add(this_)
    }

    if (groupByExists) {
        val newExprs = mutableListOf<Expression>()
        newExprs.addAll(aggregatesOrGroups)
        for (e in query.expressionsArg) newExprs.add(e as Expression)
        query.set("expressions", newExprs)

        // sqlglot: .group_by(*[projection.args.get("alias", projection) ...], copy=False)
        val groupExprs = aggregatesOrGroups.mapTo(mutableListOf()) { ((it.args["alias"] ?: it) as Expression).copy() }
        query.set("group", Group(args("expressions" to groupExprs)))
    } else {
        query.set("expressions", aggregatesOrGroups)
    }

    if (orders.isNotEmpty()) {
        query.set("order", Order(args("expressions" to orders)))
    }

    return query
}

// sqlglot: Query.union/except_/intersect with **first_setop.args
private fun makeSetOperation(stage: PipeSetOperation, left: Expression, right: Expression): SetOperation {
    val operationArgs = args(
        "this" to left,
        "expression" to right,
        "distinct" to stage.args["distinct"],
        "by_name" to stage.args["by_name"],
        "side" to stage.args["side"],
        "kind" to stage.args["kind"],
        "on" to (stage.args["on"] as? List<*>)?.toMutableList(),
    )
    return when (stage.thisArg as String) {
        "UNION" -> Union(operationArgs)
        "EXCEPT" -> Except(operationArgs)
        else -> Intersect(operationArgs)
    }
}

/** sqlglot: exp.and_(a, b) — Connector operands get wrapped in Paren. */
private fun and_(left: Expression, right: Expression): And =
    And(args("this" to wrapConnector(left), "expression" to wrapConnector(right)))

private fun wrapConnector(expression: Expression): Expression =
    if (expression is Connector) Paren(args("this" to expression)) else expression

/** No evaluation or coercion: only non-negative integer numeric literals can lower. */
private fun literalLong(value: kotlin.Any?): Long {
    val literal = value as? Literal
    val text = literal?.takeUnless { it.isString }?.thisArg as? String
    return text?.takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }?.toLongOrNull()
        ?: throw UnsupportedError("Pipe LIMIT/OFFSET requires a non-negative signed 64-bit integer literal")
}
