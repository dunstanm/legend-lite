// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * WHAT ONLY ITS DATABASE CAN SAY OF THE VIEWS AND FUNCTIONS lite deploys on it, a data product's access points
 * (docs/designs/2026-12-23-access-points-as-views.md): how one is made in place of the one before it, how the database
 * tells lite's own from somebody else's, and what it holds of them. Each has a comment that ends in its access point's
 * {@link #mark}: one of its name without that is somebody else's, refused and never replaced. The view's and the
 * function's own text is a typed tree its dialect renders ({@link SqlDdl.CreateView}, {@link SqlDdl.CreateFunction}).
 * One for each use, as its dialect is.
 */
public abstract class DeployedViews {

    /** The answer's columns. */
    public static final List<String> ANSWER = List.of("access_point", "name", "kind");

    final AnsiSqlRenderer dialect;

    DeployedViews(AnsiSqlRenderer dialect) {
        this.dialect = dialect;
    }

    /** One the model makes: its access point's path, its schema and its name, each a bare one, and its parameters'
     *  types, or null for a view. */
    public record Made(String path, String schema, String name, @Nullable List<SqlType> parameters) {
        public Made {
            parameters = parameters == null ? null : List.copyOf(parameters);
        }

        String kind() {
            return parameters == null ? "view" : "function";
        }
    }

    /** What is not deployed here, and why in a word or two: an access point, by its {@code path}, or what no access point is,
     *  by its {@code name}. */
    public record Unmade(@Nullable String path, @Nullable String name, String why) {
        public String kind() {
            return "left out: " + why;
        }
    }

    /** How the comment of what lite deployed for the access point {@code path} ends. */
    public static String mark(String path) {
        return "(access point " + path + ", deployed by legend-lite)";
    }

    /** The comment of what is deployed for {@code path}: its description, then its {@link #mark}. */
    public static String comment(@Nullable String description, String path) {
        return description == null || description.strip().isEmpty() ? mark(path) : description.strip() + " " + mark(path);
    }

    /** Whether {@code body}, a view's or a function's, asks who reads it. */
    public final boolean asksItsReader(SqlQuery body) {
        return AnsiSqlRenderer.asksItsReader(body);
    }

    /** The statements that raise where the database would tell a view no user: each of {@code asking} asks who reads
     *  it, and would then answer nobody's rows. Their schemas are there by then. None where a view is always told one. */
    public List<RenderedStatement> readerTold(List<Made> asking) {
        return List.of();
    }

    /** Whether a view and a function read what is behind them with the rights of whoever made them, so that a reader
     *  needs a right on the one alone. */
    public abstract boolean ownersRights();

    /** Codes the database refuses a statement with, each a SQLSTATE or a number of its own, and what they say of a view or a
     *  function that the statement reads. */
    public record Refusal(RaiseKind kind, List<String> codes) {
        public Refusal {
            codes = List.copyOf(codes);
        }
    }

    /** How a statement that reads {@code read} is refused where that is not there, and where its reader may not read it. */
    abstract List<Refusal> refusals(SqlSource.Deployed read);

    /** {@code read}'s access point, and in brackets what whoever gives rights on it calls it: its name as the database's
     *  catalog holds it, a function's with its parameters' types. */
    final String said(SqlSource.Deployed read) {
        String types = read.arguments().stream().map(a -> dialect.argumentType(a.type())).collect(Collectors.joining(", "));
        return read.accessPoint() + " (" + held(read.schema()) + "." + held(read.name())
                + (read.arguments().isEmpty() ? "" : "(" + types + ")") + ")";
    }

    /** {@code name}, a bare one, as the database's catalog holds it. */
    public abstract String held(String name);

    /** The statements that raise where a view or a function named as one of {@code made} is there and its comment does
     *  not end in that one's {@link #mark}. Their schemas are there by then. */
    public abstract List<RenderedStatement> othersRefused(List<Made> made);

    /** The statements that make {@code view}, {@code made}, in place of lite's own of its name. */
    public abstract List<String> making(SqlDdl.CreateView view, Made made);

    /** The statements that make {@code function}, {@code made}, in place of lite's own of its name. */
    public abstract List<String> making(SqlDdl.CreateFunction function, Made made);

    /** The statements sent once every one is made, where making did not already drop lite's own of a name that is no
     *  longer the one made: a function of other parameters, a view where a function is now, or the other way. */
    public List<String> tidying(List<Made> made) {
        return List.of();
    }

    /** The statement that answers {@link #ANSWER}: a row for each of {@code made} and of {@code unmade}, in their
     *  order, then one for each view and function {@code schemas} hold whose comment ends in the mark of an access
     *  point that is none of {@code made}'s, which no deploy makes any more, and one for each table there, or in a schema
     *  that one of {@code tables} is in, that none of those is. {@code schemas}: every deployed product's, one that holds
     *  nothing made here too, which the database may not have. {@code tables}: every one a load or a refresh lands in, its
     *  schema said. */
    public abstract String answer(List<Made> made, List<Unmade> unmade, List<String> schemas, List<SqlDdl.CreateTable> tables);

    // ---- what the three share

    /** The refusal of {@code m}'s name, taken by somebody else's. */
    final String taken(Made m) {
        return dialect.newWriter().expr(SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(RaiseKind.DEPLOYED_NAME_TAKEN,
                List.of(new SqlExpr.StringLit(m.path()), new SqlExpr.StringLit(heldName(m))))), 0).text();
    }

    /** The refusal of {@code asking}, whose reader the database would not tell them. */
    final String untold(List<Made> asking) {
        return dialect.newWriter().expr(SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(RaiseKind.READER_UNKNOWN,
                List.of(new SqlExpr.StringLit(asking.stream().map(Made::path).collect(Collectors.joining(", ")))))), 0)
                .text();
    }

    final String heldName(Made m) {
        return held(m.schema()) + "." + held(m.name());
    }

    /** The schema {@code table} is in, as the database's catalog holds it. */
    final String heldSchema(SqlDdl.CreateTable table) {
        String schema = java.util.Objects.requireNonNull(table.schema());
        return table.quoting().schema() ? schema : held(schema);
    }

    final String heldName(SqlDdl.CreateTable table) {
        return heldSchema(table) + "." + (table.quoting().table() ? table.table() : held(table.table()));
    }

    /** {@code names} as a list of literals, for an {@code IN}: of one that nothing is named, where there are none. */
    final String listed(java.util.stream.Stream<String> names) {
        String all = names.distinct().map(this::literal).collect(Collectors.joining(", "));
        return all.isEmpty() ? literal("") : all;
    }

    final String literal(String text) {
        return dialect.stringLit(text);
    }

    final String named(Made m) {
        return dialect.keptName(m.schema(), m.name());
    }

    /** {@code made}'s schemas, each once, in order. */
    static List<String> schemas(List<Made> made) {
        return new ArrayList<>(made.stream().map(Made::schema).collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    /** The rows the model itself gives, each a SELECT of an order and {@link #ANSWER}'s three, their columns named by
     *  {@code column}. */
    final List<String> known(List<Made> made, List<Unmade> unmade, java.util.function.UnaryOperator<String> column) {
        List<String> rows = new ArrayList<>();
        for (Made m : made) {
            rows.add(row(rows.size(), literal(m.path()), literal(heldName(m)), literal(m.kind()), column));
        }
        for (Unmade u : unmade) {
            rows.add(row(rows.size(), orNull(u.path()), orNull(u.name()), literal(u.kind()), column));
        }
        return rows;
    }

    private String orNull(@Nullable String text) {
        return text == null ? "NULL" : literal(text);
    }

    /** What the answer calls a table that none of the deployment's ingests has. */
    static final String STRAY = "table of no ingest it deploys";

    /** What a row of the answer selects; {@code column}: how its columns are named. */
    static String row(int order, String path, String name, String kind,
            java.util.function.UnaryOperator<String> column) {
        return "SELECT " + order + " AS " + column.apply("ord") + ", " + path + " AS " + column.apply(ANSWER.get(0)) + ", "
                + name + " AS " + column.apply(ANSWER.get(1)) + ", " + kind + " AS " + column.apply(ANSWER.get(2));
    }

    /** {@code made}'s paths, as a list of literals. */
    final String paths(List<Made> made) {
        return listed(made.stream().map(Made::path));
    }
}
