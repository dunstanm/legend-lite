// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@link DeployedViews} on Postgres. Making either is undone with its transaction. A view or a function is put in place
 * of the one before it with its rights kept where Postgres can ({@code CREATE OR REPLACE}), and dropped and made again
 * where it cannot: a view of other columns, a function that returns others. A function of other parameter types is
 * another function to Postgres, so the old one is dropped. A new function is one anybody may call, so lite takes that
 * right back as it makes one.
 */
final class PostgresDeployedViews extends DeployedViews {

    /** The views and the functions of the database: each one's schema, name, comment and kind. */
    private static final String HELD = "(SELECT n.nspname AS s, c.relname AS n, obj_description(c.oid, 'pg_class') AS c,"
            + " 'view' AS k FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE c.relkind = 'v' UNION ALL"
            + " SELECT n.nspname, p.proname, obj_description(p.oid, 'pg_proc'), 'function' FROM pg_proc p JOIN"
            + " pg_namespace n ON n.oid = p.pronamespace)";

    private static final String MARKED = "'\\(access point ([^ ]+), deployed by legend-lite\\)$'";

    /** What begins and ends a text Postgres runs as one block. */
    private static final String BLOCK = "$lite$";

    PostgresDeployedViews(Postgres dialect) {
        super(dialect);
    }

    @Override
    public boolean ownersRights() {
        return true;
    }

    /** {@inheritDoc} A view that is not there, in a schema or without; a function, and its schema; then a right. */
    @Override
    List<Refusal> refusals(com.legend.sql.SqlSource.Deployed read) {
        return List.of(new Refusal(RaiseKind.PRODUCT_NOT_DEPLOYED, read.arguments().isEmpty() ? List.of("42P01")
                : List.of("42883", "3F000")), new Refusal(RaiseKind.PRODUCT_NOT_ALLOWED, List.of("42501")));
    }

    @Override
    public String held(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    @Override
    public List<RenderedStatement> othersRefused(List<Made> made) {
        return List.of(dialect.collectingRaises(() -> new RenderedStatement("SELECT CASE" + made.stream().map(m -> {
            String mark = mark(m.path());
            return " WHEN count(*) FILTER (WHERE " + is("o.s", "o.n", m) + " AND right(coalesce(o.c, ''), "
                    + mark.codePointCount(0, mark.length()) + ") <> " + literal(mark) + ") > 0 THEN " + taken(m);
        }).collect(Collectors.joining()) + " ELSE NULL END FROM " + HELD + " AS o", List.of())));
    }

    private String is(String schema, String name, Made m) {
        return schema + " = " + literal(held(m.schema())) + " AND " + name + " = " + literal(held(m.name()));
    }

    /** {@inheritDoc} Any function of its name is lite's own by now, and goes. */
    @Override
    public List<String> making(SqlDdl.CreateView view, Made made) {
        String make = block(dialect.render(view));
        return List.of("DO " + BLOCK + " DECLARE f regprocedure; BEGIN " + dropping(made, null) + " BEGIN " + make
                + "; EXCEPTION WHEN invalid_table_definition THEN DROP VIEW " + named(made) + "; " + make + "; END; END "
                + BLOCK, "COMMENT ON VIEW " + named(made) + " IS " + literal(view.comment()));
    }

    @Override
    public List<String> making(SqlDdl.CreateFunction function, Made made) {
        String make = block(dialect.render(function));
        String its = named(made) + "(" + function.parameters().stream().map(p -> dialect.argumentType(p.type()))
                .collect(Collectors.joining(", ")) + ")";
        String found = "to_regprocedure(" + literal(its) + ")";
        String anew = make + "; REVOKE ALL ON FUNCTION " + its + " FROM PUBLIC;";
        return List.of("DO " + BLOCK + " DECLARE f regprocedure; BEGIN IF EXISTS (SELECT FROM pg_class c JOIN pg_namespace n"
                + " ON n.oid = c.relnamespace WHERE " + is("n.nspname", "c.relname", made) + " AND c.relkind = 'v') THEN DROP"
                + " VIEW " + named(made) + "; END IF; " + dropping(made, found) + " IF " + found + " IS NULL THEN " + anew
                + " ELSE BEGIN " + make + "; EXCEPTION WHEN invalid_function_definition THEN DROP FUNCTION " + its + "; "
                + anew + " END; END IF; END " + BLOCK, "COMMENT ON FUNCTION " + its + " IS " + literal(function.comment()));
    }

    /** The loop that drops each function of {@code made}'s name but {@code kept}, or each one where that is null. */
    private String dropping(Made made, @com.legend.base.Nullable String kept) {
        return "FOR f IN SELECT p.oid FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE "
                + is("n.nspname", "p.proname", made) + (kept == null ? "" : " AND p.oid IS DISTINCT FROM " + kept)
                + " LOOP EXECUTE 'DROP FUNCTION ' || f; END LOOP;";
    }

    private static String block(String statement) {
        if (statement.contains(BLOCK)) {
            throw new com.legend.sql.DialectCapability("a view's or a function's text holds " + BLOCK + ", which ends the"
                    + " block Postgres makes it in");
        }
        return statement;
    }

    @Override
    public String answer(List<Made> made, List<Unmade> unmade, List<String> schemas, List<SqlDdl.CreateTable> tables) {
        List<String> rows = known(made, unmade, c -> c);
        String path = "substring(o.c from " + MARKED + ")";
        rows.add(row(rows.size(), path, "o.s || '.' || o.n", "'left over ' || o.k", c -> c) + " FROM " + HELD
                + " AS o WHERE o.s IN (" + listed(schemas.stream().map(this::held)) + ") AND o.c ~ " + MARKED + " AND " + path
                + " NOT IN (" + paths(made) + ")");
        rows.add(row(rows.size(), "NULL", "n.nspname || '.' || c.relname", literal(STRAY), c -> c) + " FROM pg_class c JOIN"
                + " pg_namespace n ON n.oid = c.relnamespace WHERE c.relkind IN ('r', 'p') AND n.nspname IN (" + listed(
                        Stream.concat(schemas.stream().map(this::held), tables.stream().map(this::heldSchema)))
                + ") AND n.nspname || '.' || c.relname NOT IN (" + listed(tables.stream().map(this::heldName)) + ")");
        return "SELECT a." + ANSWER.get(0) + ", a." + ANSWER.get(1) + ", a." + ANSWER.get(2) + " FROM ("
                + String.join(" UNION ALL ", rows) + ") AS a ORDER BY a.ord, a." + ANSWER.get(1);
    }
}
