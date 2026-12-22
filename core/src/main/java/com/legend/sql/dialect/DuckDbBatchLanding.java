// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** DuckDB's {@link BatchLanding}: it reads the file itself. */
final class DuckDbBatchLanding extends BatchLanding {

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
        return "main";
    }

    @Override
    public int longestName() {
        return Integer.MAX_VALUE;
    }

    @Override
    String columnsOf(SqlDdl.CreateTable table) {
        String where = table.temporary() ? "database_name = 'temp'"
                : "database_name = current_database() AND lower(schema_name) = lower("
                        + (table.schema() == null ? "current_schema()" : literal(table.schema())) + ")";
        return "SELECT lower(column_name) AS name, data_type AS type, column_index AS place FROM duckdb_columns() WHERE "
                + where + " AND lower(table_name) = lower(" + literal(table.table()) + ")";
    }

    /** {@inheritDoc} Its reader names the columns as it is told, whatever the header says, so the header is read as a
     *  row first; the texts of dates and times are read next, for the year they start with; and it rounds a number read
     *  into a column of whole ones, so such a number is read with its fraction and refused for it. A time is read with
     *  the offset it is written with, and kept as UTC. */
    @Override
    public Staging staging(SqlDdl.CreateTable staged, char delimiter, char quote) {
        List<SqlDdl.Column> columns = staged.columns();
        String options = ", delim = " + literal(String.valueOf(delimiter)) + ", quote = "
                + literal(String.valueOf(quote)) + ", escape = " + literal(String.valueOf(quote))
                + ", auto_detect = false, strict_mode = true, nullstr = '', columns = {";
        SqlDialect.CsvLoad load = dialect.collectingSites(() -> {
            String header = "SELECT CASE WHEN bool_and(" + IntStream.range(0, columns.size())
                    .mapToObj(i -> "c" + i + " IS NOT DISTINCT FROM " + literal(columns.get(i).name()))
                    .collect(Collectors.joining(" AND ")) + ") THEN NULL ELSE "
                    + raise(RaiseKind.FILE_HEADER_DIFFERS, columns.stream().map(SqlDdl.Column::name)
                            .collect(Collectors.joining(", ")))
                    + " END FROM (SELECT * FROM read_csv(?, header = false" + options + IntStream.range(0, columns.size())
                            .mapToObj(i -> "'c" + i + "': 'VARCHAR'").collect(Collectors.joining(", ")) + "}) LIMIT 1)";
            List<String> statements = new ArrayList<>(List.of(header));
            if (!dated(staged).isEmpty()) {
                statements.add("SELECT CASE" + dated(staged).stream().map(c -> " WHEN bool_or(NOT regexp_matches("
                        + dialect.delimited(c.name()) + ", '" + YEAR_FIRST + "')) THEN "
                        + raise(RaiseKind.FILE_DATE_WITHOUT_YEAR, c.name())).collect(Collectors.joining())
                        + " ELSE NULL END FROM read_csv(?, header = true" + options
                        + each(columns, c -> literal(c.name()) + ": 'VARCHAR'") + "})");
            }
            statements.add("INSERT INTO " + named(staged) + " SELECT " + each(columns, this::kept)
                    + " FROM read_csv(?, header = true" + options
                    + each(columns, c -> literal(c.name()) + ": " + literal(readAs(c))) + "})");
            return new SqlDialect.CsvLoad(statements, List.of());
        }, SqlDialect.CsvLoad::withSites);
        return new Staging(List.of(dialect.render(staged)), new Reading.AtItsPath(load));
    }

    /** The type the reader converts {@code c}'s text to: nineteen digits before the point hold every 64-bit number. */
    private String readAs(SqlDdl.Column c) {
        return switch (holds(c)) {
            case WHOLE_NUMBER -> "DECIMAL(38,19)";
            case INSTANT -> "TIMESTAMPTZ";
            case DECIMAL, DAY, OTHER -> dialect.ddlType(c.type());
        };
    }

    /** {@code c}'s value as its table keeps it. */
    private String kept(SqlDdl.Column c) {
        String read = dialect.delimited(c.name());
        return switch (holds(c)) {
            case WHOLE_NUMBER -> "CASE WHEN " + read + " <> trunc(" + read + ") THEN "
                    + raise(RaiseKind.FILE_NUMBER_NOT_WHOLE, c.name()) + " ELSE " + read + " END";
            case INSTANT -> read + " AT TIME ZONE 'UTC'";
            case DECIMAL, DAY, OTHER -> read;
        };
    }
}
