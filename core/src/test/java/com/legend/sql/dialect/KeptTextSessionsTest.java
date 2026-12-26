// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.database.Databases;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.sql.SqlFn;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WHAT A SESSION OF LITE'S SETS (docs/designs/2026-12-23-access-points-as-views.md, "The same answer whoever reads"). A
 * view's and a function's text is read by sessions lite never set up, so nothing in it may lean on what a session of
 * lite's sets: each setting, on each database lite deploys views on, is written here with how a kept text does without
 * it ({@link #SET_BY_LITE}), and a setting added to a dialect fails this until that is said. What a text may hold at
 * all is {@link KeptForms}: only the forms a reader with every setting another way has read as lite does
 * ({@code exec.DeployedAccessPoints}, on the database itself).
 */
class KeptTextSessionsTest {

    /** The databases lite deploys views on. */
    private static Map<DatabaseType, SqlDialect> deploying() {
        Map<DatabaseType, SqlDialect> out = new LinkedHashMap<>();
        for (DatabaseType type : Databases.implemented()) {
            SqlDialect dialect = Databases.dialect(type);
            if (dialect.deployedViews() != null) {
                out.put(type, dialect);
            }
        }
        return out;
    }

    @Test
    void liteDeploysViewsOnThree() {
        assertEquals(Set.of(DatabaseType.DuckDB, DatabaseType.Postgres, DatabaseType.Snowflake), deploying().keySet());
    }

    /** What a session of lite's sets on each database lite deploys views on, each setting with how a kept text does
     *  without it. A reader's session has none of them. */
    static final Map<DatabaseType, Map<String, String>> SET_BY_LITE = Map.of(
            DatabaseType.DuckDB, Map.of("SET TimeZone='UTC'", "today and now are written by their own forms; every other"
                    + " function is written over a date or a time that holds no zone, and an instant is refused"),
            DatabaseType.Postgres, Map.of("SET TimeZone='UTC'", "today is written by its own form and now names UTC; every"
                            + " other function is written over a date or a time that holds no zone, and an instant is refused",
                    "SET DateStyle='ISO'", "a date's and a date-time's text are written by a format in the text, to_char; a"
                            + " text read as a date is refused",
                    "SET extra_float_digits=3", "a double's text is that of a NUMERIC made of it, which no setting"
                            + " changes; its text in every digit is no form a text may hold, refused by name"),
            DatabaseType.Snowflake, Map.ofEntries(
                    Map.entry("TIMEZONE = 'UTC'", "today and now are written by their own forms; every other function is"
                            + " written over a date or a time that holds no zone, and an instant is refused"),
                    Map.entry("WEEK_START = 1", "a week's first day is written from the ISO weekday; a week's number and a"
                            + " weekday's are the ISO functions; a time bucket of weeks is refused"),
                    Map.entry("WEEK_OF_YEAR_POLICY = 1", "a week's number is the ISO function, which no policy changes"),
                    Map.entry("TIMESTAMP_TYPE_MAPPING = 'TIMESTAMP_NTZ'", "a date-time's type is named TIMESTAMP_NTZ"
                            + " outright, in a cast, a literal and a date-time made of its parts"),
                    Map.entry("QUOTED_IDENTIFIERS_IGNORE_CASE = FALSE", "every name a text holds is written once and in one"
                            + " case, so reading them in any case finds the same ones"),
                    Map.entry("MULTI_STATEMENT_COUNT = 0", "a view's and a function's text is one statement"),
                    Map.entry("JSON_INDENT = 0", "how a session shows a document; a text that turns one into text names its"
                            + " form"),
                    Map.entry("STRICT_JSON_OUTPUT = TRUE", "how a session shows a document; a text that turns one into text"
                            + " names its form"),
                    Map.entry("DATE_INPUT_FORMAT = 'AUTO'", "a date written in a text says its format, TO_DATE with"
                            + " 'YYYY-MM-DD'; a text read as a date is refused"),
                    Map.entry("TIME_INPUT_FORMAT = 'AUTO'", "a time of day written in a text is no form a text may hold,"
                            + " refused by name"),
                    Map.entry("TIMESTAMP_INPUT_FORMAT = 'AUTO'", "a date-time written in a text says its format,"
                            + " TO_TIMESTAMP_NTZ with 'YYYY-MM-DD HH24:MI:SS'; a text read as a date-time is refused"),
                    Map.entry("DATE_OUTPUT_FORMAT = 'YYYY-MM-DD'", "a date's text is written by a format in the text,"
                            + " TO_CHAR with 'YYYY-MM-DD'"),
                    Map.entry("TIME_OUTPUT_FORMAT = 'HH24:MI:SS'", "a time of day's text is no cast a text may hold,"
                            + " refused by name"),
                    Map.entry("TIMESTAMP_NTZ_OUTPUT_FORMAT = 'YYYY-MM-DD HH24:MI:SS.FF3'", "a date-time made into a"
                            + " document is no form a text may hold, refused by name; a date-time's text is written by"
                            + " a format in the text")));

    @Test
    void whatASessionOfLitesSetsIsWrittenWithHowAKeptTextDoesWithoutIt() {
        deploying().forEach((type, dialect) -> {
            List<String> set = new ArrayList<>();
            List<String> statements = new ArrayList<>(dialect.sessionSetup());
            statements.addAll(dialect.landingSessionSetup());
            for (String statement : statements) {
                String settings = "ALTER SESSION SET ";
                if (statement.startsWith(settings)) {
                    List.of(statement.substring(settings.length()).split(",")).forEach(one ->
                            set.add(one.replaceFirst("=", " = ")));
                } else {
                    set.add(statement);
                }
            }
            assertEquals(new java.util.TreeSet<>(java.util.Objects.requireNonNull(SET_BY_LITE.get(type)).keySet()),
                    new java.util.TreeSet<>(set), type + ": a session"
                    + " of lite's sets something a view's reader has not: say how a kept text does without it");
        });
    }
}
