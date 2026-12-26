// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlDml;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlQuery;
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
     *  {@code columns}' names in their order, and each line has a value for each. {@code at}: where the database reads
     *  it by itself, or null where its bytes are sent. {@code own}: whether it was put there for this batch alone, whose
     *  text takes it away as it ends, however it does. */
    public record Sent(String as, Delivered file, List<SqlDdl.Column> columns, HostOperation.Location.@Nullable Url at,
            boolean own) {
        public Sent {
            columns = List.copyOf(columns);
        }

        /** The database's own checksum of the file found where it is ({@link Act.Found}), wherever the batch's text writes
         *  it: a name of that text's own. */
        public SqlExpr.PlanParam checksum() {
            return new SqlExpr.PlanParam(as + "_checksum", SqlExpr.PlanParam.ValueType.OTHER, true,
                    new TypeFact.Typed(SqlType.Scalar.VARCHAR, true), null);
        }
    }

    /** One thing a batch does. */
    public sealed interface Act {

        /** The batch refused where the database has no time zone by one of these names. */
        record Zones(List<String> zones) implements Act {
        }

        /** The file found where the database reads it by itself, and its {@link Sent#checksum} held from then on; the batch
         *  refused where there is none, and where another is there once its rows are read. */
        record Found(Sent sent) implements Act {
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

        /** A table of lite's own, made where it is missing, or one of the session's own, made. */
        record Own(SqlDdl.CreateTable table) implements Act {
        }

        /** A dataset's table, made where it is missing, the batch refused where its columns are another's.
         *  {@code sorted}: what it is kept sorted by, or none. {@code open}: how a table that keeps a key's every version
         *  tells the current ones, or null. */
        record Kept(SqlDdl.CreateTable table, List<Part> sorted, @Nullable OpenRows open) implements Act {
            public Kept {
                sorted = List.copyOf(sorted);
            }
        }

        record Changed(SqlDml rows) implements Act {
        }

        /** The batch refused where the query raises. */
        record Asked(SqlSelect query) implements Act {
        }

        /** Another ingest's table of turns, made with its one row where it is missing. */
        record Turns(SqlDdl.CreateTable lock) implements Act {
        }

        /** A whole number read once into {@code as}, a name of the text's own: a refresh reads each batch it holds in
         *  its turn, and every statement after reads the same one. */
        record Held(SqlExpr.PlanParam as, SqlSelect read, SqlExpr.@Nullable PlanParam where) implements Act {
            public Held(SqlExpr.PlanParam as, SqlSelect read) {
                this(as, read, null);
            }
        }

        /** A table of the session's own that a view's rows wait in, with its digest's column where they are compared. */
        record Waiting(SqlDdl.CreateTable staged, @Nullable Digest digest) implements Act {
        }

        /** {@code view}'s function's {@code rows} put into {@code into}'s {@code columns}, each value as its column keeps
         *  it and one it would change refused, with the values {@code beside} them; and their digest, where {@code into}
         *  is where they wait to be compared. */
        record Computed(String view, SqlQuery rows, SqlDdl.CreateTable into, List<SqlDdl.Column> columns,
                @Nullable Digest digest, List<SqlSelect.Projection> beside) implements Act {
            public Computed {
                columns = List.copyOf(columns);
                beside = List.copyOf(beside);
            }
        }
    }

    /** A batch: what it does {@code before} its transaction; its {@code turn}, taken in its ingest's {@code lock}, a table
     *  of one row that begins at 0; what it holds from then on; its {@code number}, null where its request has landed;
     *  what it asks then, whatever the number; what it does where it has one; and the query of its answer. */
    public record Batch(List<Act> before, SqlDdl.CreateTable lock, SqlDml turn, List<Act.Held> held, SqlSelect number,
            List<Act> asked, List<Act> landed, SqlSelect answer) {
        public Batch {
            before = List.copyOf(before);
            held = List.copyOf(held);
            asked = List.copyOf(asked);
            landed = List.copyOf(landed);
        }
    }

    /** A batch's number, wherever its statements after {@link Batch#number} write it. */
    public static final SqlExpr NUMBER = new SqlExpr.PlanParam("n", SqlExpr.PlanParam.ValueType.OTHER, true,
            new TypeFact.Typed(SqlType.Scalar.BIGINT, true), null);

    /** What a function in JavaScript answers for a double {@code X}, as {@link #digits} has it. JavaScript rounds a tie away
     *  from zero, where the other databases round it to the even digit. */
    static final String DIGITS_IN_JAVASCRIPT = "var x = X + 0; if (!isFinite(x)) return isNaN(x) ? 'nan' : x > 0 ? 'inf' : '-inf';"
            + " var s = x.toExponential(16), n = s.indexOf('e') - 1, e = s.slice(n + 2), t = x.toExponential(17);"
            + " if (t[n + 1] === '5' && '02468'.includes(t[n])) { var all = x.toExponential(100);"
            + " if (/^50*e/.test(all.slice(n + 1))) s = all.slice(0, n + 1) + 'e' + e; }"
            + " return e.length < 3 ? s.slice(0, n + 3) + '0' + e[1] : s;";

    /** Whether the database's own reader puts a file's rows straight into a table that keeps them, each value converted
     *  and checked as it is read. Where it does not, every file's rows wait in the session. */
    public abstract boolean readsIntoATable();

    /** Whether what a batch does to a table is counted before it is done, from the rows that wait in the session; else it
     *  is counted after, by the batch's numbers in the table. */
    public abstract boolean countsBefore();

    /** Whether the rows a batch ends in a table and those it adds are one statement there, which reads the table as it was
     *  before either. */
    public abstract boolean changesATableAtOnce();

    /** Whether a refresh lands an ingest's views there. */
    public abstract boolean landsViews();

    /** Whether a dataset's column named {@code column} would be read for a name of the batch's own. */
    public abstract boolean namesItsOwn(String column);

    /** The texts, sent in order, that put the session in {@code schema}, made where it is missing, or in
     *  {@link #defaultSchema} where that is null, and make the places {@code files} are sent to, and what one that is
     *  where it is read is read with. {@code beside}: the other schemas of the tables a refresh names, each made where
     *  it is missing. */
    public abstract List<String> enters(SqlDdl.@Nullable CreateSchema schema, List<SqlDdl.CreateSchema> beside,
            List<Sent> files);

    /** Where {@code file}'s bytes are sent, as the driver is told it. */
    public abstract String place(Sent file);

    /** A file that a statement writes of its one value, the file's text: {@code at}, where it is then read;
     *  {@code statement}, that one; {@code away}, the one that takes the file from there. */
    public record Put(HostOperation.Location.Url at, String statement, String away) {
    }

    /** How the text of the file {@code named} so is written into {@code folder}, a name no other file has, in the storage of
     *  whoever runs the batch; or null where the database has no such storage. */
    public @Nullable Put put(String folder, String named) {
        return null;
    }

    /** Why no file of {@code size} bytes is {@link #put}, as the end of a sentence that begins with the file; or null. */
    public @Nullable String notPut(long size) {
        return null;
    }

    /** {@code batch} as the one text that lands it and answers its rows. */
    public abstract RenderedStatement whole(Batch batch);
}
