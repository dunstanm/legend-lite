// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * WHAT ONLY ITS DATABASE CAN SAY OF A BATCH that lands in tables keeping their history
 * (docs/designs/2026-12-22-lakehouse-end-to-end.md, step 2): how two loads are kept apart, what its catalog holds of a
 * table, and how it reads a delivered file. Every other statement of a batch is a typed tree
 * ({@code planner.HistoryPlanner}). One for each use, as its dialect is.
 */
public abstract class BatchLanding {

    final AnsiSqlRenderer dialect;

    BatchLanding(AnsiSqlRenderer dialect) {
        this.dialect = dialect;
    }

    /** The statements a batch sends first: a second load of {@code ingest} waits there for the first to end, and two
     *  loads that each find one of {@code tables} missing make it one after the other. None where the database itself
     *  refuses the second load. */
    public abstract List<String> locks(String ingest, List<SqlDdl.CreateTable> tables);

    /** How {@code staged}, a table of the session's own, is made and filled from a CSV file: a header of its columns'
     *  names in their order, each value converted to its column's type, an empty cell NULL. A date or a time starts
     *  with its year in four digits ({@link #YEAR_FIRST}), and a time is cut to the microsecond. */
    public abstract Staging staging(SqlDdl.CreateTable staged, char delimiter, char quote);

    /** The schema of a table whose name says none. */
    public abstract String defaultSchema();

    /** The most bytes of UTF-8 the database keeps of a name: a longer one is cut, so two can become one. */
    public abstract int longestName();

    /** The query of {@code table}'s columns as the catalog holds them: each one's {@code name}, its {@code type} as
     *  the database writes it, and its {@code place} from 1. */
    abstract String columnsOf(SqlDdl.CreateTable table);

    /** The statement that raises where {@code table}'s columns are not {@code made}'s, in name or in type:
     *  {@code made} is a temporary table of the model's own columns, so the database compares two tables of its own,
     *  and no type's spelling is read back. */
    public final RenderedStatement asDeclared(SqlDdl.CreateTable table, SqlDdl.CreateTable made) {
        String name = table.schema() == null ? table.table() : table.schema() + "." + table.table();
        return dialect.collectingRaises(() -> {
            StringBuilder sql = new StringBuilder("SELECT CASE");
            for (int i = 0; i < made.columns().size(); i++) {
                SqlDdl.Column c = made.columns().get(i);
                sql.append(" WHEN bool_or(m.place = ").append(i + 1).append(" AND t.name IS NULL) THEN ")
                        .append(raise(RaiseKind.TABLE_NOT_AS_DECLARED, name, c.name(), dialect.ddlType(c.type())));
            }
            return new RenderedStatement(sql.append(" WHEN bool_or(m.name IS NULL) THEN ")
                    .append(raise(RaiseKind.TABLE_NOT_AS_DECLARED, name)).append(" ELSE NULL END FROM (")
                    .append(columnsOf(made)).append(") m FULL JOIN (").append(columnsOf(table))
                    .append(") t ON m.name = t.name AND m.type = t.type").toString(), List.of());
        });
    }

    /** A raise of {@code kind}, its {@code facts} the model's own words. */
    final String raise(RaiseKind kind, String... facts) {
        return dialect.newWriter().expr(SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(kind,
                Arrays.stream(facts).<SqlExpr>map(SqlExpr.StringLit::new).toList())), 0).text();
    }

    /** {@code table}'s name as its statements write it. */
    final String named(SqlDdl.CreateTable table) {
        return dialect.ddlQualified(table.schema(), table.table(), table.quoting());
    }

    final String literal(String text) {
        return dialect.stringLit(text);
    }

    /** How a date or a time must start, as a pattern: what {@code 24/01/02} says, each database reads another way. */
    static final String YEAR_FIRST = "^[0-9]{4}[^0-9]";

    /** What a column of a delivered file holds, as far as its reading goes. */
    enum Holds { WHOLE_NUMBER, DECIMAL, DAY, INSTANT, OTHER }

    static Holds holds(SqlDdl.Column c) {
        return switch (c.type()) {
            case SqlDdl.ColumnType.Scaled s -> Holds.DECIMAL;
            case SqlDdl.ColumnType.Sized s -> Holds.OTHER;
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case BIGINT, INTEGER, SMALLINT, TINYINT -> Holds.WHOLE_NUMBER;
                case DATE -> Holds.DAY;
                case TIMESTAMP -> Holds.INSTANT;
                case FLOAT, DOUBLE, REAL, BIT, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, JSON, VARCHAR, OTHER, DISTINCT,
                        ARRAY, OBJECT -> Holds.OTHER;
            };
        };
    }

    /** The columns whose values are dates or times. */
    static List<SqlDdl.Column> dated(SqlDdl.CreateTable table) {
        return table.columns().stream().filter(c -> holds(c) == Holds.DAY || holds(c) == Holds.INSTANT).toList();
    }

    /** What {@code written} gives of each of {@code columns}, a comma between. */
    static String each(List<SqlDdl.Column> columns, Function<SqlDdl.Column, String> written) {
        return columns.stream().map(written).collect(Collectors.joining(", "));
    }

    /** A staged table's making and its filling. */
    public record Staging(List<String> make, Reading reading) {
        public Staging {
            make = List.copyOf(make);
        }
    }

    /** How the database reads the file. */
    public sealed interface Reading {

        /** By its own reader: each statement's one {@code ?} the path of a copy the runner keeps. */
        record AtItsPath(SqlDialect.CsvLoad load) implements Reading {
        }

        /** From its session: {@code statement}, then the file's bytes, then what makes of them what the table keeps. */
        record FromTheSession(String statement, List<String> then) implements Reading {
            public FromTheSession {
                then = List.copyOf(then);
            }
        }
    }
}
