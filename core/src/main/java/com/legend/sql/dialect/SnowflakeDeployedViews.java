// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.DialectCapability;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * {@link DeployedViews} on Snowflake. Each statement stands by itself: a view or a function is put in place of the one
 * before it whole, with its grants ({@code CREATE OR REPLACE ... COPY GRANTS}), and nothing undoes the ones before it
 * where a later one breaks. A function of other parameter types is another function to Snowflake, so the old ones are
 * dropped once the new are made. What a schema holds is asked with {@code SHOW}, which reads no table: a statement that
 * needs its rows follows it in the same text ({@code ->>}), where {@code $1} is the answer before it and {@code $2} the
 * one before that.
 */
final class SnowflakeDeployedViews extends DeployedViews {

    private static final String MARKED = "'\\\\(access point ([^ ]+), deployed by legend-lite\\\\)$'";

    SnowflakeDeployedViews(Snowflake dialect) {
        super(dialect);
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

    /** {@inheritDoc} One for each schema. */
    @Override
    public List<RenderedStatement> othersRefused(List<Made> made) {
        List<RenderedStatement> refused = new ArrayList<>();
        for (String schema : schemas(made)) {
            refused.add(dialect.collectingRaises(() -> new RenderedStatement(views(schema) + " ->> " + functions(schema)
                    + " ->> SELECT CASE" + made.stream().filter(m -> m.schema().equals(schema)).map(m -> " WHEN COUNT_IF(o.\"n\" = "
                            + literal(held(m.name())) + " AND NOT ENDSWITH(COALESCE(o.\"c\", ''), " + literal(mark(m.path()))
                            + ")) > 0 THEN " + taken(m)).collect(Collectors.joining()) + " ELSE NULL END FROM (SELECT \"name\""
                    + " AS \"n\", \"comment\" AS \"c\" FROM $2 UNION ALL SELECT \"name\", \"description\" FROM $1) AS o",
                    List.of())));
        }
        return refused;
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
            StringBuilder text = new StringBuilder("EXECUTE IMMEDIATE $$ DECLARE f CURSOR FOR SELECT '\"' || REPLACE(\"name\","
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
            String whole = text.append(" END; $$").toString();
            if (whole.indexOf("$$", whole.indexOf("$$") + 2) != whole.length() - 2) {
                throw new DialectCapability("a name in the schema " + schema + " holds $$, which ends a text Snowflake runs"
                        + " as one");
            }
            tidied.add(whole);
        }
        return tidied;
    }

    /** A parameter's type as {@code SHOW USER FUNCTIONS} writes it. */
    private static String shown(SqlType type) {
        String shown = SHOWN.get(type);
        if (shown == null) {
            throw new DialectCapability("a function's parameter of type " + type + " on Snowflake: how its catalog writes"
                    + " that type is not measured");
        }
        return shown;
    }

    private static final java.util.Map<SqlType, String> SHOWN = java.util.Map.of(SqlType.Scalar.VARCHAR, "VARCHAR",
            SqlType.Scalar.BIGINT, "NUMBER", SqlType.Scalar.DOUBLE, "FLOAT", SqlType.Scalar.BOOLEAN, "BOOLEAN",
            SqlType.Scalar.DATE, "DATE", SqlType.Scalar.TIMESTAMP, "TIMESTAMP_NTZ");

    /** {@inheritDoc} Every schema's views and functions asked for first, the last schema's nearest. */
    @Override
    public String answer(List<Made> made, List<Unmade> unmade) {
        List<String> schemas = schemas(made);
        List<String> rows = known(made, unmade, c -> "\"" + c + "\"");
        StringBuilder asked = new StringBuilder();
        for (int i = 0; i < schemas.size(); i++) {
            String schema = schemas.get(i);
            asked.append(views(schema)).append(" ->> ").append(functions(schema)).append(" ->> ");
            int functions = 2 * (schemas.size() - i) - 1;
            rows.add(left(rows.size(), schema, "comment", "view", functions + 1, made));
            rows.add(left(rows.size(), schema, "description", "function", functions, made));
        }
        return asked + "SELECT a.\"" + ANSWER.get(0) + "\", a.\"" + ANSWER.get(1) + "\", a.\"" + ANSWER.get(2) + "\" FROM ("
                + String.join(" UNION ALL ", rows) + ") AS a ORDER BY a.\"ord\", a.\"" + ANSWER.get(1) + "\"";
    }

    /** The rows of what {@code schema} holds of a {@code kind}, by the mark in its {@code comment}, that no access point
     *  of {@code made} makes: read from the answer {@code back} statements before. */
    private String left(int order, String schema, String comment, String kind, int back, List<Made> made) {
        String path = "REGEXP_SUBSTR(\"" + comment + "\", " + MARKED + ", 1, 1, 'e', 1)";
        return "SELECT " + order + ", " + path + ", " + literal(held(schema) + ".") + " || \"name\", " + literal("left over "
                + kind) + " FROM $" + back + " WHERE " + path + " NOT IN (" + paths(made) + ")";
    }
}
