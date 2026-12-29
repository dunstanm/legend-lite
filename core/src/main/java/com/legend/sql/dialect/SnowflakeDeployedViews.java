// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.DialectCapability;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@link DeployedViews} on Snowflake. Each statement stands by itself: a view or a function is put in place of the one
 * before it whole, with its grants ({@code CREATE OR REPLACE ... COPY GRANTS}), and nothing undoes the ones before it
 * where a later one breaks. A function of other parameter types is another function to Snowflake, so the old ones are
 * dropped once the new are made. What a schema holds is asked with {@code SHOW}, which reads no table: a statement that
 * needs its rows follows it in the same text ({@code ->>}), where {@code $1} is the answer before it and {@code $2} the
 * one before that. Such a text is one statement of its own ({@link #one}), since a request of several statements, as a
 * page sends a deploy, takes no {@code ->>} between them.
 */
final class SnowflakeDeployedViews extends DeployedViews {

    private static final String MARKED = "'\\\\(access point ([^ ]+), deployed by legend-lite\\\\)$'";

    SnowflakeDeployedViews(Snowflake dialect) {
        super(dialect);
    }

    @Override
    public boolean ownersRights() {
        return true;
    }

    /** {@inheritDoc} By Snowflake's own numbers: its SQLSTATE of a function that is not there is a syntax error's. A reader of a
     *  view who may not use its database is told that their session has none. */
    @Override
    List<Refusal> refusals(com.legend.sql.SqlSource.Deployed read) {
        return List.of(new Refusal(RaiseKind.PRODUCT_NOT_FOUND, read.arguments().isEmpty() ? List.of("2003", "90105")
                : List.of("2143")));
    }

    @Override
    public String held(String name) {
        return name.toUpperCase(Locale.ROOT);
    }

    private String schema(String schema) {
        return dialect.storedName(schema, false);
    }

    private String views(String schema) {
        return "SHOW VIEWS IN SCHEMA " + schema(schema);
    }

    private String functions(String schema) {
        return "SHOW USER FUNCTIONS IN SCHEMA " + schema(schema);
    }

    /** {@code text}, for {@code schema}, as one statement. */
    private static String one(String text, String schema) {
        if (text.contains("$$")) {
            throw new DialectCapability("a name in the schema " + schema + " holds $$, which ends a text Snowflake runs"
                    + " as one");
        }
        return "EXECUTE IMMEDIATE $$ " + text + " $$";
    }

    /** {@inheritDoc} One for each schema. */
    @Override
    public List<RenderedStatement> othersRefused(List<Made> made) {
        List<RenderedStatement> refused = new ArrayList<>();
        for (String schema : schemas(made)) {
            refused.add(dialect.collectingRaises(() -> new RenderedStatement(one(views(schema) + " ->> " + functions(schema)
                    + " ->> SELECT CASE" + made.stream().filter(m -> m.schema().equals(schema)).map(m -> " WHEN COUNT_IF(o.\"n\" = "
                            + literal(held(m.name())) + " AND NOT ENDSWITH(COALESCE(o.\"c\", ''), " + literal(mark(m.path()))
                            + ")) > 0 THEN " + taken(m)).collect(Collectors.joining()) + " ELSE NULL END FROM (SELECT \"name\""
                    + " AS \"n\", \"comment\" AS \"c\" FROM $2 UNION ALL SELECT \"name\", \"description\" FROM $1) AS o", schema),
                    List.of())));
        }
        return refused;
    }

    /** {@inheritDoc} Snowflake tells code that runs with its owner's rights a user only where the owning role may read
     *  the session. One text: a secure view that asks, owned as the ones about to be made and in the first one's schema,
     *  read and dropped, and only then the answer judged, so that a refusal leaves no view behind. A temporary one:
     *  each session's own, so two deploys at once do not read or drop each other's. */
    @Override
    public List<RenderedStatement> readerTold(List<Made> asking) {
        if (asking.isEmpty()) {
            return List.of();
        }
        String schema = asking.getFirst().schema();
        String probe = schema(schema) + ".\"LEGEND_LITE$READER\"";
        return List.of(dialect.collectingRaises(() -> new RenderedStatement(one("CREATE OR REPLACE SECURE TEMPORARY VIEW " + probe
                + " AS SELECT " + dialect.newWriter().expr(SqlExpr.Call.of(SqlFn.CURRENT_USER_FN), 0).text() + " AS \"WHO\""
                + " ->> SELECT \"WHO\" FROM " + probe + " ->> DROP VIEW " + probe + " ->> SELECT CASE WHEN \"WHO\" IS NULL THEN "
                + untold(asking) + " ELSE NULL END FROM $2", schema), List.of())));
    }

    @Override
    public List<String> making(SqlDdl.CreateView view, Made made) {
        return List.of(dialect.render(view));
    }

    @Override
    public List<String> making(SqlDdl.CreateFunction function, Made made) {
        return List.of(dialect.render(function));
    }

    /** {@inheritDoc} One text for each schema: its functions asked for, and each one of a name made here dropped unless it
     *  is the one made; then its views, where a function was made, and each one of a function's name dropped. */
    @Override
    public List<String> tidying(List<Made> made) {
        List<String> tidied = new ArrayList<>();
        for (String schema : schemas(made)) {
            List<Made> its = made.stream().filter(m -> m.schema().equals(schema)).toList();
            String stale = its.stream().map(m -> "(\"name\" = " + literal(held(m.name())) + (m.parameters() == null ? ""
                    : " AND SPLIT_PART(\"arguments\", ' RETURN ', 1) <> " + literal(held(m.name()) + "(" + m.parameters()
                            .stream().map(SnowflakeDeployedViews::shown).collect(Collectors.joining(", ")) + ")")) + ")")
                    .collect(Collectors.joining(" OR "));
            // a function is named by its name and its parameter types, which follow its name in what SHOW says of it
            StringBuilder text = new StringBuilder("DECLARE f CURSOR FOR SELECT '\"' || REPLACE(\"name\","
                    + " '\"', '\"\"') || '\"' || SUBSTR(SPLIT_PART(\"arguments\", ' RETURN ', 1), LENGTH(\"name\") + 1) AS \"its\""
                    + " FROM TABLE(RESULT_SCAN(LAST_QUERY_ID())) WHERE " + stale + ";");
            List<Made> functions = its.stream().filter(m -> m.parameters() != null).toList();
            if (!functions.isEmpty()) {
                text.append(" v CURSOR FOR SELECT '\"' || REPLACE(\"name\", '\"', '\"\"') || '\"' AS \"its\" FROM"
                        + " TABLE(RESULT_SCAN(LAST_QUERY_ID())) WHERE \"name\" IN (").append(functions.stream().map(m ->
                                literal(held(m.name()))).collect(Collectors.joining(", "))).append(");");
            }
            String in = literal(schema(schema) + ".");
            text.append(" BEGIN ").append(functions(schema)).append("; FOR r IN f DO EXECUTE IMMEDIATE 'DROP FUNCTION ' || ")
                    .append(in).append(" || r.\"its\"; END FOR;");
            if (!functions.isEmpty()) {
                text.append(" ").append(views(schema)).append("; FOR r IN v DO EXECUTE IMMEDIATE 'DROP VIEW ' || ").append(in)
                        .append(" || r.\"its\"; END FOR;");
            }
            tidied.add(one(text.append(" END;").toString(), schema));
        }
        return tidied;
    }

    /** A parameter's type as {@code SHOW USER FUNCTIONS} writes it. */
    private static String shown(SqlType type) {
        // a decimal's digits and a list's type are not in a signature
        String shown = type instanceof SqlType.Decimal ? "NUMBER" : type instanceof SqlType.Array ? "ARRAY" : SHOWN.get(type);
        if (shown == null) {
            throw new DialectCapability("a function's parameter of type " + type + " on Snowflake: how its catalog writes"
                    + " that type is not measured");
        }
        return shown;
    }

    private static final java.util.Map<SqlType, String> SHOWN = java.util.Map.of(SqlType.Scalar.VARCHAR, "VARCHAR",
            SqlType.Scalar.BIGINT, "NUMBER", SqlType.Scalar.DOUBLE, "FLOAT", SqlType.Scalar.BOOLEAN, "BOOLEAN",
            SqlType.Scalar.DATE, "DATE", SqlType.Scalar.TIMESTAMP, "TIMESTAMP_NTZ");

    /** {@inheritDoc} What the schemas hold is read from the database's own catalog views, which answer nothing for a
     *  schema that is not there, where {@code SHOW} refuses one. */
    @Override
    public String answer(List<Made> made, List<Unmade> unmade, List<String> schemas, List<SqlDdl.CreateTable> tables) {
        java.util.function.UnaryOperator<String> column = c -> "\"" + c + "\"";
        List<String> rows = known(made, unmade, column);
        String in = listed(schemas.stream().map(this::held));
        String path = "REGEXP_SUBSTR(o.\"c\", " + MARKED + ", 1, 1, 'e', 1)";
        rows.add(row(rows.size(), path, "o.\"s\" || '.' || o.\"n\"", "'left over ' || o.\"k\"", column) + " FROM (SELECT"
                + " TABLE_SCHEMA AS \"s\", TABLE_NAME AS \"n\", COMMENT AS \"c\", 'view' AS \"k\" FROM INFORMATION_SCHEMA.VIEWS"
                + " WHERE TABLE_SCHEMA IN (" + in + ") UNION ALL SELECT FUNCTION_SCHEMA, FUNCTION_NAME, COMMENT, 'function'"
                + " FROM INFORMATION_SCHEMA.FUNCTIONS WHERE FUNCTION_SCHEMA IN (" + in + ")) AS o WHERE " + path + " NOT IN ("
                + paths(made) + ")");
        rows.add(row(rows.size(), "NULL", "TABLE_SCHEMA || '.' || TABLE_NAME", literal(STRAY), column)
                + " FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_TYPE = 'BASE TABLE' AND TABLE_SCHEMA IN (" + listed(Stream.concat(
                        schemas.stream().map(this::held), tables.stream().map(this::heldSchema)))
                + ") AND TABLE_SCHEMA || '.' || TABLE_NAME NOT IN (" + listed(tables.stream().map(this::heldName)) + ")");
        return "SELECT a.\"" + ANSWER.get(0) + "\", a.\"" + ANSWER.get(1) + "\", a.\"" + ANSWER.get(2) + "\" FROM ("
                + String.join(" UNION ALL ", rows) + ") AS a ORDER BY a.\"ord\", a.\"" + ANSWER.get(1) + "\"";
    }
}
