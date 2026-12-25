// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;

import java.util.List;
import java.util.stream.Collectors;

/** A {@link BatchLanding} whose batch is sent a statement at a time, in one transaction the program holds: the database's
 *  answers come fast, and a table made in a transaction goes with it. */
public abstract non-sealed class LandingInSteps extends BatchLanding {

    LandingInSteps(AnsiSqlRenderer dialect) {
        super(dialect);
    }

    /** The statements a batch sends first: a second load of {@code ingest} waits there for the first to end, and two
     *  loads that each find one of {@code tables} missing make it one after the other. None where the database itself
     *  refuses the second load. */
    public abstract List<String> locks(String ingest, List<SqlDdl.CreateTable> tables);

    /** The statement that raises where the database's own list has no time zone by a name in {@code zones}. A conversion
     *  does not ask it: Postgres makes a zone of its own of any letters with a number after them. */
    public final RenderedStatement known(List<String> zones) {
        return dialect.collectingRaises(() -> new RenderedStatement("SELECT CASE" + zones.stream().map(z ->
                " WHEN count(*) FILTER (WHERE name = " + literal(z) + ") = 0 THEN "
                        + raise(RaiseKind.TIME_ZONE_NOT_KNOWN, z)).collect(Collectors.joining())
                + " ELSE NULL END FROM pg_timezone_names()", List.of()));
    }

    /** The statements that make {@code table} where it is missing, and {@code made}, an empty one of the session's own
     *  with its columns, for {@link #asDeclared}: the database then compares two tables of its own, and no type's spelling is
     *  read back. {@code open}: how a table that keeps a key's every version tells the current ones, or null. */
    public List<String> making(SqlDdl.CreateTable table, SqlDdl.CreateTable made, @Nullable OpenRows open) {
        return List.of(dialect.render(table), dialect.render(made));
    }

    /** How {@code staged}, a table of the session's own, is made and filled from {@code file}: a header of its columns'
     *  names in their order, each value converted to its column's type, an empty cell NULL. A date or a time written
     *  otherwise than the file says is refused, and so is a text longer than its column. {@code digest}: one more column,
     *  after the file's, or null. */
    public abstract Staging staging(SqlDdl.CreateTable staged, @Nullable Digest digest, Delivered file);

    /** The statements that make {@code staged}, a table of the session's own, and fill it from {@code rows}, another of
     *  them that holds {@code view}'s columns by their names ({@link #typed}): made as {@link #staging} makes a file's, so
     *  one key in two of its rows is refused. {@code digest}: one more column, after them, or null. A view's rows are
     *  staged so, as a file's are read. */
    public abstract List<RenderedStatement> staged(SqlDdl.CreateTable staged, @Nullable Digest digest,
            SqlDdl.CreateTable rows, String view);

    /** {@code text}, a statement that raises nothing. */
    static RenderedStatement plain(String text) {
        return new RenderedStatement(text, List.of());
    }

    /** {@code rows}' rows, each value as its column of {@code staged} keeps it: what is compared is then what the table
     *  holds. A value its column would change is refused as {@code view}'s, as a file's value is that its column does
     *  not hold: the column's type is the plan's word for what the database computes, which the database may not
     *  keep to. A document is kept as it is written. */
    final String typed(SqlDdl.CreateTable staged, SqlDdl.CreateTable rows, String view) {
        return "SELECT " + staged.columns().stream().map(c -> {
            String type = dialect.ddlType(c.type());
            String kept = "CAST(" + name(c) + " AS " + type + ")";
            boolean document = c.type() instanceof SqlDdl.ColumnType.Plain p && p.kind() == SqlDdl.ColumnType.Kind.JSON;
            return (document ? kept : either(kept + " IS NOT DISTINCT FROM " + name(c), kept, c, raise(
                    RaiseKind.VIEW_VALUE_CHANGED, view, c.name(), type))) + " AS " + name(c);
        }).collect(Collectors.joining(", ")) + " FROM " + named(rows);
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

        /** From its session: {@code statement}, then the file's bytes, then what makes of them what the table keeps, its
         *  raises {@code sites}. */
        record FromTheSession(String statement, List<String> then, List<RaiseSite> sites) implements Reading {
            public FromTheSession {
                then = List.copyOf(then);
                sites = List.copyOf(sites);
            }
        }
    }
}
