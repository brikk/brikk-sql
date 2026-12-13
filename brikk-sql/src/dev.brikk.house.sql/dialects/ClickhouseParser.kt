package dev.brikk.house.sql.dialects

import dev.brikk.house.sql.ast.BrikkMetaKeys
import dev.brikk.house.sql.ast.Alias
import dev.brikk.house.sql.ast.AlterModifySqlSecurity
import dev.brikk.house.sql.ast.And
import dev.brikk.house.sql.ast.Anonymous
import dev.brikk.house.sql.ast.AnonymousAggFunc
import dev.brikk.house.sql.ast.AnyValue
import dev.brikk.house.sql.ast.Apply
import dev.brikk.house.sql.ast.ApproxDistinct
import dev.brikk.house.sql.ast.Args
import dev.brikk.house.sql.ast.ArrayCompact
import dev.brikk.house.sql.ast.ArrayConcat
import dev.brikk.house.sql.ast.ArrayContains
import dev.brikk.house.sql.ast.ArrayDistinct
import dev.brikk.house.sql.ast.ArrayExcept
import dev.brikk.house.sql.ast.ArrayFilter
import dev.brikk.house.sql.ast.ArrayMax
import dev.brikk.house.sql.ast.ArrayMin
import dev.brikk.house.sql.ast.ArrayReverse
import dev.brikk.house.sql.ast.ArraySlice
import dev.brikk.house.sql.ast.ArraySum
import dev.brikk.house.sql.ast.AssumeColumnConstraint
import dev.brikk.house.sql.ast.AuthoredSyntax
import dev.brikk.house.sql.ast.CTE
import dev.brikk.house.sql.ast.Cast
import dev.brikk.house.sql.ast.CheckColumnConstraint
import dev.brikk.house.sql.ast.CityHash64
import dev.brikk.house.sql.ast.Column
import dev.brikk.house.sql.ast.ClickhouseStream
import dev.brikk.house.sql.ast.ClickhouseStreamCursor
import dev.brikk.house.sql.ast.ClickhouseLimitRange
import dev.brikk.house.sql.ast.ClickhouseLimitBy
import dev.brikk.house.sql.ast.ClickhouseAtLocal
import dev.brikk.house.sql.ast.ClickhouseCompoundInterval
import dev.brikk.house.sql.ast.ClickhouseFunctionSettings
import dev.brikk.house.sql.ast.ClickhouseNativeType
import dev.brikk.house.sql.ast.ClickhouseYear
import dev.brikk.house.sql.ast.ClickhouseStar
import dev.brikk.house.sql.ast.ClickhouseBuiltin
import dev.brikk.house.sql.ast.ClickhouseDatePart
import dev.brikk.house.sql.ast.Columns
import dev.brikk.house.sql.ast.CombinedAggFunc
import dev.brikk.house.sql.ast.CombinedParameterizedAgg
import dev.brikk.house.sql.ast.Connector
import dev.brikk.house.sql.ast.CosineDistance
import dev.brikk.house.sql.ast.CountIf
import dev.brikk.house.sql.ast.CurrentDatabase
import dev.brikk.house.sql.ast.CurrentSchemas
import dev.brikk.house.sql.ast.CurrentVersion
import dev.brikk.house.sql.ast.DType
import dev.brikk.house.sql.ast.DataType
import dev.brikk.house.sql.ast.DateAdd
import dev.brikk.house.sql.ast.DateDiff
import dev.brikk.house.sql.ast.DateSub
import dev.brikk.house.sql.ast.DateTrunc
import dev.brikk.house.sql.ast.DayOfWeekIso
import dev.brikk.house.sql.ast.BitwiseAndAgg
import dev.brikk.house.sql.ast.BitwiseOrAgg
import dev.brikk.house.sql.ast.BitwiseXorAgg
import dev.brikk.house.sql.ast.IsInf
import dev.brikk.house.sql.ast.WeekOfYear
import dev.brikk.house.sql.ast.YearOfWeekIso
import dev.brikk.house.sql.ast.DefinerProperty
import dev.brikk.house.sql.ast.Detach
import dev.brikk.house.sql.ast.Dot
import dev.brikk.house.sql.ast.EngineProperty
import dev.brikk.house.sql.ast.Escape
import dev.brikk.house.sql.ast.EuclideanDistance
import dev.brikk.house.sql.ast.Explode
import dev.brikk.house.sql.ast.Expression
import dev.brikk.house.sql.ast.Final
import dev.brikk.house.sql.ast.GenerateSeries
import dev.brikk.house.sql.ast.GroupConcat
import dev.brikk.house.sql.ast.ILike
import dev.brikk.house.sql.ast.Identifier
import dev.brikk.house.sql.ast.If
import dev.brikk.house.sql.ast.In
import dev.brikk.house.sql.ast.IndexColumnConstraint
import dev.brikk.house.sql.ast.JSONCast
import dev.brikk.house.sql.ast.JSONExtractScalar
import dev.brikk.house.sql.ast.JSONExtract
import dev.brikk.house.sql.ast.JSONPath
import dev.brikk.house.sql.ast.JSONPathKey
import dev.brikk.house.sql.ast.JSONPathRoot
import dev.brikk.house.sql.ast.JSONPathSubscript
import dev.brikk.house.sql.ast.JarowinklerSimilarity
import dev.brikk.house.sql.ast.Join
import dev.brikk.house.sql.ast.Lambda
import dev.brikk.house.sql.ast.Length
import dev.brikk.house.sql.ast.Levenshtein
import dev.brikk.house.sql.ast.Like
import dev.brikk.house.sql.ast.Limit
import dev.brikk.house.sql.ast.Literal
import dev.brikk.house.sql.ast.Ln
import dev.brikk.house.sql.ast.Log
import dev.brikk.house.sql.ast.MD5Digest
import dev.brikk.house.sql.ast.NestedJSONSelect
import dev.brikk.house.sql.ast.Not
import dev.brikk.house.sql.ast.OnCluster
import dev.brikk.house.sql.ast.Or
import dev.brikk.house.sql.ast.ParameterizedAgg
import dev.brikk.house.sql.ast.Paren
import dev.brikk.house.sql.ast.ParseDatetime
import dev.brikk.house.sql.ast.Partition
import dev.brikk.house.sql.ast.PartitionId
import dev.brikk.house.sql.ast.PartitionedByProperty
import dev.brikk.house.sql.ast.Placeholder
import dev.brikk.house.sql.ast.ProjectionDef
import dev.brikk.house.sql.ast.PropertyEQ
import dev.brikk.house.sql.ast.Quantile
import dev.brikk.house.sql.ast.Rand
import dev.brikk.house.sql.ast.RegexpExtract
import dev.brikk.house.sql.ast.RegexpLike
import dev.brikk.house.sql.ast.RegexpSplit
import dev.brikk.house.sql.ast.ReplacePartition
import dev.brikk.house.sql.ast.SHA2
import dev.brikk.house.sql.ast.Split
import dev.brikk.house.sql.ast.StrToDate
import dev.brikk.house.sql.ast.Struct
import dev.brikk.house.sql.ast.SubstringIndex
import dev.brikk.house.sql.ast.Table
import dev.brikk.house.sql.ast.TableAlias
import dev.brikk.house.sql.ast.TimeToStr
import dev.brikk.house.sql.ast.TimestampAdd
import dev.brikk.house.sql.ast.TimestampSub
import dev.brikk.house.sql.ast.TimestampTrunc
import dev.brikk.house.sql.ast.Transform
import dev.brikk.house.sql.ast.Trim
import dev.brikk.house.sql.ast.Tuple
import dev.brikk.house.sql.ast.Typeof
import dev.brikk.house.sql.ast.UtcTimestamp
import dev.brikk.house.sql.ast.Values
import dev.brikk.house.sql.ast.Var
import dev.brikk.house.sql.ast.VarMap
import dev.brikk.house.sql.ast.Window
import dev.brikk.house.sql.ast.Xor
import dev.brikk.house.sql.ast.args
import dev.brikk.house.sql.parser.BaseParserTables
import dev.brikk.house.sql.parser.ErrorLevel
import dev.brikk.house.sql.parser.Parser
import dev.brikk.house.sql.parser.Token
import dev.brikk.house.sql.parser.TokenType
import dev.brikk.house.sql.parser.TokenizerConfig
import dev.brikk.house.sql.parser.applyTimeUnitCoercion
import dev.brikk.house.sql.parser.buildVarMap
import dev.brikk.house.sql.parser.buildTrim
import dev.brikk.house.sql.parser.fromArgList
import dev.brikk.house.sql.parser.seqGet
import dev.brikk.house.sql.metadata.CLICKHOUSE_FUNCTION_CATALOG
import dev.brikk.house.sql.metadata.CLICKHOUSE_26_5_1_1_FUNCTION_CATALOG
import dev.brikk.house.sql.metadata.FunctionKind
import dev.brikk.house.sql.ast.Array as ArrayNode

// brikk: Keep the raw literal payload, including empty strings; Dialect.formatTime
// normalizes empty strings to null even with ClickHouse's empty TIME_MAPPING.
private fun clickhouseFormatTime(expression: Expression?): Expression? {
    if (expression is Literal && expression.isString) {
        return Literal(args("this" to expression.thisArg, "is_string" to true))
    }
    return expression
}

// sqlglot: parsers.clickhouse._build_datetime_format
private fun buildDatetimeFormat(
    factory: (Args) -> Expression,
): (List<Expression?>) -> Expression = { a ->
    // sqlglot: build_formatted_time(expr_type)(args, dialect)
    val expr = factory(
        args("this" to seqGet(a, 0), "format" to clickhouseFormatTime(seqGet(a, 1)))
    )
    val timezone = seqGet(a, 2)
    if (timezone != null) expr.set("zone", timezone)
    expr
}

// sqlglot: parsers.clickhouse._build_count_if
private fun buildCountIf(a: List<Expression?>): Expression {
    if (a.size == 1) return CountIf(args("this" to seqGet(a, 0)))
    return CombinedAggFunc(args("this" to "countIf", "expressions" to a))
}

// sqlglot: parsers.clickhouse._build_str_to_date
// Unlike MySQL's format-based dispatch, ClickHouse casts to DATETIME and keeps the three-arg call anonymous.
private fun buildStrToDate(a: List<Expression?>): Expression {
    if (a.size == 3) return Anonymous(args("this" to "STR_TO_DATE", "expressions" to a))

    val strtodate = fromArgList(listOf("this", "format", "safe", "default_year"), false) { StrToDate(it) }(a)
    return Cast(args("this" to strtodate, "to" to DataType(args("this" to DType.DATETIME))))
}

// sqlglot: parsers.clickhouse._build_timestamp_trunc
private fun buildTimestampTrunc(unit: String): (List<Expression?>) -> Expression = { a ->
    TimestampTrunc(
        args(
            "this" to seqGet(a, 0),
            "unit" to Var(args("this" to unit)),
            "zone" to seqGet(a, 1),
        )
    )
}

// sqlglot: parsers.clickhouse._build_split
private fun buildSplit(factory: (Args) -> Expression): (List<Expression?>) -> Expression = { a ->
    factory(
        args("this" to seqGet(a, 1), "expression" to seqGet(a, 0), "limit" to seqGet(a, 2))
    )
}

// sqlglot: parsers.clickhouse._build_split_by_char
private fun buildSplitByChar(a: List<Expression?>): Expression {
    val sep = seqGet(a, 0)
    if (sep is Literal && sep.isString &&
        sep.name.encodeToByteArray().size == 1
    ) {
        return buildSplit { argsIn: Args -> Split(argsIn) }(a)
    }

    return Anonymous(args("this" to "splitByChar", "expressions" to a))
}

// sqlglot: dialect.build_date_delta (default_unit=None)
// Unlike MySQL, the two-argument form has no unit; four arguments may supply a timezone.
private fun buildDateDelta(
    factory: (Args) -> Expression,
    supportsTimezone: Boolean = false,
): (List<Expression?>) -> Expression = { a ->
    val unitBased = a.size >= 3
    val hasTimezone = a.size == 4
    val this_ = if (unitBased) a[2] else seqGet(a, 0)
    val unit = if (unitBased) a[0] else null
    // sqlglot: exp.TimeUnit.__init__ — DateAdd & co. extend TimeUnit, whose constructor
    // converts var-like unit args into Vars
    val expr = applyTimeUnitCoercion(
        factory(args("this" to this_, "expression" to seqGet(a, 1), "unit" to unit))
    )
    if (supportsTimezone && hasTimezone) expr.set("zone", a.last())
    expr
}

// sqlglot: dialect.build_like (clickhouse imports the dialect-level builder)
private fun buildDialectLike(
    factory: (Args) -> Expression,
    notLike: Boolean = false,
): (List<Expression?>) -> Expression = { a ->
    var likeExpr: Expression =
        factory(args("this" to seqGet(a, 0), "expression" to seqGet(a, 1)))

    val escape = seqGet(a, 2)
    if (escape != null) {
        likeExpr = Escape(args("this" to likeExpr, "expression" to escape))
    }

    if (notLike) likeExpr = Not(args("this" to likeExpr)) else Unit
    likeExpr
}

// sqlglot #8601: native raw and scalar extraction share path structure, not result kind.
private fun buildClickhouseJsonExtractPath(
    fnArgs: List<Expression?>,
    raw: Boolean,
): Expression {
    fun node(nodeArgs: Args): Expression = (if (raw) JSONExtract(nodeArgs) else JSONExtractScalar(nodeArgs)).also {
        // Native raw extraction returns String/Nullable(String), with '' on a missing
        // path. Its JSON-valued canonical node alone does not qualify other engines.
        if (raw) it.meta[BrikkMetaKeys.CLICKHOUSE_JSON_EXTRACT_RAW] = true
    }
    fun fallback(): Expression = node(args(
        "this" to seqGet(fnArgs, 0), "expression" to seqGet(fnArgs, 1),
        "expressions" to fnArgs.drop(2).filterNotNull().takeIf { it.isNotEmpty() },
    ))
    val segments = mutableListOf<Expression>(JSONPathRoot())
    for (arg in fnArgs.drop(1)) {
        // Dynamic, zero and negative native segments retain their native arguments.
        // Zero has no corresponding zero-based JSONPath array element. Negative native
        // subscripts are already from-end, so must not be decremented.
        if (arg !is Literal) return fallback()
        val text = arg.name
        val index = if (arg.isString) null else text.toLongOrNull()
        if (!arg.isString && index == null) return fallback()
        if (index != null) {
            if (index <= 0) return fallback()
            segments.add(JSONPathSubscript(args("this" to (index - 1))))
        } else {
            segments.add(JSONPathKey(args("this" to text)))
        }
    }

    return node(
        args(
            "this" to seqGet(fnArgs, 0),
            "expression" to JSONPath(args("expressions" to segments)),
            "only_json_types" to false,
        )
    )
}

// sqlglot: exp._combine (wrap=True) as used by exp.and_/or_/xor
private fun combineConnector(
    factory: (Args) -> Expression,
    expressions: List<Expression?>,
): Expression {
    val conditions = expressions.filterNotNull()
    fun wrap(e: Expression): Expression = if (e is Connector) Paren(args("this" to e)) else e

    var this_ = wrap(conditions.first())
    if (conditions.size == 1) this_ = conditions.first()
    for (expr in conditions.drop(1)) {
        this_ = factory(args("this" to this_, "expression" to wrap(expr)))
    }
    return this_
}

/**
 * Port of sqlglot's ClickHouseParser (reference/sqlglot/sqlglot/parsers/clickhouse.py).
 * Table merges live in [ClickhouseParserTables]; flag overrides and method overrides below.
 */
// sqlglot: parsers.clickhouse.ClickHouseParser
open class ClickhouseParser(
    errorLevel: ErrorLevel? = null,
    tokenizerConfig: TokenizerConfig = dev.brikk.house.sql.parser.StringEscapeProfiles.CLICKHOUSE,
) : ClickhouseDdlParser(errorLevel = errorLevel, tokenizerConfig = tokenizerConfig) {

    // sqlglot: dialect back-reference for annotate_types-driven paths
    override val dialect: Dialect get() = Dialects.CLICKHOUSE

    // sqlglot #8704: pagination stays on the last arm; SETTINGS/FORMAT own the whole set.
    override val setOpModifiers: Set<String> get() = setOf("settings", "format")
    override val isPredicatePrecedence get() = dev.brikk.house.sql.parser.IsPredicatePrecedence.LOW

    // sqlglot: ClickHouseParser.INTERVAL_SPANS = False
    override val intervalSpans: Boolean get() = false

    // sqlglot: ClickHouseParser.OPTIONAL_ALIAS_TOKEN_CTE = False
    override val optionalAliasTokenCte: Boolean get() = false

    // sqlglot: ClickHouseParser.JOINS_HAVE_EQUAL_PRECEDENCE = True
    override val joinsHaveEqualPrecedence: Boolean get() = true

    // sqlglot: ClickHouse.INDEX_OFFSET = 1
    override val indexOffset: Int get() = 1

    // sqlglot: ClickHouse.NULL_ORDERING = "nulls_are_last"
    override val nullOrdering: String get() = "nulls_are_last"

    // sqlglot: ClickHouse.SUPPORTS_USER_DEFINED_TYPES = False
    override val supportsUserDefinedTypes: Boolean get() = false

    // sqlglot: ClickHouse.PRESERVE_ORIGINAL_NAMES = True
    override val preserveOriginalNames: Boolean get() = true

    // sqlglot: ClickHouse.CREATABLE_KIND_MAPPING = {"DATABASE": "SCHEMA"}
    override val creatableKindMapping: Map<String, String> get() = mapOf("DATABASE" to "SCHEMA")

    // sqlglot: ClickHouse.SET_OP_DISTINCT_BY_DEFAULT (Except/Intersect False, Union None)
    override fun setOpDistinctByDefault(setOpToken: TokenType): Boolean? = when (setOpToken) {
        TokenType.EXCEPT, TokenType.INTERSECT -> false
        TokenType.UNION -> null
        else -> true
    }

    // Table overrides (sqlglot: ClickHouseParser class-level dict/set merges)

    override val functions: Map<String, (List<Expression?>) -> Expression>
        get() = ClickhouseParserTables.FUNCTIONS + calendarFunctions + higherOrderFunctions

    private val higherOrderFunctions by lazy {
        clickhouseHigherOrderNames.associate { name ->
            name.uppercase() to { values: List<Expression?> ->
                val lifted = if (values.size >= 2 && values[0] != null)
                    listOf(clickhouseLiftLambda(values[0]!!)) + values.drop(1) else values
                ClickhouseParserTables.FUNCTIONS[name.uppercase()]?.invoke(lifted)
                    ?: Anonymous(args("this" to name, "expressions" to lifted))
            }
        }
    }

    override val bitwise get() = super.bitwise + mapOf(TokenType.PIPE to ::clickhouseCompose)

    override fun parseParenItem(): Expression? {
        val start = index
        val lambda = tryParseLambda(onlyArrow = true)
        return if (lambda != null) captureSyntax(start) { lambda } else super.parseParenItem()
    }

    override fun parseStarOps(): Expression? {
        val start = index
        val token = prevToken
        if (matchSet(setOf(TokenType.LIKE, TokenType.ILIKE))) {
            val key = if (prevToken.tokenType == TokenType.ILIKE) "ilike" else "like"
            val pattern = parseString() ?: return raiseError("Expected column-name pattern")
            return expression(ClickhouseStar(args(key to pattern,
                "except_" to parseStarOp("EXCEPT", "EXCLUDE"), "replace" to parseStarOp("REPLACE"),
                "rename" to parseStarOp("RENAME"))), token = token)
        }
        retreat(start)
        return super.parseStarOps()
    }

    private val calendarFunctions = mapOf(
        "DATE_PART" to { a: List<Expression?> ->
            if (a.size != 2 || a[0] !is Literal || (a[0] as Literal).isString.not()) raiseError("date_part expects a literal unit and expression")
            ClickhouseDatePart(args("this" to a.getOrNull(0), "expression" to a.getOrNull(1)))
        },
        "DATEPART" to { a: List<Expression?> ->
            if (a.size != 2 || a[0] !is Literal || (a[0] as Literal).isString.not()) raiseError("datepart expects a literal unit and expression")
            ClickhouseDatePart(args("this" to a.getOrNull(0), "expression" to a.getOrNull(1)))
        },
        // The pinned native formatter accepts year(), but these builds still reject it at
        // execution. Preserve that call without inventing current-year semantics.
        "YEAR" to { values: List<Expression?> ->
            when (values.size) {
                0 -> ClickhouseYear()
                1 -> ClickhouseParserTables.FUNCTIONS.getValue("YEAR")(values)
                else -> {
                    if (values.size > 2) raiseError("year expects at most a date and timezone argument")
                    ClickhouseYear(args("expressions" to values))
                }
            }
        },
        "GROUPBITAND" to fromArgList(listOf("this"), false) { BitwiseAndAgg(it) },
        "GROUPBITOR" to fromArgList(listOf("this"), false) { BitwiseOrAgg(it) },
        "GROUPBITXOR" to fromArgList(listOf("this"), false) { BitwiseXorAgg(it) },
        "ISINFINITE" to fromArgList(listOf("this"), false) { IsInf(it) },
        "TODAYOFWEEK" to withoutCalendarOptions("toDayOfWeek") { DayOfWeekIso(it) },
        "TOISOWEEK" to withoutCalendarOptions("toISOWeek") { WeekOfYear(it) },
        "TOISOYEAR" to withoutCalendarOptions("toISOYear") { YearOfWeekIso(it) },
    )

    private fun withoutCalendarOptions(name: String, factory: (Args) -> Expression): (List<Expression?>) -> Expression = { values ->
        if (values.size == 1) factory(args("this" to values[0]))
        else Anonymous(args("this" to name, "expressions" to values))
    }

    override val funcTokens: Set<TokenType> get() = ClickhouseParserTables.FUNC_TOKENS

    override val reservedTokens: Set<TokenType> get() = ClickhouseParserTables.RESERVED_TOKENS

    override val idVarTokens: Set<TokenType> get() = ClickhouseParserTables.ID_VAR_TOKENS

    override val functionParsers: Map<String, (Parser) -> Expression?>
        get() = ClickhouseParserTables.FUNCTION_PARSERS

    override val propertyParsers: Map<String, (Parser, PropertyKwargs) -> kotlin.Any?>
        get() = ClickhouseParserTables.PROPERTY_PARSERS

    override val noParenFunctionParsers: Map<String, (Parser) -> Expression?>
        get() = ClickhouseParserTables.NO_PAREN_FUNCTION_PARSERS +
            // Preserve the identifier-fragment API and do not intercept ordinary calls or member access.
            (if (index == 0 || nextToken.tokenType in setOf(TokenType.L_PAREN, TokenType.DOT) || currToken.tokenType == TokenType.IDENTIFIER)
                emptyList() else listOf("LOCALTIME", "LOCALTIMESTAMP", "SESSION_USER", "NOW", "CURRENT_TIMESTAMP", "CURRENT_DATE", "CURRENT_USER")).associateWith { name ->
                { _: Parser -> expression(ClickhouseBuiltin(args("this" to name)), token = prevToken) }
            }

    override val noParenFunctions: Map<TokenType, () -> Expression>
        get() = ClickhouseParserTables.NO_PAREN_FUNCTIONS

    override val rangeParsers: Map<TokenType, (Parser, Expression?) -> Expression?>
        get() = ClickhouseParserTables.RANGE_PARSERS

    override val columnOperators: Map<TokenType, ((Parser, Expression?, Expression?) -> Expression?)?>
        get() = ClickhouseParserTables.COLUMN_OPERATORS

    override val joinKinds: Set<TokenType> get() = ClickhouseParserTables.JOIN_KINDS

    override val tableAliasTokens: Set<TokenType>
        get() = ClickhouseParserTables.TABLE_ALIAS_TOKENS

    override val aliasTokens: Set<TokenType> get() = ClickhouseParserTables.ALIAS_TOKENS

    override val queryModifierParsers: Map<TokenType, (Parser) -> Pair<String, kotlin.Any?>>
        get() = ClickhouseParserTables.QUERY_MODIFIER_PARSERS

    override val constraintParsers: Map<String, (Parser) -> Expression?>
        get() = ClickhouseParserTables.CONSTRAINT_PARSERS

    // sqlglot: ClickHouseParser.ALTER_PARSERS (plus MODIFY/REPLACE; the base table is
    // an instance property, so the merge happens here rather than in the tables object)
    override val alterParsers: Map<String, (Parser) -> kotlin.Any?>
        get() = super.alterParsers + mapOf<String, (Parser) -> kotlin.Any?>(
            "ADD" to { p -> (p as ClickhouseParser).parseNativeProjectionAction("ADD") ?: p.parseAlterTableAdd() },
            "DROP" to { p -> (p as ClickhouseParser).parseNativeProjectionAction("DROP") ?: p.parseAlterTableDrop() },
            "CLEAR" to { p -> (p as ClickhouseParser).parseNativeProjectionAction("CLEAR") },
            "MATERIALIZE" to { p -> (p as ClickhouseParser).parseNativeProjectionAction("MATERIALIZE") },
            "MODIFY" to { p -> (p as ClickhouseParser).parseAlterTableModify() },
            "REPLACE" to { p -> (p as ClickhouseParser).parseAlterTableReplace() },
        )

    override val alterTableMixedActions: Boolean get() = true

    override val schemaUnnamedConstraints: Set<String>
        get() = ClickhouseParserTables.SCHEMA_UNNAMED_CONSTRAINTS

    override val placeholderParsers: Map<TokenType, (Parser) -> Expression?>
        get() = ClickhouseParserTables.PLACEHOLDER_PARSERS

    override val statementParsers: Map<TokenType, (Parser) -> Expression>
        get() = ClickhouseParserTables.STATEMENT_PARSERS

    // ------------------------------------------------------------------
    // Aggregate-combinator resolution
    // ------------------------------------------------------------------

    // sqlglot: ClickHouseParser._resolve_clickhouse_agg
    protected fun resolveClickhouseAgg(nameIn: String): Pair<String, List<String>>? {
        var name = nameIn
        val accumulatedSuffixes = ArrayDeque<String>()
        // Extend recognition for names newly captured by our catalog, not every native
        // aggregate implementation. The latter includes window-only lag/lead functions
        // whose established AST and typing must remain unchanged.
        fun base(name: String): Pair<String, String?>? = AGG_FUNC_MAPPING[name]
            ?: CLICKHOUSE_FUNCTION_CATALOG.getAll(name)
                .firstOrNull { it.kind == FunctionKind.AGGREGATE &&
                    CLICKHOUSE_26_5_1_1_FUNCTION_CATALOG.getAll(name).none { old ->
                        old.kind == FunctionKind.AGGREGATE
                    }
                }?.let { it.name to null }
        var parts: Pair<String, String?>? = base(name)
        while (parts == null) {
            var stripped = false
            for (suffix in AGG_FUNCTIONS_SUFFIXES) {
                if (name.endsWith(suffix) && name.length != suffix.length) {
                    accumulatedSuffixes.addFirst(suffix)
                    name = name.dropLast(suffix.length)
                    stripped = true
                    break
                }
            }
            if (!stripped) return null
            parts = base(name)
        }

        val (aggFuncName, innerSuffix) = parts
        if (innerSuffix != null) accumulatedSuffixes.addFirst(innerSuffix)

        return aggFuncName to accumulatedSuffixes.toList()
    }

    // ------------------------------------------------------------------
    // Method overrides (sqlglot: ClickHouseParser methods)
    // ------------------------------------------------------------------

    // sqlglot: ClickHouseParser._parse_wrapped_select_or_assignment
    protected fun parseWrappedSelectOrAssignment(): Expression? =
        parseWrapped({ parseSelect() ?: parseAssignment() }, optional = true)

    // sqlglot: ClickHouseParser._parse_check_constraint
    override fun parseCheckConstraint(): Expression? = expression(
        CheckColumnConstraint(args("this" to parseWrappedSelectOrAssignment()))
    )

    // sqlglot: ClickHouseParser._parse_assume_constraint
    open fun parseAssumeConstraint(): Expression? = expression(
        AssumeColumnConstraint(args("this" to parseWrappedSelectOrAssignment()))
    )

    // sqlglot: ClickHouseParser._parse_engine_property
    open fun parseEngineProperty(): Expression {
        match(TokenType.EQ)
        return expression(
            EngineProperty(args("this" to parseField(anyToken = true, anonymousFunc = true)))
        )
    }

    // sqlglot #7990: ClickHouseParser._parse_auto_refresh_property — refreshable MV
    // REFRESH [EVERY|AFTER <interval>] [OFFSET <interval>] [RANDOMIZE FOR <interval>]
    //         [DEPENDS ON t, ...] [SETTINGS ...] [APPEND]
    open fun parseAutoRefreshProperty(): Expression? {
        val idx = index - 1
        val cadence = if (matchTexts(setOf("EVERY", "AFTER"))) prevToken.text.uppercase() else null
        val interval =
            if (cadence != null) parseInterval(requireInterval = false, parseFunctionUnit = false) else null
        if (cadence != null && interval == null) {
            retreat(idx)
            return null
        }

        var offset: Expression? = null
        if (matchTextSeq("OFFSET")) {
            offset = parseInterval(requireInterval = false, parseFunctionUnit = false)
            if (offset == null) {
                retreat(idx)
                return null
            }
        }

        var randomize: Expression? = null
        if (matchTextSeq("RANDOMIZE", "FOR")) {
            randomize = parseInterval(requireInterval = false, parseFunctionUnit = false)
            if (randomize == null) {
                retreat(idx)
                return null
            }
        }

        var dependencies: List<Expression>? = null
        if (matchTextSeq("DEPENDS", "ON")) {
            dependencies = parseCsv { parseTableParts(schema = true) }
            if (dependencies.isEmpty()) {
                retreat(idx)
                return null
            }
        }

        if (cadence == null && dependencies == null) {
            retreat(idx)
            return null
        }

        val settings = if (matchTextSeq("SETTINGS")) parseSettingsProperty() else null

        val refresh = expression(
            dev.brikk.house.sql.ast.AutoRefreshProperty(
                args(
                    "this" to interval,
                    "cadence" to cadence,
                    "offset" to offset,
                    "randomize" to randomize,
                    "expressions" to dependencies,
                    "settings" to settings,
                    "append" to matchTextSeq("APPEND"),
                )
            )
        )
        return if (refresh.args["append"] == true && matchTextSeq("INCREMENTAL"))
            expression(dev.brikk.house.sql.ast.ClickhouseRefresh(args("this" to refresh))) else refresh
    }

    // sqlglot: ClickHouseParser._parse_user_defined_function_expression
    // https://clickhouse.com/docs/en/sql-reference/statements/create/function
    override fun parseUserDefinedFunctionExpression(): Expression? = parseLambda()

    // sqlglot: ClickHouseParser._parse_types — mark every type as non-nullable (the
    // ClickHouse default), unless it's already marked as nullable
    override fun parseTypes(
        checkFunc: Boolean,
        schema: Boolean,
        allowIdentifiers: Boolean,
        withCollation: Boolean,
    ): Expression? {
        val start = index
        if (currToken.tokenType != TokenType.IDENTIFIER && currToken.text in setOf("QBit", "MultiPoint")) {
            val kind = currToken.text
            advance()
            val parameters = mutableListOf<Expression>()
            val parentheses = match(TokenType.L_PAREN)
            if (kind == "QBit") {
                if (!parentheses) raiseError("QBit requires element type and dimension")
                val element = if (currToken.text == "BFloat16") {
                    advance()
                    DataType(args("this" to DType.USERDEFINED, "kind" to "BFloat16", "nullable" to false))
                } else parseTypes(allowIdentifiers = false) as? DataType
                if (element == null || element.thisArg !in setOf(DType.TINYINT, DType.FLOAT, DType.DOUBLE) && element.text("kind") != "BFloat16" ||
                    element.args["nullable"] == true || element.expressionsArg.isNotEmpty()) {
                    raiseError("QBit element type must be Int8, BFloat16, Float32 or Float64")
                }
                if (element != null) parameters.add(element)
                if (!match(TokenType.COMMA)) raiseError("Expected QBit dimension")
                val dimension = parseNumber() as? Literal
                if (dimension == null || dimension.name.toULongOrNull() == null || dimension.name.toULongOrNull() == 0UL) {
                    raiseError("QBit dimension must be a positive integer")
                }
                if (dimension != null) parameters.add(dimension)
                if (match(TokenType.COMMA)) {
                    val stride = parseNumber() as? Literal
                    val n = dimension?.name?.toULongOrNull()
                    val s = stride?.name?.toULongOrNull()
                    if (s == null || s == 0UL || n == null || n % s != 0UL || s < n && s % 8UL != 0UL) {
                        raiseError("QBit stride must divide dimension and be a multiple of 8 when smaller")
                    }
                    if (stride != null) parameters.add(stride)
                }
            }
            if (parentheses) matchRParen()
            if (checkFunc && currToken.tokenType != TokenType.STRING) {
                retreat(start)
                return null
            }
            return expression(ClickhouseNativeType(args(
                "this" to DType.USERDEFINED, "kind" to kind, "expressions" to parameters,
                "nested" to parentheses, "nullable" to false,
            )))
        }
        val dtype = super.parseTypes(
            checkFunc = checkFunc,
            schema = schema,
            allowIdentifiers = allowIdentifiers,
            withCollation = withCollation,
        )
        if (dtype is DataType && dtype.args["nullable"] != true) {
            dtype.set("nullable", false)
        }

        return dtype
    }

    override fun parseAtTimeZone(this_: Expression?): Expression? {
        val atToken = currToken
        if (matchTextSeq("AT", "LOCAL")) {
            return withRecursionBudget(atToken) {
                parseAtTimeZone(expression(ClickhouseAtLocal(args("this" to this_))))
            }
        }
        return super.parseAtTimeZone(this_)
    }

    override fun parseIntervalSpan(thisIn: Expression?, parseFunctionUnit: Boolean): Expression {
        val interval = super.parseIntervalSpan(thisIn, parseFunctionUnit)
        // TO also starts ORDER BY ... WITH FILL bounds and TTL destinations. Only
        // consume it here when another interval unit follows, not an outer clause.
        if (!matchTextSeq("TO", advance = false) || nextToken.text.uppercase() !in validIntervalUnits) return interval
        advance()
        val end = parseVar(upper = true)
        val start = interval.text("unit")
        val validEnds = mapOf("YEAR" to setOf("MONTH"), "DAY" to setOf("HOUR", "MINUTE", "SECOND"),
            "HOUR" to setOf("MINUTE", "SECOND"), "MINUTE" to setOf("SECOND"))
        if (thisIn !is Literal || !thisIn.isString || end == null || end.name !in validEnds[start].orEmpty()) {
            raiseError("Invalid compound interval qualifier")
        }
        return expression(ClickhouseCompoundInterval(args(
            "this" to interval.thisArg, "unit" to interval.args["unit"], "expression" to end,
        )))
    }

    override fun parseLimit(this_: Expression?, top: Boolean, skipLimitToken: Boolean): Expression? {
        if (top || !skipLimitToken && currToken.tokenType != TokenType.LIMIT) return super.parseLimit(this_, top, skipLimitToken)
        if (!skipLimitToken) advance()
        val start = index
        parseLimitRange(this_, null, null, null)?.let { return it }
        retreat(start)
        var count = parseTerm(parseMod = false) ?: return raiseError("Expected LIMIT count or boundary")
        var offset: Expression? = null
        if (match(TokenType.COMMA)) {
            offset = count
            count = parseTerm() ?: return raiseError("Expected LIMIT count")
        } else if (match(TokenType.OFFSET)) {
            offset = parseTerm() ?: return raiseError("Expected LIMIT offset")
        }
        val options = parseLimitOptions()
        val by = parseLimitBy()
        if (by != null) {
            val first = expression(Limit(args("this" to this_, "expression" to count, "offset" to offset,
                "limit_options" to options, "expressions" to by)))
            if (currToken.tokenType != TokenType.LIMIT) return first
            val second = parseLimit() ?: return raiseError("Expected LIMIT after LIMIT BY")
            return expression(ClickhouseLimitBy(args("this" to first, "expression" to second)))
        }
        return parseLimitRange(this_, count, offset, options)
            ?: expression(Limit(args("this" to this_, "expression" to count, "offset" to offset, "limit_options" to options)))
    }

    private fun parseLimitRange(this_: Expression?, count: Expression?, offset: Expression?, options: Expression?): Expression? {
        // AFTER and UNTIL remain usable as count identifiers. A boundary wins only
        // when a following expression can be parsed, matching the native contextual grammar.
        if (!matchTexts(setOf("AFTER", "UNTIL"), advance = false)) return null
        val begin = index
        val after = currToken.text.equals("AFTER", true)
        advance()
        if (currToken.text.uppercase() in setOf("AS", "BY", "OFFSET", "WITH", "AFTER", "UNTIL", "FETCH", "SETTINGS", "FORMAT", "UNION", "EXCEPT", "INTERSECT")) {
            retreat(begin)
            return null
        }
        val boundary = tryParse({ parseAssignment() })
        if (boundary == null) { retreat(begin); return null }
        val all = after && match(TokenType.ALL)
        val until = if (after && matchTextSeq("UNTIL")) parseAssignment()
            ?: return raiseError("Expected UNTIL boundary") else null
        if (currToken.tokenType == TokenType.OFFSET) raiseError("OFFSET must precede the LIMIT boundary")
        return expression(ClickhouseLimitRange(args("this" to this_, "expression" to count, "offset" to offset,
            "after" to if (after) boundary else null, "until" to if (after) until else boundary,
            "all" to all, "limit_options" to options)))
    }

    internal fun parseRemoteFunction(): Expression {
        val nameToken = tokens[index - 2]
        val name = nameToken.text
        val values = mutableListOf<Expression>()
        while (currToken.tokenType != TokenType.R_PAREN && currToken.exists) {
            if (nextToken.tokenType !in setOf(TokenType.R_PAREN, TokenType.COMMA, TokenType.DOT) && matchTextSeq("SETTINGS")) {
                val settings = parseCsv {
                    val key = parseIdVar() ?: return@parseCsv raiseError("Expected setting name")
                    if (!match(TokenType.EQ)) {
                        if (currToken.tokenType in setOf(TokenType.COMMA, TokenType.R_PAREN)) return@parseCsv key
                        return@parseCsv raiseError("Expected = after setting name")
                    }
                    val value = parseAssignment() ?: return@parseCsv raiseError("Expected setting value")
                    expression(PropertyEQ(args("this" to key, "expression" to value)))
                }
                if (settings.isEmpty()) raiseError("Expected table-function settings")
                values.add(expression(ClickhouseFunctionSettings(args("expressions" to settings))))
                break
            }
            val value = parseLambda(alias = true) ?: break
            values.add(value)
            if (!match(TokenType.COMMA)) break
            if (currToken.tokenType == TokenType.R_PAREN) raiseError("Expected table-function argument after comma")
        }
        if (currToken.tokenType != TokenType.R_PAREN) raiseError("Expected ) after table function")
        return expression(Anonymous(args("this" to name, "expressions" to values)), token = nameToken)
    }

    // sqlglot: ClickHouseParser._parse_extract
    override fun parseExtract(): Expression {
        val startIndex = index
        val this_ = parseBitwise()
        if (match(TokenType.FROM)) {
            retreat(startIndex)
            val extract = super.parseExtract()
            return if ((extract.thisArg as? Expression)?.name?.uppercase() in setOf("DOW", "DOY", "ISODOW", "ISOYEAR",
                    "CENTURY", "DECADE", "MILLENNIUM", "TIMEZONE_HOUR", "TIMEZONE_MINUTE", "EPOCH"))
                expression(dev.brikk.house.sql.ast.ClickhouseExtract(extract.args)) else extract
        }

        // We return Anonymous here because extract and regexpExtract have different semantics
        match(TokenType.COMMA)
        return expression(
            Anonymous(args("this" to "extract", "expressions" to listOf(this_, parseBitwise())))
        )
    }

    // sqlglot: ClickHouseParser._parse_assignment — ternary `cond ? a : b`
    override fun parseAssignment(): Expression? {
        val this_ = super.parseAssignment()

        if (match(TokenType.PLACEHOLDER)) {
            return expression(
                If(
                    args(
                        "this" to this_,
                        "true" to parseAssignment(),
                        "false" to (if (match(TokenType.COLON)) parseAssignment() else false),
                    )
                )
            )
        }

        return this_
    }

    /**
     * sqlglot: ClickHouseParser._parse_query_parameter — placeholder expressions like
     * SELECT {abc: UInt32} or FROM {table: Identifier}.
     */
    open fun parseQueryParameter(): Expression? {
        val startIndex = index

        var this_: Expression? = parseIdVar()
        match(TokenType.COLON)
        val kind: kotlin.Any? = parseTypes(checkFunc = false, allowIdentifiers = false)
            ?: (if (matchTextSeq("IDENTIFIER")) "Identifier" else null)

        if (kind == null) {
            retreat(startIndex)
            return null
        } else if (!match(TokenType.R_BRACE)) {
            raiseError("Expecting }")
        }

        if (this_ is Identifier && this_.args["quoted"] != true) {
            this_ = Var(args("this" to this_.name))
        }

        val placeholder = expression(Placeholder(args("this" to this_, "kind" to kind)))
        // brikk extension #54: server query parameters keep their authored spelling.
        val open = tokens.getOrNull(startIndex - 1)
        val close = prevToken
        if (open?.tokenType == TokenType.L_BRACE && close.end < sql.length && sql[open.start] == '{') {
            placeholder.authoredSyntax = AuthoredSyntax(sql.substring(open.start, close.end + 1), placeholder.copy())
        }
        return placeholder
    }

    // sqlglot: ClickHouseParser._parse_bracket
    override fun parseBracket(this_: Expression?): Expression? {
        if (this_ != null) {
            var bracketJsonType: Expression? = null

            while (matchPair(TokenType.L_BRACKET, TokenType.R_BRACKET)) {
                bracketJsonType = DataType(
                    args(
                        "this" to DType.ARRAY,
                        "expressions" to listOf(
                            bracketJsonType
                                ?: DataType(args("this" to DType.JSON, "nullable" to false))
                        ),
                        "nested" to true,
                    )
                )
            }

            if (bracketJsonType != null) {
                return expression(JSONCast(args("this" to this_, "to" to bracketJsonType)))
            }
        }

        val lBrace = match(TokenType.L_BRACE, advance = false)
        val bracket = super.parseBracket(this_)

        if (lBrace && bracket is Struct) {
            val varmap = VarMap(
                args("keys" to ArrayNode(), "values" to ArrayNode())
            )
            for (expr in bracket.expressionsArg) {
                if (expr !is PropertyEQ) break

                (varmap.args["keys"] as Expression).append(
                    "expressions", Literal.string(expr.name)
                )
                (varmap.args["values"] as Expression).append(
                    "expressions", expr.args["expression"]
                )
            }

            return varmap
        }

        return bracket
    }

    // sqlglot: ClickHouseParser._parse_global_in
    open fun parseGlobalIn(this_: Expression?): Expression? {
        val start = index - 1
        val isNegated = match(TokenType.NOT)
        var inExpr: Expression? = null
        if (match(TokenType.IN)) {
            inExpr = parseIn(this_)
            inExpr.set("is_global", true)
        } else { retreat(start); return null }
        return if (isNegated) expression(Not(args("this" to inExpr))) else inExpr
    }

    // sqlglot: ClickHouseParser._parse_table
    override fun parseTable(
        schema: Boolean,
        joins: Boolean,
        aliasTokens: Collection<TokenType>?,
        parseBracket: Boolean,
        isDbReference: Boolean,
        parsePartition: Boolean,
        consumePipe: Boolean,
    ): Expression? = captureSyntax {
        var this_ = super.parseTable(
            schema = schema,
            joins = joins,
            aliasTokens = aliasTokens,
            parseBracket = parseBracket,
            isDbReference = isDbReference,
            parsePartition = false,
            consumePipe = false,
        )

        if (this_ is Table) {
            val inner = this_.thisArg
            val alias = this_.args["alias"] as? TableAlias

            if (inner is GenerateSeries && alias != null &&
                (alias.args["columns"] as? List<*>).isNullOrEmpty()
            ) {
                alias.set(
                    "columns",
                    listOf(Identifier(args("this" to "generate_series", "quoted" to false))),
                )
            }
        }

        if (match(TokenType.FINAL)) {
            // ClickHouse orders table modifiers as alias, FINAL, SAMPLE, STREAM.
            // The base parser has already consumed SAMPLE when FINAL is absent.
            val sample = parseTableSample()
            if (sample != null) this_?.set("sample", sample)
            this_ = expression(Final(args("this" to this_)))
        }

        if (!schema && !isDbReference && this_ != null && matchTextSeq("STREAM")) {
            val bounded = matchTextSeq("BOUNDED")
            val unordered = matchTextSeq("UNORDERED")
            val cursor = if (matchTextSeq("CURSOR")) parseStreamCursor() else null
            var watermark: Expression? = null
            var value: Expression? = null
            var idleTimeout: Expression? = null
            if (matchTextSeq("WATERMARK")) {
                if (!match(TokenType.FOR)) raiseError("Expected FOR after WATERMARK")
                val column = parseIdVar() ?: raiseError("Expected watermark column")
                watermark = expression(Column(args("this" to column)))
                if (!match(TokenType.ALIAS)) raiseError("Expected AS after watermark column")
                value = parseAssignment() ?: raiseError("Expected watermark expression")
                if (matchTextSeq("IDLE", "TIMEOUT")) {
                    if (!match(TokenType.INTERVAL, advance = false)) raiseError("Expected INTERVAL after IDLE TIMEOUT")
                    if (nextToken.tokenType != TokenType.NUMBER || nextToken.text.toULongOrNull() == null) {
                        raiseError("Expected unsigned integer idle timeout")
                    }
                    idleTimeout = parseInterval() ?: raiseError("Expected idle timeout interval")
                    val count = idleTimeout?.thisArg as? Literal
                    if (idleTimeout !is dev.brikk.house.sql.ast.Interval || count == null ||
                        count.name.toULongOrNull() == null || idleTimeout.text("unit") !in validIntervalUnits) {
                        raiseError("Expected unsigned integer idle timeout")
                    }
                }
            }
            this_ = expression(ClickhouseStream(args(
                "this" to this_, "bounded" to bounded, "unordered" to unordered, "cursor" to cursor,
                "watermark" to watermark, "expression" to value, "idle_timeout" to idleTimeout,
            )))
        }

        this_
    }

    // STREAM is reserved only in the implicit table-alias position. Quoted aliases,
    // explicit AS stream, columns and tables named stream keep their normal meaning.
    override fun parseTableAlias(aliasTokens: Collection<TokenType>?): TableAlias? =
        if (matchTextSeq("STREAM", advance = false) || currToken.tokenType == TokenType.PASTE && nextToken.tokenType == TokenType.JOIN)
            null else super.parseTableAlias(aliasTokens)

    private fun parseStreamCursor(depth: Int = 0): Expression {
        if (depth >= 128) raiseError("Stream cursor nesting too deep")
        if (!match(TokenType.L_BRACE)) raiseError("Expected { after CURSOR")
        val entries = mutableListOf<Expression>()
        if (!match(TokenType.R_BRACE)) {
            do {
                val key = parseString() ?: raiseError("Expected stream cursor string key")
                if (!match(TokenType.COLON)) raiseError("Expected : after stream cursor key")
                val value = if (currToken.tokenType == TokenType.L_BRACE) parseStreamCursor(depth + 1) else {
                    val number = parseNumber() as? Literal ?: raiseError("Expected unsigned stream cursor value")
                    if (number == null || number.name.toULongOrNull() == null) raiseError("Expected unsigned stream cursor value")
                    number
                }
                entries.add(expression(PropertyEQ(args("this" to key, "expression" to value))))
            } while (match(TokenType.COMMA))
            if (!match(TokenType.R_BRACE)) raiseError("Expected } after stream cursor")
        }
        return expression(ClickhouseStreamCursor(args("expressions" to entries)))
    }

    // brikk-native: ClickHouse DESCRIBE [TABLE] takes a table, a table function or a subquery, never a
    // column list, so numbers(3) is a call (as in FROM), not the table numbers with a column (3).
    override fun parseDescribeTarget(): Expression? = parseTable()

    // sqlglot: ClickHouseParser._parse_position
    override fun parsePosition(haystackFirst: Boolean): Expression =
        super.parsePosition(haystackFirst = true)

    // sqlglot: ClickHouseParser._parse_cte
    // https://clickhouse.com/docs/en/sql-reference/statements/select/with/
    override fun parseCte(): Expression? {
        // WITH <identifier> AS <subquery expression>
        var cte: Expression? = tryParse({ super.parseCte() })

        if (cte == null) {
            // WITH <expression> AS <identifier>
            cte = expression(
                CTE(
                    args(
                        "this" to parseAssignment(),
                        "alias" to parseTableAlias(),
                        "scalar" to true,
                    )
                )
            )
        }

        return cte
    }

    // sqlglot: ClickHouseParser._parse_join_parts
    override fun parseJoinParts(): Triple<Token?, Token?, Token?> {
        val isGlobal = if (match(TokenType.GLOBAL)) prevToken else null
        val natural = if (match(TokenType.NATURAL)) prevToken else null

        val kindPre = if (matchSet(joinKinds)) prevToken else null
        val side = if (matchSet(joinSides)) prevToken else null
        val kind = if (matchSet(joinKinds)) prevToken else null

        if (natural != null && listOfNotNull(kindPre, kind).any { it.tokenType !in setOf(TokenType.INNER, TokenType.OUTER) }) {
            raiseError("NATURAL JOIN cannot use strictness, CROSS or PASTE modifiers")
        }
        if (natural != null && (kindPre?.tokenType == TokenType.OUTER || kindPre != null && side != null ||
                kind?.tokenType == TokenType.INNER || kind?.tokenType == TokenType.OUTER && side == null)) {
            raiseError("Invalid NATURAL JOIN side/kind combination")
        }
        val method = if (natural != null && isGlobal != null) Token(TokenType.NATURAL, "GLOBAL NATURAL",
            start = isGlobal.start, end = natural.end) else natural ?: isGlobal
        return Triple(method, side ?: kind, kindPre ?: kind)
    }

    // sqlglot: Table.to_column (expressions/query.py) — used for ARRAY JOIN operands
    private fun tableToColumn(table: Table): Expression {
        val parts = table.parts
        val lastPart = parts.lastOrNull()

        var col: Expression
        if (lastPart is Identifier) {
            // sqlglot: exp.column(*reversed(parts[0:4]), fields=parts[4:])
            val kwargs = mutableListOf<Pair<String, kotlin.Any?>>("this" to lastPart)
            if (parts.size > 1) kwargs.add("table" to parts[parts.size - 2])
            if (parts.size > 2) kwargs.add("db" to parts[parts.size - 3])
            if (parts.size > 3) kwargs.add("catalog" to parts[parts.size - 4])
            col = Column(args(*kwargs.toTypedArray()))
        } else {
            // This branch is reached if a function or array is wrapped in a `Table`
            col = lastPart ?: table
        }

        val alias = table.args["alias"] as? TableAlias
        if (alias != null) {
            col = Alias(args("this" to col, "alias" to alias.thisArg))
        }

        return col
    }

    // sqlglot: ClickHouseParser._parse_join
    override fun parseJoin(
        skipJoinToken: Boolean,
        parseBracket: Boolean,
        aliasTokens: Collection<TokenType>?,
    ): Expression? {
        val join = super.parseJoin(
            skipJoinToken = skipJoinToken, parseBracket = true, aliasTokens = aliasTokens
        )
        if (join != null) {
            val method = join.args["method"]
            val natural = method == "NATURAL" || method == "GLOBAL NATURAL"
            join.set("method", if (natural) "NATURAL" else null)
            join.set("global_", if (natural) (if (method == "GLOBAL NATURAL") "GLOBAL" else null) else method)
            if (natural && (join.args["on"] != null || join.args["using"] != null)) raiseError("NATURAL JOIN cannot have ON or USING")

            // tbl ARRAY JOIN arr <-- this should be a `Column` reference, not a `Table`
            // https://clickhouse.com/docs/en/sql-reference/statements/select/array-join
            if (join is Join && join.kind == "ARRAY") {
                for (table in join.findAll(Table::class).toList()) {
                    table.replace(tableToColumn(table as Table))
                }
            }
        }

        return join
    }

    // sqlglot: ClickHouseParser._parse_function
    override fun parseFunction(
        functions: Map<String, (List<Expression?>) -> Expression>?,
        anonymous: Boolean,
        optionalParens: Boolean,
        anyToken: Boolean,
    ): Expression? {
        var expr = super.parseFunction(
            functions = functions,
            anonymous = anonymous,
            optionalParens = optionalParens,
            anyToken = anyToken,
        )

        var func: Expression? = if (expr is Window) expr.thisArg as? Expression else expr

        // Aggregate functions can be split in 2 parts: <func_name><suffix[es]>
        val parts = if (func is Anonymous) {
            resolveClickhouseAgg(func.name)
        } else {
            null
        }

        if (parts != null) {
            val anonFunc = func as Anonymous
            val params = parseFuncParams(anonFunc)

            val instance: Expression = if (parts.second.isNotEmpty()) {
                if (params != null) {
                    CombinedParameterizedAgg(
                        args("this" to anonFunc.thisArg, "expressions" to anonFunc.expressionsArg)
                    )
                } else {
                    CombinedAggFunc(
                        args("this" to anonFunc.thisArg, "expressions" to anonFunc.expressionsArg)
                    )
                }
            } else {
                if (params != null) {
                    ParameterizedAgg(
                        args("this" to anonFunc.thisArg, "expressions" to anonFunc.expressionsArg)
                    )
                } else {
                    AnonymousAggFunc(
                        args("this" to anonFunc.thisArg, "expressions" to anonFunc.expressionsArg)
                    )
                }
            }
            if (params != null) instance.set("params", params)
            func = expression(instance)

            if (expr is Window) {
                // The window's func was parsed as Anonymous in base parser, fix its
                // type to be ClickHouse style CombinedAnonymousAggFunc / AnonymousAggFunc
                expr.set("this", func)
            } else if (params != null) {
                // Params have blocked super()._parse_function() from parsing the following
                // window (if that exists), as they're standing between the function call
                // and the window spec
                expr = parseWindow(func)
            } else {
                expr = func
            }
        }

        return expr
    }

    // sqlglot: ClickHouseParser._parse_func_params
    protected fun parseFuncParams(this_: Expression? = null): List<Expression>? {
        if (matchPair(TokenType.R_PAREN, TokenType.L_PAREN)) {
            return parseCsv { parseLambda() }
        }

        if (match(TokenType.L_PAREN)) {
            val params = parseCsv { parseLambda() }
            matchRParen(this_)
            return params
        }

        return null
    }

    // sqlglot: ClickHouseParser._parse_group_concat
    open fun parseGroupConcat(): Expression {
        val groupArgs = parseCsv { parseLambda() }
        val params = parseFuncParams()

        if (params != null) {
            // groupConcat(sep [, limit])(expr)
            val separator = seqGet(groupArgs, 0)
            val limit = seqGet(groupArgs, 1)
            var this_: Expression? = seqGet(params, 0)
            if (limit != null) {
                this_ = Limit(args("this" to this_, "expression" to limit))
            }
            return expression(GroupConcat(args("this" to this_, "separator" to separator)))
        }

        // groupConcat(expr)
        return expression(GroupConcat(args("this" to seqGet(groupArgs, 0))))
    }

    // sqlglot: ClickHouseParser._parse_quantile
    open fun parseQuantile(): Expression {
        val this_ = parseLambda()
        val params = parseFuncParams()
        if (params != null) {
            return expression(Quantile(args("this" to params[0], "quantile" to this_)))
        }
        return expression(
            Quantile(args("this" to this_, "quantile" to Literal.number("0.5")))
        )
    }

    // sqlglot: ClickHouseParser._parse_wrapped_id_vars
    override fun parseWrappedIdVars(optional: Boolean): MutableList<Expression> =
        super.parseWrappedIdVars(optional = true)

    // sqlglot: ClickHouseParser._parse_column_def
    override fun parseColumnDef(thisIn: Expression?, computedColumn: Boolean): Expression? {
        if (match(TokenType.DOT)) {
            return Dot(args("this" to thisIn, "expression" to parseIdVar()))
        }

        return super.parseColumnDef(thisIn, computedColumn = computedColumn)
    }

    // sqlglot: ClickHouseParser._parse_primary_key
    override fun parsePrimaryKey(
        wrappedOptional: Boolean,
        inProps: Boolean,
        namedPrimaryKey: Boolean,
    ): Expression = super.parsePrimaryKey(
        wrappedOptional = wrappedOptional || inProps,
        inProps = inProps,
        namedPrimaryKey = namedPrimaryKey,
    )

    // sqlglot: ClickHouseParser._parse_on_property
    override fun parseOnProperty(): Expression? {
        val startIndex = index
        if (matchTextSeq("CLUSTER")) {
            val this_ = parseString() ?: parseIdVar()
            if (this_ != null) {
                return expression(OnCluster(args("this" to this_)))
            } else {
                retreat(startIndex)
            }
        }
        return null
    }

    // sqlglot: ClickHouseParser._parse_index_constraint
    open fun parseIndexConstraint(kind: String? = null): Expression {
        // INDEX name1 expr TYPE type1(args) GRANULARITY value
        val this_ = parseIdVar()
        val expr = parseAssignment()

        val indexType: kotlin.Any? =
            if (matchTextSeq("TYPE")) (parseFunction() ?: parseVar()) else false

        val granularity: kotlin.Any? = if (matchTextSeq("GRANULARITY")) parseTerm() else false

        return expression(
            IndexColumnConstraint(
                args(
                    "this" to this_,
                    "expression" to expr,
                    "index_type" to indexType,
                    "granularity" to granularity,
                )
            )
        )
    }

    // sqlglot: ClickHouseParser._parse_partition
    // https://clickhouse.com/docs/en/sql-reference/statements/alter/partition
    override fun parsePartition(): Expression? {
        if (!match(TokenType.PARTITION)) return null

        val expressions: List<Expression> = if (matchTextSeq("ID")) {
            // Corresponds to the PARTITION ID <string_value> syntax
            listOf(expression(PartitionId(args("this" to parseString()))))
        } else {
            parseExpressions()
        }

        return expression(Partition(args("expressions" to expressions)))
    }

    // sqlglot: ClickHouseParser._parse_alter_table_replace
    open fun parseAlterTableReplace(): Expression? {
        val partition = parsePartition()

        if (partition == null || !match(TokenType.FROM)) return null

        return expression(
            ReplacePartition(args("expression" to partition, "source" to parseTableParts()))
        )
    }

    // sqlglot: ClickHouseParser._parse_alter_table_alter
    open fun parseAlterTableModify(): Expression? {
        parseNativeModify()?.let { return it }
        if (!match(TokenType.COLUMN, advance = false)) {
            val properties = parseProperties()
            if (properties != null) {
                return expression(
                    AlterModifySqlSecurity(args("expressions" to properties.expressionsArg))
                )
            }
            return null
        }

        val alter = parseAlterTableAlter()
        return if (currToken.exists && currToken.tokenType != TokenType.COMMA) null else alter
    }

    // sqlglot: ClickHouseParser._parse_definer
    override fun parseDefiner(): Expression? {
        match(TokenType.EQ)
        if (match(TokenType.CURRENT_USER)) {
            return DefinerProperty(args("this" to Var(args("this" to prevToken.text.uppercase()))))
        }
        return DefinerProperty(args("this" to parseString()))
    }

    // sqlglot: ClickHouseParser._parse_projection_def
    open fun parseProjectionDef(): Expression? {
        if (!match(TokenType.PROJECTION)) return null
        val name = parseIdVar() ?: return raiseError("Expected projection name")
        return parseNativeProjection(name)
    }

    // sqlglot: ClickHouseParser._parse_constraint
    override fun parseConstraint(): Expression? =
        super.parseConstraint() ?: parseProjectionDef()

    // sqlglot: ClickHouseParser._parse_alias — "SELECT <expr> APPLY(...)" is a query
    // modifier, so "APPLY" shouldn't be parsed as <expr>'s alias
    override fun parseAlias(this_: Expression?, explicit: Boolean): Expression? {
        if (matchPair(TokenType.APPLY, TokenType.L_PAREN, advance = false)) {
            return this_
        }

        return super.parseAlias(this_, explicit = explicit)
    }

    // sqlglot: ClickHouseParser._parse_expression — "SELECT <expr> [APPLY(func)] [...]]"
    override fun parseExpression(): Expression? {
        var this_ = super.parseExpression()

        while (matchPair(TokenType.APPLY, TokenType.L_PAREN)) {
            this_ = Apply(args("this" to this_, "expression" to parseVar(anyToken = true)))
            match(TokenType.R_PAREN)
        }

        return this_
    }

    // sqlglot: ClickHouseParser._parse_columns
    open fun parseColumns(): Expression {
        var this_: Expression = expression(Columns(args("this" to parseLambda())))

        while (nextToken.exists && matchTextSeq(")", "APPLY", "(")) {
            match(TokenType.R_PAREN)
            this_ = Apply(args("this" to this_, "expression" to parseVar(anyToken = true)))
        }
        return this_
    }

    // sqlglot: ClickHouseParser._parse_value — canonicalize VALUES into tuple-of-tuples
    override fun parseValue(values: Boolean): Expression? {
        val value = super.parseValue(values) ?: return null

        // In Clickhouse "SELECT * FROM VALUES (1, 2, 3)" generates a table with a single
        // column, in contrast to other dialects.
        val expressions = value.expressionsArg
        if (values && expressions.isNotEmpty() && expressions.last() !is Tuple) {
            value.set(
                "expressions",
                expressions.map { expr ->
                    expression(Tuple(args("expressions" to listOf((expr as Expression).unnest()))))
                },
            )
        }

        return value
    }

    // sqlglot: ClickHouseParser._parse_partitioned_by — ClickHouse allows custom
    // expressions as partition key
    override fun parsePartitionedBy(): Expression = expression(
        PartitionedByProperty(args("this" to parseAssignment()))
    )

    // sqlglot: ClickHouseParser._parse_detach
    open fun parseDetach(): Expression {
        val kind: kotlin.Any? = if (matchSet(dbCreatables)) prevToken.text.uppercase() else false
        val exists = parseExists()
        val this_ = parseTableParts()

        return expression(
            Detach(
                args(
                    "this" to this_,
                    "kind" to kind,
                    "exists" to exists,
                    "cluster" to (if (match(TokenType.ON)) parseOnProperty() else null),
                    "permanent" to matchTextSeq("PERMANENTLY"),
                    "sync" to matchTextSeq("SYNC"),
                )
            )
        )
    }

    // Accessor for the protected base parseFunctionArgs (used by the TUPLE/AND/OR/XOR
    // FUNCTION_PARSERS table entries)
    internal fun clickhouseFunctionArgs(alias: Boolean): MutableList<Expression> =
        parseFunctionArgs(alias = alias)

    // sqlglot: Parser._parse_connector_function (used by the AND/OR FUNCTION_PARSERS)
    internal fun parseConnectorFunction(factory: (Args) -> Expression): Expression {
        val fnArgs = clickhouseFunctionArgs(alias = false)
        if (fnArgs.isEmpty()) raiseError("Expected at least one argument")

        // Wrapped so the connector keeps its precedence in the parent context
        return Paren(args("this" to combineConnector(factory, fnArgs)))
    }

    // sqlglot: ClickHouseParser SETTINGS query-modifier body (the lambda advances past
    // the SETTINGS token before parsing the assignment list)
    internal fun parseSettingsModifier(): List<Expression> {
        advance()
        return parseCsv { parseAssignment() }
    }

    // sqlglot: ClickHouseParser FORMAT query-modifier body
    internal fun parseFormatModifier(): Expression? {
        advance()
        return parseIdVar()
    }

    companion object {
        // sqlglot: parsers.clickhouse.TIMESTAMP_TRUNC_UNITS — 'week' is skipped since
        // toStartOfWeek takes an extra mode argument
        val TIMESTAMP_TRUNC_UNITS: Set<String> = setOf(
            "MICROSECOND", "MILLISECOND", "SECOND", "MINUTE", "HOUR", "DAY",
            "MONTH", "QUARTER", "YEAR",
        )

        // sqlglot: parsers.clickhouse.AGG_FUNCTIONS
        val AGG_FUNCTIONS: Set<String> = setOf(
            "count", "min", "max", "sum", "avg", "any", "stddevPop", "stddevSamp",
            "varPop", "varSamp", "corr", "covarPop", "covarSamp", "entropy",
            "exponentialMovingAverage", "intervalLengthSum", "kolmogorovSmirnovTest",
            "mannWhitneyUTest", "median", "rankCorr", "sumKahan", "studentTTest",
            "welchTTest", "anyHeavy", "anyLast", "boundingRatio", "first_value",
            "last_value", "argMin", "argMax", "avgWeighted", "topK", "approx_top_sum",
            "topKWeighted", "deltaSum", "deltaSumTimestamp", "groupArray",
            "groupArrayLast", "groupConcat", "groupUniqArray", "groupArrayInsertAt",
            "groupArrayMovingAvg", "groupArrayMovingSum", "groupArraySample",
            "groupBitAnd", "groupBitOr", "groupBitXor", "groupBitmap", "groupBitmapAnd",
            "groupBitmapOr", "groupBitmapXor", "sumWithOverflow", "sumMap", "minMap",
            "maxMap", "skewSamp", "skewPop", "kurtSamp", "kurtPop", "uniq", "uniqExact",
            "uniqCombined", "uniqCombined64", "uniqHLL12", "uniqTheta", "quantile",
            "quantiles", "quantileExact", "quantileExactInclusive", "quantilesExact", "quantilesExactExclusive",
            "quantileExactLow", "quantilesExactLow", "quantileExactHigh",
            "quantilesExactHigh", "quantileExactWeighted", "quantilesExactWeighted",
            "quantileTiming", "quantilesTiming", "quantileTimingWeighted",
            "quantilesTimingWeighted", "quantileDeterministic", "quantilesDeterministic",
            "quantileTDigest", "quantilesTDigest", "quantileTDigestWeighted",
            "quantilesTDigestWeighted", "quantileBFloat16", "quantilesBFloat16",
            "quantileBFloat16Weighted", "quantilesBFloat16Weighted",
            "simpleLinearRegression", "stochasticLinearRegression",
            "stochasticLogisticRegression", "categoricalInformationValue", "contingency",
            "cramersV", "cramersVBiasCorrected", "theilsU", "maxIntersections",
            "maxIntersectionsPosition", "meanZTest", "quantileInterpolatedWeighted",
            "quantilesInterpolatedWeighted", "quantileGK", "quantilesGK", "sparkBar",
            "sumCount", "largestTriangleThreeBuckets", "histogram", "sequenceMatch",
            "sequenceCount", "windowFunnel", "retention", "uniqUpTo",
            "sequenceNextNode", "exponentialTimeDecayedAvg",
        )

        // sqlglot: parsers.clickhouse.AGG_FUNCTIONS_SUFFIXES (sorted longest-first)
        val AGG_FUNCTIONS_SUFFIXES: List<String> = listOf(
            "If", "Array", "ArrayIf", "Map", "SimpleState", "State", "Merge",
            "MergeState", "ForEach", "Distinct", "OrDefault", "OrNull", "Resample",
            "ArgMin", "ArgMax", "Tuple",
        ).sortedByDescending { it.length }

        // sqlglot: parsers.clickhouse.AGG_FUNC_MAPPING — memoized 0- and 1-suffix names
        val AGG_FUNC_MAPPING: Map<String, Pair<String, String?>> = buildMap {
            for (sfx in AGG_FUNCTIONS_SUFFIXES) {
                for (f in AGG_FUNCTIONS) {
                    put("$f$sfx", f to sfx)
                }
            }
            for (f in AGG_FUNCTIONS) put(f, f to null)
        }
    }
}

/**
 * Merged parser tables for ClickHouse (sqlglot: ClickHouseParser class-level dict merges).
 * Kept in an object so the merges happen once.
 */
object ClickhouseParserTables {

    // sqlglot: ClickHouseParser.FUNCTIONS (base minus TRANSFORM/APPROX_TOP_SUM plus
    // the ClickHouse-specific builders)
    val FUNCTIONS: Map<String, (List<Expression?>) -> Expression> = buildMap {
        putAll(BaseParserTables.FUNCTIONS)
        remove("TRANSFORM")
        remove("APPROX_TOP_SUM")
        for (name in listOf("REGEXPEXTRACT", "REGEXP_EXTRACT", "REGEXP_SUBSTR")) {
            put(name) { a ->
                RegexpExtract(
                    args(
                        "this" to seqGet(a, 0),
                        "expression" to seqGet(a, 1),
                        "group" to seqGet(a, 2),
                    )
                )
            }
        }
        for (unit in ClickhouseParser.TIMESTAMP_TRUNC_UNITS) {
            put("TOSTARTOF$unit", buildTimestampTrunc(unit))
        }
        put("ANY", fromArgList(listOf("this"), false) { AnyValue(it) })
        put("ARRAYCOMPACT", fromArgList(listOf("this"), false) { ArrayCompact(it) })
        put("ARRAYCONCAT", fromArgList(listOf("this", "expressions", "null_propagation"), true) { ArrayConcat(it) })
        put("ARRAYDISTINCT", fromArgList(listOf("this", "check_null"), false) { ArrayDistinct(it) })
        put("ARRAYEXCEPT", fromArgList(listOf("this", "expression", "is_multiset"), false) { ArrayExcept(it) })
        put("ARRAYSUM", fromArgList(listOf("this", "expression"), false) { ArraySum(it) })
        put("ARRAYMAX", fromArgList(listOf("this"), false) { ArrayMax(it) })
        put("ARRAYMIN", fromArgList(listOf("this"), false) { ArrayMin(it) })
        put("ARRAYREVERSE", fromArgList(listOf("this"), false) { ArrayReverse(it) })
        put("ARRAYSLICE", fromArgList(listOf("this", "start", "end", "step", "zero_based"), false) { ArraySlice(it) })
        put("ARRAYFILTER") { a ->
            if (a.size > 2) Anonymous(args("this" to "arrayFilter", "expressions" to a))
            else ArrayFilter(args("this" to seqGet(a, 1), "expression" to seqGet(a, 0)))
        }
        put("ARRAYMAP") { a ->
            if (a.size > 2) Anonymous(args("this" to "arrayMap", "expressions" to a))
            else Transform(args("this" to seqGet(a, 1), "expression" to seqGet(a, 0)))
        }
        put("CURRENTDATABASE", fromArgList(listOf(), false) { CurrentDatabase(it) })
        put("CURRENTSCHEMAS", fromArgList(listOf("this"), false) { CurrentSchemas(it) })
        put("COUNTIF", ::buildCountIf)
        put("CITYHASH64", fromArgList(listOf("expressions"), true) { CityHash64(it) })
        put("COSINEDISTANCE", fromArgList(listOf("this", "expression"), false) { CosineDistance(it) })
        put("VERSION", fromArgList(listOf(), false) { CurrentVersion(it) })
        put("DATE_ADD", buildDateDelta({ a: Args -> DateAdd(a) }))
        put("DATEADD", buildDateDelta({ a: Args -> DateAdd(a) }))
        put("DATE_DIFF", buildDateDelta({ a: Args -> DateDiff(a) }, supportsTimezone = true))
        put("DATEDIFF", buildDateDelta({ a: Args -> DateDiff(a) }, supportsTimezone = true))
        put("DATE_FORMAT", buildDatetimeFormat { a: Args -> TimeToStr(a) })
        put("DATE_SUB", buildDateDelta({ a: Args -> DateSub(a) }))
        put("DATESUB", buildDateDelta({ a: Args -> DateSub(a) }))
        put("DATETRUNC", fromArgList(listOf("unit", "this", "zone", "input_type_preserved"), false) { DateTrunc(it) })
        put("FORMATDATETIME", buildDatetimeFormat { a: Args -> TimeToStr(a) })
        put("HAS", fromArgList(listOf("this", "expression", "ensure_variant", "check_null"), false) { ArrayContains(it) })
        put("ILIKE", buildDialectLike({ a: Args -> ILike(a) }))
        put("JSONEXTRACTRAW") { a -> buildClickhouseJsonExtractPath(a, raw = true) }
        put("JSONEXTRACTSTRING") { a -> buildClickhouseJsonExtractPath(a, raw = false) }
        put("LENGTH") { a -> Length(args("this" to seqGet(a, 0), "binary" to true)) }
        put("LIKE", buildDialectLike({ a: Args -> Like(a) }))
        // NOTE (sqlglot parity): the Python key is "L2Distance", which never matches the
        // parser's uppercased lookup — kept verbatim so behavior is identical.
        put("L2Distance", fromArgList(listOf("this", "expression"), false) { EuclideanDistance(it) })
        put("MAP", ::buildVarMap)
        put("MATCH", fromArgList(listOf("this", "expression", "flag", "full_match"), false) { RegexpLike(it) })
        put("NOTLIKE", buildDialectLike({ a: Args -> Like(a) }, notLike = true))
        put("PARSEDATETIME", buildDatetimeFormat { a: Args -> ParseDatetime(a) })
        put("RANDCANONICAL", fromArgList(listOf("this", "lower", "upper"), false) { Rand(it) })
        put("STR_TO_DATE", ::buildStrToDate)
        put("TIMESTAMP_SUB", buildDateDelta({ a: Args -> TimestampSub(a) }))
        put("TIMESTAMPSUB", buildDateDelta({ a: Args -> TimestampSub(a) }))
        put("TIMESTAMP_ADD", buildDateDelta({ a: Args -> TimestampAdd(a) }))
        put("TIMESTAMPADD", buildDateDelta({ a: Args -> TimestampAdd(a) }))
        put("TOMONDAY", buildTimestampTrunc("WEEK"))
        put("UNIQ", fromArgList(listOf("this", "accuracy"), false) { ApproxDistinct(it) })
        put("MD5", fromArgList(listOf("this", "expressions"), true) { MD5Digest(it) })
        put("SHA256") { a ->
            SHA2(args("this" to seqGet(a, 0), "length" to Literal.number("256")))
        }
        put("SHA512") { a ->
            SHA2(args("this" to seqGet(a, 0), "length" to Literal.number("512")))
        }
        put("SPLITBYCHAR", ::buildSplitByChar)
        put("SPLITBYREGEXP", buildSplit { a: Args -> RegexpSplit(a) })
        put("SPLITBYSTRING", buildSplit { a: Args -> Split(a) })
        put(
            "SUBSTRINGINDEX",
            fromArgList(listOf("this", "delimiter", "count"), false) { SubstringIndex(it) },
        )
        put("TOTYPENAME", fromArgList(listOf("this"), false) { Typeof(it) })
        put("TRIMBOTH", fromArgList(listOf("this", "expression", "position", "collation"), false) { Trim(it) })
        put("TRIMLEFT", ::buildTrim)
        put("TRIMRIGHT") { a -> buildTrim(a, isLeft = false) }
        put(
            "EDITDISTANCE",
            fromArgList(
                listOf("this", "expression", "ins_cost", "del_cost", "sub_cost", "max_dist"),
                false,
            ) { Levenshtein(it) },
        )
        put(
            "JAROWINKLERSIMILARITY",
            fromArgList(
                listOf("this", "expression", "case_insensitive", "integer_scale"), false
            ) { JarowinklerSimilarity(it) },
        )
        put(
            "LEVENSHTEINDISTANCE",
            fromArgList(
                listOf("this", "expression", "ins_cost", "del_cost", "sub_cost", "max_dist"),
                false,
            ) { Levenshtein(it) },
        )
        put("UTCTIMESTAMP", fromArgList(listOf("this"), false) { UtcTimestamp(it) })
        // sqlglot: parser.build_logarithm with ClickHouse.LOG_BASE_FIRST=None and
        // ClickHouseParser.LOG_DEFAULTS_TO_LN=True
        put("LOG") { a ->
            val this_ = seqGet(a, 0)
            val expr = seqGet(a, 1)
            if (expr != null) Log(args("this" to expr, "expression" to this_))
            else Ln(args("this" to this_))
        }
    }

    // sqlglot: ClickHouseParser.FUNC_TOKENS, and brikk-native DICTIONARY: the dictionary(...) table function
    val FUNC_TOKENS: Set<TokenType> = BaseParserTables.FUNC_TOKENS + setOf(
        TokenType.AND, TokenType.FILE, TokenType.OR, TokenType.SET, TokenType.VIEW, TokenType.DICTIONARY, TokenType.PASTE,
    )

    // sqlglot: ClickHouseParser.RESERVED_TOKENS = base - {SELECT}
    val RESERVED_TOKENS: Set<TokenType> =
        BaseParserTables.RESERVED_TOKENS - TokenType.SELECT

    // sqlglot: ClickHouseParser.ID_VAR_TOKENS
    val ID_VAR_TOKENS: Set<TokenType> = BaseParserTables.ID_VAR_TOKENS + setOf(TokenType.LIKE, TokenType.PASTE)

    // sqlglot: ClickHouseParser.FUNCTION_PARSERS (base minus MATCH)
    val FUNCTION_PARSERS: Map<String, (Parser) -> Expression?> =
        (BaseParserTables.FUNCTION_PARSERS - "MATCH") + mapOf<String, (Parser) -> Expression?>(
            "TRY_CAST" to { p -> p.parseCast(false, safe = true)?.also { it.meta["clickhouse_name"] = "TRY_CAST" } },
            "REMOTE" to { p -> (p as ClickhouseParser).parseRemoteFunction() },
            "REMOTESECURE" to { p -> (p as ClickhouseParser).parseRemoteFunction() },
            "CLUSTER" to { p -> (p as ClickhouseParser).parseRemoteFunction() },
            "CLUSTERALLREPLICAS" to { p -> (p as ClickhouseParser).parseRemoteFunction() },
            "ARRAYJOIN" to { p ->
                p.expression(Explode(args("this" to (p as ClickhouseParser).parseExpression())))
            },
            "GROUPCONCAT" to { p -> (p as ClickhouseParser).parseGroupConcat() },
            "QUANTILE" to { p -> (p as ClickhouseParser).parseQuantile() },
            "MEDIAN" to { p -> (p as ClickhouseParser).parseQuantile() },
            "COLUMNS" to { p -> (p as ClickhouseParser).parseColumns() },
            "TUPLE" to { p ->
                Struct(args("expressions" to (p as ClickhouseParser).clickhouseFunctionArgs(alias = true)))
            },
            "AND" to { p ->
                (p as ClickhouseParser).parseConnectorFunction { a: Args -> And(a) }
            },
            "OR" to { p ->
                (p as ClickhouseParser).parseConnectorFunction { a: Args -> Or(a) }
            },
            "XOR" to { p ->
                combineConnector({ a: Args -> Xor(a) }, (p as ClickhouseParser).clickhouseFunctionArgs(alias = false))
            },
            "VIEW" to { p ->
                p.expression(
                    Anonymous(
                        args(
                            "this" to "view",
                            "expressions" to listOf((p as ClickhouseParser).parseSelect()),
                        )
                    )
                )
            },
        )

    // sqlglot: ClickHouseParser.PROPERTY_PARSERS (base minus DYNAMIC plus ENGINE/UUID)
    val PROPERTY_PARSERS: Map<String, (Parser, Parser.PropertyKwargs) -> kotlin.Any?> =
        (BaseParserTables.PROPERTY_PARSERS - "DYNAMIC") +
            mapOf<String, (Parser, Parser.PropertyKwargs) -> kotlin.Any?>(
                "ENGINE" to { p, _ -> (p as ClickhouseParser).parseEngineProperty() },
                // sqlglot #7990: refreshable materialized views
                "REFRESH" to { p, _ -> (p as ClickhouseParser).parseAutoRefreshProperty() },
                "UUID" to { p, _ ->
                    p.expression(
                        dev.brikk.house.sql.ast.UuidProperty(args("this" to p.parseString()))
                    )
                },
            )

    // sqlglot: ClickHouseParser.NO_PAREN_FUNCTION_PARSERS (base minus ANY)
    val NO_PAREN_FUNCTION_PARSERS: Map<String, (Parser) -> Expression?> =
        BaseParserTables.NO_PAREN_FUNCTION_PARSERS - "ANY"

    // sqlglot: ClickHouseParser.NO_PAREN_FUNCTIONS (base minus CURRENT_TIMESTAMP)
    val NO_PAREN_FUNCTIONS: Map<TokenType, () -> Expression> =
        BaseParserTables.NO_PAREN_FUNCTIONS - TokenType.CURRENT_TIMESTAMP

    // sqlglot: ClickHouseParser.RANGE_PARSERS (plus GLOBAL [NOT] IN)
    val RANGE_PARSERS: Map<TokenType, (Parser, Expression?) -> Expression?> =
        BaseParserTables.RANGE_PARSERS + mapOf<TokenType, (Parser, Expression?) -> Expression?>(
            TokenType.GLOBAL to { p, this_ -> (p as ClickhouseParser).parseGlobalIn(this_) },
        )

    // sqlglot: ClickHouseParser.COLUMN_OPERATORS (base minus PLACEHOLDER plus DOTCARET)
    val COLUMN_OPERATORS: Map<TokenType, ((Parser, Expression?, Expression?) -> Expression?)?> =
        (BaseParserTables.COLUMN_OPERATORS - TokenType.PLACEHOLDER) +
            mapOf<TokenType, ((Parser, Expression?, Expression?) -> Expression?)?>(
                TokenType.DOTCARET to { p, this_, field ->
                    p.expression(NestedJSONSelect(args("this" to this_, "expression" to field)))
                },
            )

    // sqlglot: ClickHouseParser.JOIN_KINDS
    val JOIN_KINDS: Set<TokenType> = BaseParserTables.JOIN_KINDS + setOf(
        TokenType.ALL, TokenType.ANY, TokenType.ASOF, TokenType.ARRAY,
    )

    // sqlglot: ClickHouseParser.TABLE_ALIAS_TOKENS
    val TABLE_ALIAS_TOKENS: Set<TokenType> = (BaseParserTables.TABLE_ALIAS_TOKENS + TokenType.PASTE) - setOf(
        TokenType.ALL, TokenType.ANY, TokenType.ARRAY, TokenType.ASOF, TokenType.FINAL,
        TokenType.FORMAT, TokenType.SETTINGS,
    )

    // sqlglot: ClickHouseParser.ALIAS_TOKENS
    val ALIAS_TOKENS: Set<TokenType> = (BaseParserTables.ALIAS_TOKENS + TokenType.PASTE) - setOf(
        TokenType.FORMAT, TokenType.SETTINGS,
    )

    // sqlglot: ClickHouseParser.QUERY_MODIFIER_PARSERS (plus SETTINGS/FORMAT)
    val QUERY_MODIFIER_PARSERS: Map<TokenType, (Parser) -> Pair<String, kotlin.Any?>> =
        BaseParserTables.QUERY_MODIFIER_PARSERS +
            mapOf<TokenType, (Parser) -> Pair<String, kotlin.Any?>>(
                TokenType.SETTINGS to { p ->
                    "settings" to (p as ClickhouseParser).parseSettingsModifier()
                },
                TokenType.FORMAT to { p ->
                    "format" to (p as ClickhouseParser).parseFormatModifier()
                },
            )

    // sqlglot: ClickHouseParser.CONSTRAINT_PARSERS (plus INDEX/CODEC/ASSUME)
    val CONSTRAINT_PARSERS: Map<String, (Parser) -> Expression?> =
        BaseParserTables.CONSTRAINT_PARSERS + mapOf<String, (Parser) -> Expression?>(
            "INDEX" to { p -> (p as ClickhouseParser).parseIndexConstraint() },
            "CODEC" to { p -> p.parseCompress() },
            "ASSUME" to { p -> (p as ClickhouseParser).parseAssumeConstraint() },
        )

    // sqlglot: ClickHouseParser.SCHEMA_UNNAMED_CONSTRAINTS (plus INDEX minus CHECK)
    val SCHEMA_UNNAMED_CONSTRAINTS: Set<String> =
        (BaseParserTables.SCHEMA_UNNAMED_CONSTRAINTS + "INDEX") - "CHECK"

    // sqlglot: ClickHouseParser.PLACEHOLDER_PARSERS (plus {name: Type})
    val PLACEHOLDER_PARSERS: Map<TokenType, (Parser) -> Expression?> =
        BaseParserTables.PLACEHOLDER_PARSERS + mapOf<TokenType, (Parser) -> Expression?>(
            TokenType.L_BRACE to { p -> (p as ClickhouseParser).parseQueryParameter() },
        )

    // sqlglot: ClickHouseParser.STATEMENT_PARSERS (plus DETACH)
    val STATEMENT_PARSERS: Map<TokenType, (Parser) -> Expression> =
        BaseParserTables.STATEMENT_PARSERS + mapOf<TokenType, (Parser) -> Expression>(
            TokenType.DETACH to { p -> (p as ClickhouseParser).parseDetach() },
        )
}
