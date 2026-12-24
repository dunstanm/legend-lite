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
 * WHAT A KEPT TEXT LEANS ON (docs/designs/2026-12-23-access-points-as-views.md, "The same answer whoever reads"). A view's
 * and a function's text is read by sessions lite never set up, so nothing in it may lean on what a session of lite's
 * sets. Three closed lists hold that, and each fails here when it is no longer whole:
 * <ul>
 *   <li>every function is one whose answer may follow a session ({@link SqlFn#MAY_FOLLOW_A_SESSION}) or one of
 *       {@link #FOLLOWS_NONE}, so a new function is put on one of them before any dialect writes it into a view;</li>
 *   <li>a dialect writes into a kept text only those of the first list it says follow no session there
 *       ({@link DeployedViews#writtenForAnyReader}), each read through a view by a session of other settings on the
 *       database itself ({@code exec.DeployedAccessPoints}), and refuses the others by name;</li>
 *   <li>what a session of lite's sets, on each database it deploys views on, is written here with how a kept text does
 *       without it ({@link #SET_BY_LITE}): a setting added to a dialect fails this until that is said.</li>
 * </ul>
 * What a READER's session can have set is each database's own list, not lite's: {@code exec.DeployedAccessPoints} holds
 * every setting its database lists to one of three (set another way by the stranger that reads each view; changing no
 * answer of a text lite writes; followed by a view, and said so in the register), on the database itself.
 */
class KeptTextSessionsTest {

    /** The functions that answer the same in every session by what they are: arithmetic, text, lists, maps, documents,
     *  comparisons. None reads a clock, a user, a time zone or a week, and none writes or reads a date, a time or a
     *  Float as a session's settings say. */
    static final Set<SqlFn> FOLLOWS_NONE = EnumSet.of(
            SqlFn.AND, SqlFn.OR, SqlFn.NOT, SqlFn.EQUAL, SqlFn.NOT_EQUAL, SqlFn.LESS, SqlFn.LESS_EQUAL,
            SqlFn.GREATER, SqlFn.GREATER_EQUAL, SqlFn.PLUS, SqlFn.MINUS, SqlFn.TIMES, SqlFn.DIVIDE, SqlFn.MOD,
            SqlFn.REM, SqlFn.NEGATE, SqlFn.ABS, SqlFn.IS_NULL, SqlFn.IS_NOT_NULL, SqlFn.IN, SqlFn.COALESCE,
            SqlFn.NULLIF, SqlFn.PARSE_INT, SqlFn.CAST_INT, SqlFn.CAST_FLOAT, SqlFn.CONCAT, SqlFn.LENGTH, SqlFn.UPPER,
            SqlFn.LOWER, SqlFn.GREATEST, SqlFn.LEAST, SqlFn.CONCAT_JOIN, SqlFn.CONCAT_WS, SqlFn.LIST_FILTER,
            SqlFn.LIST_TRANSFORM, SqlFn.LIST_CONCAT, SqlFn.LIST_GET, SqlFn.LIST_POSITION, SqlFn.LIST_AT,
            SqlFn.LIST_EXISTS, SqlFn.LIST_FOR_ALL, SqlFn.STRUCT_INSERT, SqlFn.UNNEST, SqlFn.LIST_FLATTEN,
            SqlFn.JSON_MERGE_PATCH, SqlFn.SQRT, SqlFn.CBRT, SqlFn.EXP, SqlFn.LN, SqlFn.LOG10, SqlFn.POW, SqlFn.PI,
            SqlFn.ERF, SqlFn.SIN, SqlFn.COS, SqlFn.TAN, SqlFn.ASIN, SqlFn.ACOS, SqlFn.ATAN, SqlFn.ATAN2, SqlFn.SINH,
            SqlFn.COSH, SqlFn.TANH, SqlFn.ACOS_IN_DOMAIN, SqlFn.ASIN_IN_DOMAIN, SqlFn.CEILING, SqlFn.FLOOR,
            SqlFn.ROUND, SqlFn.SIGN, SqlFn.XOR, SqlFn.BIT_AND, SqlFn.BIT_OR, SqlFn.BIT_XOR, SqlFn.BIT_SHIFT_LEFT,
            SqlFn.BIT_SHIFT_RIGHT, SqlFn.BIT_NOT, SqlFn.REGEXP_EXTRACT, SqlFn.REGEXP_EXTRACT_ALL,
            SqlFn.REGEXP_REPLACE, SqlFn.REGEXP_FULL_MATCH, SqlFn.IS_NUMERIC, SqlFn.MAP_FROM_LISTS,
            SqlFn.MAP_FROM_ENTRIES, SqlFn.MAP_EMPTY, SqlFn.MAP_EXTRACT, SqlFn.MAP_KEYS, SqlFn.MAP_VALUES,
            SqlFn.MAP_CONCAT, SqlFn.SUBSTRING, SqlFn.SUBSTRING_AS_GIVEN, SqlFn.STRPOS, SqlFn.STARTS_WITH,
            SqlFn.ENDS_WITH, SqlFn.MATCHES, SqlFn.LEFT, SqlFn.RIGHT, SqlFn.LPAD, SqlFn.RPAD, SqlFn.TRIM, SqlFn.LTRIM,
            SqlFn.RTRIM, SqlFn.REPLACE, SqlFn.SPLIT, SqlFn.SPLIT_PART, SqlFn.TRANSLATE, SqlFn.PURE_SPLIT_PART,
            SqlFn.REVERSE_STRING, SqlFn.ASCII_CODE, SqlFn.CHR, SqlFn.UC_FIRST, SqlFn.LC_FIRST, SqlFn.BINARY_COLLATE,
            SqlFn.ENCODE_BASE64, SqlFn.LEVENSHTEIN, SqlFn.GUID, SqlFn.HASH, SqlFn.MD5, SqlFn.SHA1, SqlFn.SHA256,
            SqlFn.RANDOM, SqlFn.COT, SqlFn.RADIANS, SqlFn.DEGREES, SqlFn.INT_DIVIDE, SqlFn.REPEAT_STR,
            SqlFn.JARO_WINKLER, SqlFn.DECODE_BASE64, SqlFn.LIST_LENGTH, SqlFn.LIST_ZIP, SqlFn.LIST_DISTINCT,
            SqlFn.LIST_APPEND, SqlFn.LIST_SUM, SqlFn.LIST_MIN, SqlFn.LIST_MAX, SqlFn.LIST_AVG, SqlFn.LIST_MEDIAN,
            SqlFn.LIST_MODE, SqlFn.LIST_SORT, SqlFn.LIST_SORT_DESC, SqlFn.LIST_TAIL, SqlFn.LIST_INIT, SqlFn.RANGE_FN,
            SqlFn.LIST_PRODUCT, SqlFn.LIST_REDUCE, SqlFn.LIST_SLICE, SqlFn.REPEAT_VALUE, SqlFn.LIST_BOOL_AND,
            SqlFn.LIST_BOOL_OR, SqlFn.IS_DISTINCT_FROM, SqlFn.ALL_DISTINCT, SqlFn.NULL_SAFE_EQUAL,
            SqlFn.NULL_SAFE_NOT_EQUAL, SqlFn.SAME_IN_ORDER, SqlFn.SAME_IN_ANY_ORDER, SqlFn.LIST_REVERSE,
            SqlFn.TYPEOF, SqlFn.ROUND_HALF_UP, SqlFn.ROUND_RAW, SqlFn.DECIMAL_RAW, SqlFn.ERROR, SqlFn.TO_VARIANT,
            SqlFn.BOOL_TO_TEXT, SqlFn.DECIMAL_TO_TEXT, SqlFn.FLOAT_TO_TEXT, SqlFn.VARIANT_ELEMENTS,
            SqlFn.VARIANT_GET, SqlFn.JSON_TYPE, SqlFn.JSON_ARRAY_LENGTH, SqlFn.JSON_PRETTY);

    @Test
    void everyFunctionMayFollowASessionOrFollowsNone() {
        List<SqlFn> onBoth = new ArrayList<>();
        List<SqlFn> onNeither = new ArrayList<>();
        for (SqlFn fn : SqlFn.values()) {
            boolean may = SqlFn.MAY_FOLLOW_A_SESSION.contains(fn);
            boolean none = FOLLOWS_NONE.contains(fn);
            if (may && none) {
                onBoth.add(fn);
            } else if (!may && !none) {
                onNeither.add(fn);
            }
        }
        assertEquals(List.of(), onBoth, "a function is on both lists");
        assertEquals(List.of(), onNeither, "a function is on neither list: say whether its answer can follow the session that"
                + " runs it, on any database, before a view's text may hold it");
    }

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
    void aDialectWritesForAnyReaderOnlyWhatMayFollowASession() {
        assertEquals(Set.of(DatabaseType.DuckDB, DatabaseType.Postgres, DatabaseType.Snowflake), deploying().keySet());
        deploying().forEach((type, dialect) -> {
            Set<SqlFn> written = java.util.Objects.requireNonNull(dialect.deployedViews()).writtenForAnyReader();
            assertTrue(SqlFn.MAY_FOLLOW_A_SESSION.containsAll(written), type + " lists a function that follows no session");
            assertTrue(written.containsAll(Set.of(SqlFn.TODAY, SqlFn.NOW)), type + " writes today and now for any reader");
        });
    }

    /** What a session of lite's sets on each database lite deploys views on, each setting with how a kept text does
     *  without it. A reader's session has none of them. */
    static final Map<DatabaseType, Map<String, String>> SET_BY_LITE = Map.of(
            DatabaseType.DuckDB, Map.of("SET TimeZone='UTC'", "today and now are written by their own forms; every other"
                    + " function is written over a date or a time that holds no zone, and an instant is refused"),
            DatabaseType.Postgres, Map.of("SET TimeZone='UTC'", "today is written by its own form and now names UTC; every"
                    + " other function is written over a date or a time that holds no zone, and an instant is refused"),
            DatabaseType.Snowflake, Map.of(
                    "TIMEZONE = 'UTC'", "today and now are written by their own forms; every other function is written over"
                            + " a date or a time that holds no zone, and an instant is refused",
                    "WEEK_START = 1", "a week's first day is written from the ISO weekday; a week's number and a weekday's"
                            + " are the ISO functions; a time bucket of weeks is refused",
                    "WEEK_OF_YEAR_POLICY = 1", "a week's number is the ISO function, which no policy changes",
                    "TIMESTAMP_TYPE_MAPPING = 'TIMESTAMP_NTZ'", "a date-time's type is named TIMESTAMP_NTZ outright, in a"
                            + " cast, a literal and a date-time made of its parts",
                    "QUOTED_IDENTIFIERS_IGNORE_CASE = FALSE", "every name a text holds is written once and in one case, so"
                            + " reading them in any case finds the same ones",
                    "MULTI_STATEMENT_COUNT = 0", "a view's and a function's text is one statement",
                    "JSON_INDENT = 0", "how a session shows a document; a text that turns one into text names its form",
                    "STRICT_JSON_OUTPUT = TRUE", "how a session shows a document; a text that turns one into text names its"
                            + " form"));

    @Test
    void whatASessionOfLitesSetsIsWrittenWithHowAKeptTextDoesWithoutIt() {
        deploying().forEach((type, dialect) -> {
            List<String> set = new ArrayList<>();
            for (String statement : dialect.sessionSetup()) {
                String settings = statement.startsWith("ALTER SESSION SET ") ? statement.substring("ALTER SESSION SET ".length())
                        : statement;
                set.addAll(List.of(settings.split(", ")));
            }
            assertEquals(new java.util.TreeSet<>(java.util.Objects.requireNonNull(SET_BY_LITE.get(type)).keySet()),
                    new java.util.TreeSet<>(set), type + ": a session"
                    + " of lite's sets something a view's reader has not: say how a kept text does without it");
        });
    }
}
