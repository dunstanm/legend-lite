// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlDdl;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** {@link DeployedViews} on DuckDB: a view, and for a function a table macro. Making either is undone with its
 *  transaction. A name is read in any case. */
final class DuckDbDeployedViews extends DeployedViews {

    /** The views and the table macros of the database a session is on: each one's schema, name, comment and kind. */
    private static final String HELD = "(SELECT schema_name AS s, view_name AS n, comment AS c, 'view' AS k FROM"
            + " duckdb_views() WHERE NOT internal AND database_name = current_database() UNION ALL SELECT schema_name,"
            + " function_name, comment, 'function' FROM duckdb_functions() WHERE function_type = 'table_macro' AND NOT"
            + " internal AND database_name = current_database())";

    /** A comment that ends in an access point's mark; its one group is the access point's path. */
    private static final String MARKED = "'\\(access point ([^ ]+), deployed by legend-lite\\)$'";

    DuckDbDeployedViews(DuckDb dialect) {
        super(dialect);
    }

    /** {@inheritDoc} DuckDB has no accounts: whoever opens the file reads it all. */
    @Override
    public boolean ownersRights() {
        return false;
    }

    @Override
    List<Refusal> refusals(com.legend.sql.SqlSource.Deployed read) {
        return List.of();
    }

    @Override
    public String held(String name) {
        return name;
    }

    @Override
    public List<RenderedStatement> othersRefused(List<Made> made) {
        return List.of(dialect.collectingRaises(() -> new RenderedStatement("SELECT CASE" + made.stream().map(m ->
                " WHEN count(*) FILTER (WHERE " + is(m) + " AND NOT ends_with(coalesce(o.c, ''), " + literal(mark(m.path()))
                        + ")) > 0 THEN " + taken(m)).collect(Collectors.joining()) + " ELSE NULL END FROM " + HELD + " AS o",
                List.of())));
    }

    private String is(Made m) {
        return "lower(o.s) = " + lower(m.schema()) + " AND lower(o.n) = " + lower(m.name());
    }

    private String lower(String name) {
        return literal(name.toLowerCase(Locale.ROOT));
    }

    @Override
    public List<String> making(SqlDdl.CreateView view, Made made) {
        return List.of(dialect.render(view), "COMMENT ON VIEW " + named(made) + " IS " + literal(view.comment()),
                "DROP MACRO TABLE IF EXISTS " + named(made));
    }

    /** {@inheritDoc} A macro made again takes the place of every one of its name, whatever its parameters. */
    @Override
    public List<String> making(SqlDdl.CreateFunction function, Made made) {
        return List.of(dialect.render(function), "COMMENT ON MACRO TABLE " + named(made) + " IS "
                + literal(function.comment()), "DROP VIEW IF EXISTS " + named(made));
    }

    @Override
    public String answer(List<Made> made, List<Unmade> unmade, List<String> schemas, List<SqlDdl.CreateTable> tables) {
        List<String> rows = known(made, unmade, c -> c);
        String path = "regexp_extract(o.c, " + MARKED + ", 1)";
        rows.add(row(rows.size(), path, "o.s || '.' || o.n", "'left over ' || o.k", c -> c) + " FROM " + HELD
                + " AS o WHERE lower(o.s) IN (" + lowered(schemas.stream()) + ") AND regexp_matches(o.c, " + MARKED + ") AND "
                + path + " NOT IN (" + paths(made) + ")");
        rows.add(row(rows.size(), "NULL", "t.schema_name || '.' || t.table_name", literal(STRAY), c -> c)
                + " FROM duckdb_tables() AS t WHERE NOT t.internal AND NOT t.temporary AND (" + tables.stream().map(t -> t.quoting()
                        .in()).filter(Objects::nonNull).distinct().map(in -> "t.database_name = " + literal(in.name()) + " AND "
                                + isIn(tables.stream().filter(t -> in.equals(t.quoting().in())), Stream.of()) + " OR ")
                        .collect(Collectors.joining()) + "t.database_name = current_database() AND " + isIn(tables.stream()
                                .filter(t -> t.quoting().in() == null), schemas.stream()) + ")");
        return "SELECT a." + ANSWER.get(0) + ", a." + ANSWER.get(1) + ", a." + ANSWER.get(2) + " FROM ("
                + String.join(" UNION ALL ", rows) + ") AS a ORDER BY a.ord, a." + ANSWER.get(1);
    }

    /** Whether the table {@code t} is in a schema of {@code tables} or of {@code schemas} and is none of {@code tables}. */
    private String isIn(Stream<SqlDdl.CreateTable> tables, Stream<String> schemas) {
        List<SqlDdl.CreateTable> all = tables.toList();
        return "lower(t.schema_name) IN (" + lowered(Stream.concat(schemas, all.stream().map(this::heldSchema)))
                + ") AND lower(t.schema_name || '.' || t.table_name) NOT IN (" + lowered(all.stream().map(this::heldName)) + ")";
    }

    private String lowered(Stream<String> names) {
        return listed(names.map(n -> n.toLowerCase(Locale.ROOT)));
    }
}
