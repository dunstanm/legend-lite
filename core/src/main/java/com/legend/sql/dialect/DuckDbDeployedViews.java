// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlDdl;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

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
    public String answer(List<Made> made, List<Unmade> unmade, List<String> schemas) {
        List<String> rows = known(made, unmade, c -> c);
        String path = "regexp_extract(o.c, " + MARKED + ", 1)";
        rows.add("SELECT " + rows.size() + ", " + path + ", o.s || '.' || o.n, 'left over ' || o.k FROM " + HELD
                + " AS o WHERE lower(o.s) IN (" + schemas.stream().map(this::lower).collect(Collectors.joining(", "))
                + ") AND regexp_matches(o.c, " + MARKED + ") AND " + path + " NOT IN (" + paths(made) + ")");
        return "SELECT a." + ANSWER.get(0) + ", a." + ANSWER.get(1) + ", a." + ANSWER.get(2) + " FROM ("
                + String.join(" UNION ALL ", rows) + ") AS a ORDER BY a.ord, a." + ANSWER.get(1);
    }
}
