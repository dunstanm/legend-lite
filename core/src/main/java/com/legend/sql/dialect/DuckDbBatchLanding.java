// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** DuckDB's {@link BatchLanding}: it reads the file itself. */
final class DuckDbBatchLanding extends LandingInSteps {

    DuckDbBatchLanding(DuckDb dialect) {
        super(dialect);
    }

    /** {@inheritDoc} None: a transaction that changes what another has changed is refused, and another program that
     *  has the file open refuses the whole session. */
    @Override
    public List<String> locks(String ingest, List<SqlDdl.CreateTable> tables) {
        return List.of();
    }

    @Override
    public String defaultSchema() {
        return SCHEMA;
    }

    /** The schema of a table whose name says none. */
    static final String SCHEMA = "main";

    @Override
    public int longestName() {
        return Integer.MAX_VALUE;
    }

    @Override
    String columnsOf(SqlDdl.CreateTable table) {
        String where = table.temporary() ? "database_name = 'temp'"
                : "database_name = current_database() AND lower(schema_name) = lower("
                        + (table.schema() == null ? "current_schema()" : literal(table.schema())) + ")";
        return "SELECT lower(column_name) AS name, data_type || CASE WHEN EXISTS (SELECT 1 FROM duckdb_constraints() k WHERE"
                + " k.database_name = c.database_name AND k.schema_name = c.schema_name AND k.table_name = c.table_name AND"
                + " k.constraint_type = 'PRIMARY KEY' AND list_contains(k.constraint_column_names, c.column_name)) THEN"
                + " ' key' ELSE '' END AS type, column_index AS place FROM duckdb_columns() c WHERE " + where
                + " AND lower(table_name) = lower(" + literal(table.table()) + ")";
    }

    @Override
    public int mostHeaderLines() {
        return Integer.MAX_VALUE;
    }

    /** {@inheritDoc} Its reader names the columns as it is told, whatever the header says, so the header is read as a
     *  row first; and it rounds a number read into a column of whole ones, so such a number is read with its fraction and
     *  refused for it. */
    @Override
    public Staging staging(SqlDdl.CreateTable staged, @Nullable Digest digest, Delivered file) {
        List<SqlDdl.Column> columns = staged.columns();
        Layout layout = file.layout();
        Character quote = layout.quote();
        String options = ", delim = " + literal(String.valueOf(layout.delimiter())) + ", quote = "
                + (quote == null ? "''" : literal(String.valueOf(quote))) + ", escape = " + (quote == null ? "''"
                        : literal(String.valueOf(layout.escape() == null ? quote : layout.escape())))
                + ", auto_detect = false, strict_mode = true, nullstr = '', columns = {";
        SqlDialect.CsvLoad load = dialect.collectingSites(() -> {
            List<String> statements = new ArrayList<>();
            if (layout.named()) {
                statements.add("SELECT CASE WHEN bool_and(" + IntStream.range(0, columns.size())
                        .mapToObj(i -> "c" + i + " IS NOT DISTINCT FROM " + literal(columns.get(i).name()))
                        .collect(Collectors.joining(" AND ")) + ") THEN NULL ELSE "
                        + raise(RaiseKind.FILE_HEADER_DIFFERS, file.name(), columns.stream().map(SqlDdl.Column::name)
                                .collect(Collectors.joining(", ")))
                        + " END FROM (SELECT * FROM read_csv(?, header = false" + options + IntStream.range(0, columns.size())
                                .mapToObj(i -> "'c" + i + "': 'VARCHAR'").collect(Collectors.joining(", ")) + "}) LIMIT 1)");
            }
            List<String> values = new ArrayList<>();
            List<String> types = new ArrayList<>();
            for (SqlDdl.Column c : columns) {
                String value = fromText(c, name(c), file);
                String type = "VARCHAR";
                if (value == null && wholeNumber(c)) {
                    // nineteen digits before the point hold every 64-bit number
                    type = "DECIMAL(38,19)";
                    value = either(name(c) + " IS NULL OR " + name(c) + " = trunc(" + name(c) + ")", "CAST(" + name(c)
                            + " AS " + dialect.ddlType(c.type()) + ")", c, file, RaiseKind.FILE_NUMBER_NOT_WHOLE);
                } else if (value == null) {
                    type = dialect.ddlType(c.type());
                    value = name(c);
                }
                values.add(value + " AS " + name(c));
                types.add(literal(c.name()) + ": " + literal(type));
            }
            String rows = "SELECT " + String.join(", ", values) + " FROM read_csv(?, " + (layout.named() ? "header = true"
                    : "header = false, skip = " + layout.header()) + options + String.join(", ", types) + "})";
            statements.add("INSERT INTO " + named(staged) + " " + (digest == null ? rows
                    : "SELECT *, " + md5(digest.of()) + " FROM (" + rows + ")"));
            return new SqlDialect.CsvLoad(statements, List.of());
        }, SqlDialect.CsvLoad::withSites);
        return new Staging(List.of(dialect.render(digest == null ? staged : staged.with(digest.column()))),
                new Reading.AtItsPath(load));
    }

    @Override
    public List<String> staged(SqlDdl.CreateTable staged, @Nullable Digest digest, SqlDdl.CreateTable rows) {
        String typed = typed(staged, rows);
        return List.of(dialect.render(digest == null ? staged : staged.with(digest.column())), "INSERT INTO "
                + named(staged) + " " + (digest == null ? typed : "SELECT *, " + md5(digest.of()) + " FROM (" + typed + ")"));
    }

    private static boolean wholeNumber(SqlDdl.Column c) {
        return c.type() instanceof SqlDdl.ColumnType.Plain p && switch (p.kind()) {
            case BIGINT, INTEGER, SMALLINT, TINYINT -> true;
            case FLOAT, DOUBLE, REAL, BIT, DATE, TIMESTAMP, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, JSON, VARCHAR, OTHER,
                    DISTINCT, ARRAY, OBJECT -> false;
        };
    }

    /** {@inheritDoc} Its {@code concat_ws} leaves a null out with its comma. */
    @Override
    String line(List<String> texts) {
        return "concat_ws(','" + texts.stream().map(t -> ", coalesce(" + t + ", '')").collect(Collectors.joining()) + ")";
    }

    @Override
    String digits(String x) {
        return "printf('%.16e', " + x + " + 0)";
    }

    @Override
    String matches(String text, String pattern) {
        return "regexp_matches(" + text + ", '" + pattern + "')";
    }

    @Override
    String read(String text, List<Field> format) {
        return "try_strptime(" + text + ", " + words(format) + ")";
    }

    @Override
    String write(String value, List<Field> format) {
        return "strftime(" + value + ", " + words(format) + ")";
    }

    @Override
    String bare(String word) {
        return "%-" + word.substring(1);
    }
}
