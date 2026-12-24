// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlDml;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlType;
import com.legend.sql.TypeFact;

import java.util.List;

/** A {@link BatchLanding} whose batch is sent as one text, after its files: the database is far away, so each statement
 *  sent by itself costs a wait, and it finishes or undoes a text by itself, whatever becomes of the program that sent it. A
 *  change of a table's rows holds the whole table there, so each ingest takes turns at a lock of its own. */
public abstract non-sealed class LandingInOneText extends BatchLanding {

    LandingInOneText(AnsiSqlRenderer dialect) {
        super(dialect);
    }

    /** A file in the session, {@code as} the name of all that is made there for it: its header must be its
     *  {@code columns}' names in their order, and each line has a value for each. */
    public record Sent(String as, Delivered file, List<SqlDdl.Column> columns) {
        public Sent {
            columns = List.copyOf(columns);
        }
    }

    /** One thing a batch does. */
    public sealed interface Act {

        /** The batch refused where the database has no time zone by one of these names. */
        record Zones(List<String> zones) implements Act {
        }

        /** It is refused where the file's header, or a file's own columns, are not its columns. */
        record Header(Sent sent) implements Act {
        }

        /** The file's rows read into a table of the session's own, each with its digest where they are compared. */
        record Staged(Sent sent, @Nullable Digest digest) implements Act {
        }

        /** The file's rows read straight into {@code table}, each with the values {@code beside} them. */
        record Copied(Sent sent, SqlDdl.CreateTable table, List<SqlSelect.Projection> beside) implements Act {
        }

        /** A table of lite's own, made where it is missing. */
        record Own(SqlDdl.CreateTable table) implements Act {
        }

        /** A dataset's table, made where it is missing, the batch refused where its columns are another's.
         *  {@code sorted}: what it is kept sorted by, or none. */
        record Kept(SqlDdl.CreateTable table, List<Part> sorted) implements Act {
            public Kept {
                sorted = List.copyOf(sorted);
            }
        }

        record Changed(SqlDml rows) implements Act {
        }

        /** The batch refused where the query raises. */
        record Asked(SqlSelect query) implements Act {
        }
    }

    /** A batch: what it does {@code before} its transaction; its {@code turn}, taken in its ingest's {@code lock}, a table
     *  of one row that begins at 0; its {@code number}, null where its request has landed; what it asks then, whatever the
     *  number; what it does where it has one; and the query of its answer. */
    public record Batch(List<Act> before, SqlDdl.CreateTable lock, SqlDml turn, SqlSelect number, List<Act> asked,
            List<Act> landed, SqlSelect answer) {
        public Batch {
            before = List.copyOf(before);
            asked = List.copyOf(asked);
            landed = List.copyOf(landed);
        }
    }

    /** A batch's number, wherever its statements after {@link Batch#number} write it. */
    public static final SqlExpr NUMBER = new SqlExpr.PlanParam("n", SqlExpr.PlanParam.ValueType.OTHER, true,
            new TypeFact.Typed(SqlType.Scalar.BIGINT, true), null);

    /** The text that puts the session in {@code schema}, made where it is missing, or in {@link #defaultSchema} where that is
     *  null, and makes the places {@code files} are sent to. */
    public abstract String enters(SqlDdl.@Nullable CreateSchema schema, List<Sent> files);

    /** Where {@code file}'s bytes are sent, as the driver is told it. */
    public abstract String place(Sent file);

    /** {@code batch} as the one text that lands it and answers its rows. */
    public abstract RenderedStatement whole(Batch batch);
}
