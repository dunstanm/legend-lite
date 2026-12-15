// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.executionplan.ExecutionPlan;
import com.legend.values.PureDateLiteral;
import com.legend.values.PureTimeLiteral;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The typed seam's decode ({@link JdbcDecodeCases}) on DuckDB's driver. */
class JdbcDecodeDuckDbTest {

    private static final com.legend.model.ConnectionDefinition.DatabaseType DUCKDB =
            com.legend.model.ConnectionDefinition.DatabaseType.DuckDB;

    @Test
    void theSlotDecidesTheCarrier_onDuckDb() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:")) {
            List<Object> r = JdbcDecodeCases.row(c, DUCKDB, "SELECT 7::BIGINT AS i, 'seven' AS s, 1.5::DOUBLE AS f, 2.50::DECIMAL(10,2) AS d,"
                    + " DATE '2024-01-02' AS day, TIMESTAMP '2024-01-02 10:30:00.123' AS ts, TIME '10:30:00' AS t,"
                    + " true AS b, NULL::INTEGER AS n, [1, 2]::BIGINT[] AS l, {'name': 'a', 'age': 1} AS st,"
                    + " '{\"k\": 1}'::JSON AS j, 170141183460469231731687303715884105727::HUGEINT AS h",
                    List.of(JdbcDecodeCases.col("i", "Integer", "BIGINT"), JdbcDecodeCases.col("s", "String", "VARCHAR"), JdbcDecodeCases.col("f", "Float", "DOUBLE"),
                            JdbcDecodeCases.col("d", "Decimal", "DECIMAL(10,2)"), JdbcDecodeCases.col("day", "StrictDate", "DATE"),
                            JdbcDecodeCases.col("ts", "DateTime", "TIMESTAMP"), JdbcDecodeCases.col("t", "Time", "TIME"), JdbcDecodeCases.col("b", "Boolean", "BOOLEAN"),
                            JdbcDecodeCases.opt("n", "Integer", "INTEGER"), JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>"),
                            JdbcDecodeCases.col("st", "t::P", "STRUCT<name VARCHAR, age INTEGER>"),
                            JdbcDecodeCases.col("j", "meta::pure::metamodel::variant::Variant", "JSON"),
                            JdbcDecodeCases.col("h", "Integer", "HUGEINT")));
            assertEquals(7L, r.get(0));
            assertEquals("seven", r.get(1));
            assertEquals(1.5d, r.get(2));
            assertEquals(new BigDecimal("2.50"), r.get(3));
            assertEquals(PureDateLiteral.parse("2024-01-02"), r.get(4));
            // a timestamp as the engine reads one: nine digits (PureDateLiteral.fromDatabaseTimestamp)
            assertEquals(PureDateLiteral.parse("2024-01-02T10:30:00.123000000"), r.get(5));
            assertEquals(PureTimeLiteral.parse("10:30:00"), r.get(6));
            assertEquals(true, r.get(7));
            assertNull(r.get(8));
            assertEquals(List.of(1L, 2L), r.get(9));
            assertEquals(Map.of("name", "a", "age", 1L), r.get(10));
            assertEquals("{\"k\":1}", r.get(11));
            assertEquals(new BigInteger("170141183460469231731687303715884105727"), r.get(12));
        }
    }

    /** A statement's read decides each column once (JdbcDecode.Reader, the payoff measurement, 2026-11-01): a
     *  timestamp column read as java.time from its first non-null cell on answers every row as the per-cell read does
     *  -- its nulls, the precision each value holds, a value before the first one seen -- and so does a column whose
     *  first rows are null. */
    @Test
    void aStatementsReadAnswersEveryRowAsTheCellReadDoes() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:")) {
            String values = "SELECT ts, t FROM (VALUES (1, NULL, NULL), (2, TIMESTAMP '2024-01-02 10:30:00.123456',"
                    + " NULL), (3, NULL, TIME '10:30:00'), (4, TIMESTAMP '1999-12-31 23:59:59', TIME '23:59:59.5'),"
                    + " (5, TIMESTAMP '0044-03-15 12:00:00', NULL)) v(k, ts, t)";
            List<ExecutionPlan.Column> columns = List.of(JdbcDecodeCases.opt("ts", "DateTime", "TIMESTAMP"),
                    JdbcDecodeCases.opt("t", "Time", "TIME"));
            List<List<Object>> rows = JdbcDecodeCases.rows(c, DUCKDB, values + " ORDER BY k", columns);
            // each row read alone: its column's first cell, so the per-cell read
            List<List<Object>> cellByCell = new ArrayList<>();
            for (int k = 1; k <= 5; k++) {
                cellByCell.add(JdbcDecodeCases.row(c, DUCKDB, values + " WHERE k = " + k, columns));
            }
            assertEquals(cellByCell, rows);
            assertNull(rows.get(0).get(0));
            assertEquals(PureDateLiteral.parse("2024-01-02T10:30:00.123456000"), rows.get(1).get(0));
            assertNull(rows.get(2).get(0));
            assertEquals(PureDateLiteral.parse("1999-12-31T23:59:59.000000000"), rows.get(3).get(0));
            assertEquals(PureDateLiteral.parse("0044-03-15T12:00:00.000000000"), rows.get(4).get(0));
            assertEquals(PureTimeLiteral.parse("10:30:00"), rows.get(2).get(1));
        }
    }

    /** A text the database holds under a numeric slot is the column's own text unless the Pure type is numeric (the
     *  engine's test store declares an INT over a VARCHAR column; step 6's finding), and a Float the store holds as
     *  an integer is the integer the database holds. */
    @Test
    void aTextUnderANumericSlotIsTheTextUnlessThePureTypeIsNumeric() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:")) {
            assertEquals("7", JdbcDecodeCases.row(c, DUCKDB, "SELECT '7' AS id", List.of(JdbcDecodeCases.col("id", "String", "INTEGER"))).get(0));
            assertEquals(7L, JdbcDecodeCases.row(c, DUCKDB, "SELECT '7' AS id", List.of(JdbcDecodeCases.col("id", "Integer", "INTEGER"))).get(0));
            assertEquals(1000000L, JdbcDecodeCases.row(c, DUCKDB, "SELECT 1000000::INTEGER AS q", List.of(JdbcDecodeCases.col("q", "Float", "INTEGER"))).get(0));
            // a number under a text slot keeps its digits
            assertEquals("2.50", JdbcDecodeCases.row(c, DUCKDB, "SELECT 2.50::DECIMAL(10,2) AS d", List.of(JdbcDecodeCases.col("d", "String", "VARCHAR"))).get(0));
        }
    }

    /** No slot (a late-bound grid's column): the Pure type decides, and a class or Any takes the driver's own kind. */
    @Test
    void withoutASlotThePureTypeDecides() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:")) {
            List<Object> r = JdbcDecodeCases.row(c, DUCKDB, "SELECT 7 AS i, 1.5 AS f, 'x' AS s, DATE '2024-01-02' AS d, 3 AS any",
                    List.of(JdbcDecodeCases.col("i", "Integer", null), JdbcDecodeCases.col("f", "Float", null), JdbcDecodeCases.col("s", "String", null),
                            JdbcDecodeCases.col("d", "Date", null), JdbcDecodeCases.col("any", "meta::pure::metamodel::type::Any", null)));
            assertEquals(7L, r.get(0));
            assertEquals(1.5d, r.get(1));
            assertEquals("x", r.get(2));
            assertEquals(PureDateLiteral.parse("2024-01-02"), r.get(3));
            assertEquals(7L, r.get(4) instanceof Long ? 7L : r.get(4));
            assertEquals(3L, r.get(4));
        }
    }

    /** A cell no rule reads is refused by name, never guessed; a statement answering other columns than the plan's
     *  is refused before a row is read. */
    @Test
    void whatNoRuleReadsIsRefusedByName() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:")) {
            String refused = assertThrows(IllegalStateException.class,
                    () -> JdbcDecodeCases.row(c, DUCKDB, "SELECT 'x' AS b", List.of(JdbcDecodeCases.col("b", "Boolean", "BOOLEAN")))).getMessage();
            assertTrue(refused.startsWith("column 'b' is declared Boolean in slot BOOLEAN, and the driver's value, a"
                    + " java.lang.String x, is not of that kind"), refused);
            String columns = assertThrows(IllegalStateException.class,
                    () -> JdbcDecodeCases.row(c, DUCKDB, "SELECT 1 AS a, 2 AS b", List.of(JdbcDecodeCases.col("a", "Integer", "INTEGER")))).getMessage();
            assertEquals("the statement answers 2 columns, and the plan declares 1 [a]: a typed-rows statement"
                    + " answers the plan's columns in their order", columns);
        }
    }

    private static final String VARIANT = "meta::pure::metamodel::variant::Variant";

    /** One statement and the plan's columns it answers. */
    private record Case(String sql, List<ExecutionPlan.Column> columns) {
        static Case of(String sql, ExecutionPlan.Column... columns) {
            return new Case(sql, List.of(columns));
        }
    }

    /** A statement answering {@code texts} one a row, in their order, as column {@code j}; a null is a SQL NULL. */
    private static String texts(List<String> texts) {
        StringBuilder sql = new StringBuilder("SELECT j FROM (VALUES ");
        for (int k = 0; k < texts.size(); k++) {
            String t = texts.get(k);
            sql.append(k == 0 ? "" : ", ").append('(').append(k).append(", ")
                    .append(t == null ? "NULL" : "'" + t.replace("'", "''") + "'").append(')');
        }
        return sql.append(") v(k, j) ORDER BY k").toString();
    }

    /** Lists, structs and maps of every kind a batch holds in buffers, and of kinds a cell carries: null structures,
     *  empty ones, null items, structures inside structures. */
    private static List<Case> structures() {
        List<Case> cases = new ArrayList<>();
        // {the element's Pure type, its slot, DuckDB's type, an element of row i}
        String[][] kinds = {
                {"Integer", "BIGINT", "BIGINT", "i"}, {"Integer", "INTEGER", "INTEGER", "i"},
                {"Float", "DOUBLE", "DOUBLE", "i / 4"}, {"Boolean", "BOOLEAN", "BOOLEAN", "i % 2 = 0"},
                {"String", "VARCHAR", "VARCHAR", "'name-' || i"},
                {"Decimal", "DECIMAL(10,2)", "DECIMAL(10,2)", "i / 4"},
                // a decimal at another scale than its slot declares: each element its exact carrier
                {"Decimal", "DECIMAL(10,2)", "DECIMAL(10,3)", "i / 8"},
                {"DateTime", "TIMESTAMP", "TIMESTAMP", "TIMESTAMP '2024-01-02 10:30:00.123456' + to_days(i::INTEGER)"},
                {"DateTime", "TIMESTAMP", "TIMESTAMP_NS", "TIMESTAMP '2024-01-02 10:30:00.123456' + to_days(i::INTEGER)"},
                {"DateTime", "TIMESTAMP", "TIMESTAMP_S", "TIMESTAMP '1969-12-31 23:59:59' + to_days(i::INTEGER)"},
                // kinds a cell carries: a list read whole holds their carriers
                {"StrictDate", "DATE", "DATE", "DATE '2024-01-02' + i::INTEGER"},
                {"Integer", "HUGEINT", "HUGEINT", "170141183460469231731687303715884105727 - i"},
                {"Integer", "UBIGINT", "UBIGINT", "18446744073709551615 - i"}};
        for (String[] k : kinds) {
            String item = "(" + k[3] + ")::" + k[2];
            cases.add(Case.of("SELECT CASE WHEN i % 5 = 1 THEN NULL WHEN i % 5 = 2 THEN [] ELSE [" + item + ", NULL, "
                    + item + "] END::" + k[2] + "[] AS l FROM range(11) t(i) ORDER BY i",
                    JdbcDecodeCases.many("l", k[0], "ARRAY<" + k[1] + ">")));
        }
        // rows of a filter, each list as its chunk holds it; a list every row shares; more rows than a chunk holds;
        // a list longer than a chunk
        cases.add(Case.of("SELECT l FROM (SELECT [i, i + 1, i + 2] AS l, i FROM range(7000) t(i)) WHERE i % 3 = 0",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>")));
        cases.add(Case.of("SELECT [1, 2, 3]::BIGINT[] AS l FROM range(11)",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>")));
        cases.add(Case.of("SELECT ['a' || i, 'b'] AS l FROM range(5000) t(i)",
                JdbcDecodeCases.many("l", "String", "ARRAY<VARCHAR>")));
        cases.add(Case.of("SELECT range(i * 2500) AS l FROM range(4) t(i)",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>")));
        cases.add(Case.of("SELECT list_reverse([i, i + 1]) AS l, [i] AS m FROM range(11) t(i) ORDER BY i DESC",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>"),
                JdbcDecodeCases.many("m", "Integer", "ARRAY<BIGINT>")));
        // a struct: a null one, null fields, a field that is a list
        cases.add(Case.of("SELECT CASE WHEN i % 4 = 1 THEN NULL WHEN i % 4 = 2 THEN {'name': NULL, 'age': NULL}"
                + " ELSE {'name': 'name-' || i, 'age': i} END AS s FROM range(11) t(i) ORDER BY i",
                JdbcDecodeCases.opt("s", "t::P", "STRUCT<name VARCHAR, age BIGINT>")));
        cases.add(Case.of("SELECT {'name': 'name-' || i, 'age': i} AS s FROM range(11) t(i)",
                JdbcDecodeCases.col("s", "t::P", "STRUCT<name VARCHAR, age BIGINT>")));
        cases.add(Case.of("SELECT {'name': 'name-' || i, 'tags': CASE WHEN i % 3 = 0 THEN NULL ELSE [i, NULL] END,"
                + " 'at': TIMESTAMP '2024-01-02 10:30:00.5', 'd': 2.50::DECIMAL(10,2), 'f': i / 4, 'ok': i % 2 = 0}"
                + " AS s FROM range(11) t(i)",
                JdbcDecodeCases.col("s", "t::P", "STRUCT<name VARCHAR, tags ARRAY<BIGINT>, at TIMESTAMP,"
                        + " d DECIMAL(10,2), f DOUBLE, ok BOOLEAN>")));
        // a list of structs: a null struct among them, and none
        cases.add(Case.of("SELECT CASE WHEN i % 4 = 1 THEN NULL ELSE [{'name': 'a' || i, 'age': i}, NULL,"
                + " {'name': NULL, 'age': NULL}] END AS l FROM range(11) t(i) ORDER BY i",
                JdbcDecodeCases.many("l", "t::P", "ARRAY<STRUCT<name VARCHAR, age BIGINT>>")));
        cases.add(Case.of("SELECT [{'name': 'a' || i, 'age': i}, {'name': 'b', 'age': NULL}] AS l"
                + " FROM range(11) t(i)",
                JdbcDecodeCases.many("l", "t::P", "ARRAY<STRUCT<name VARCHAR, age BIGINT>>")));
        // a map: a null one, an empty one, a null value, keys of another kind
        cases.add(Case.of("SELECT CASE WHEN i % 4 = 1 THEN NULL WHEN i % 4 = 2 THEN MAP {} ELSE MAP {'a': i, 'b': NULL,"
                + " 'k' || i: i + 1} END::MAP(VARCHAR, BIGINT) AS m FROM range(11) t(i) ORDER BY i",
                JdbcDecodeCases.opt("m", "meta::pure::metamodel::type::Any", "MAP<VARCHAR, BIGINT>")));
        cases.add(Case.of("SELECT MAP {i: 'v' || i, i + 100: NULL} AS m FROM range(11) t(i)",
                JdbcDecodeCases.col("m", "meta::pure::metamodel::type::Any", "MAP<BIGINT, VARCHAR>")));
        cases.add(Case.of("SELECT MAP {'k': [i, i + 1], 'e': []} AS m FROM range(11) t(i)",
                JdbcDecodeCases.col("m", "meta::pure::metamodel::type::Any", "MAP<VARCHAR, ARRAY<BIGINT>>")));
        // beside columns of other kinds, and no rows at all
        cases.add(Case.of("SELECT i AS k, [i] AS l, 'x' || i AS s, {'name': 'n', 'age': i} AS st, MAP {'a': i} AS m"
                + " FROM range(11) t(i)",
                JdbcDecodeCases.col("k", "Integer", "BIGINT"), JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>"),
                JdbcDecodeCases.col("s", "String", "VARCHAR"),
                JdbcDecodeCases.col("st", "t::P", "STRUCT<name VARCHAR, age BIGINT>"),
                JdbcDecodeCases.col("m", "meta::pure::metamodel::type::Any", "MAP<VARCHAR, BIGINT>")));
        cases.add(Case.of("SELECT [i] AS l, {'name': 'n', 'age': i} AS st, MAP {'a': i} AS m FROM range(11) t(i)"
                + " WHERE i < 0",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>"),
                JdbcDecodeCases.col("st", "t::P", "STRUCT<name VARCHAR, age BIGINT>"),
                JdbcDecodeCases.col("m", "meta::pure::metamodel::type::Any", "MAP<VARCHAR, BIGINT>")));
        // a list one row holds and a join gives to every row
        cases.add(Case.of("SELECT a.l AS l, a.m AS m FROM (SELECT [1, 2, 3]::BIGINT[] AS l, MAP {'a': 1} AS m) a,"
                + " range(11) t(i)",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>"),
                JdbcDecodeCases.opt("m", "meta::pure::metamodel::type::Any", "MAP<VARCHAR, BIGINT>")));
        // structures no layout holds, each cell its carrier: a list of a fixed length, and the lists it holds
        cases.add(Case.of("SELECT [i, i + 1]::BIGINT[2] AS l FROM range(11) t(i)",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>")));
        cases.add(Case.of("SELECT [[i, NULL], []]::BIGINT[][2] AS l FROM range(11) t(i)",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<ARRAY<BIGINT>>")));
        // a list of lists, each held whole
        cases.add(Case.of("SELECT CASE WHEN i % 4 = 1 THEN NULL ELSE [[i, NULL], [], NULL, [i + 1]] END::BIGINT[][] AS l"
                + " FROM range(11) t(i) ORDER BY i",
                JdbcDecodeCases.many("l", "Integer", "ARRAY<ARRAY<BIGINT>>")));
        return cases;
    }

    /** JSON texts lite's writer would write back as they stand. */
    private static final List<String> WRITTEN_AS_THEY_STAND = java.util.Arrays.asList(
            "{\"a\":1}", "[1,2,3]", "\"text\"", null, "{\"a\":{\"b\":[1,{\"c\":null}]},\"d\":\"x\"}", "{}", "[]", "\"\"",
            "1", "-12", "1.5", "true", "false", "null", "\"\\n\\t\\\"\\\\\"", "{\"k\":\"caf\u00e9 \ud83d\ude00\"}",
            "[{\"a\":1,\"b\":\"name-1\"},{\"a\":2,\"b\":null}]", "0.1", "-1.25", "[[],[[]],{}]",
            // a text that spells what DuckDB writes for a double that is no number: a text all the same
            "\"NaN\"", "{\"Infinity\":\"-Infinity\"}", "[\"x NaN y\",\"\"]",
            // a number with a fraction or an exponent: the writer keeps its token, whatever it spells
            "1.50", "1E5", "1.0", "1e5", "1e-7", "0.1234567890123456789", "1.0E10", "[1e999999999]");

    /** JSON texts it would write another way (spaces, other escapes, {@code -0}, a name twice, what DuckDB writes
     *  for a double that is no number), and whole numbers of eighteen digits or more, which it writes as they stand
     *  and the check does not read. */
    private static final List<String> WRITTEN_ANOTHER_WAY = java.util.Arrays.asList(
            "{\"a\": 1}", "[1, 2]", " 1", "\"a\\/b\"", "\"\\u00e9\"", "\"\\u0001\"", "-0",
            "12345678901234567890", "123456789012345678", "{\"a\":1,\"a\":2}",
            "[NaN,Infinity,-Infinity]", "100000000000000000000000", "{\"a\":1}\n", "1e0000000005");

    /** A Variant's cells: every text written as it stands, some of them another way, and the two among each other
     *  (a batch whose cells are all written as they stand is read whole; any other, cell by cell). */
    private static List<Case> variants() {
        List<String> mixed = new ArrayList<>(WRITTEN_AS_THEY_STAND);
        mixed.addAll(WRITTEN_ANOTHER_WAY);
        mixed.addAll(WRITTEN_AS_THEY_STAND);
        List<Case> cases = new ArrayList<>();
        for (List<String> texts : List.of(WRITTEN_AS_THEY_STAND, WRITTEN_ANOTHER_WAY, mixed)) {
            // under a JSON slot the cell is the text lite's writer writes; under none, the text the database holds
            cases.add(Case.of(texts(texts), JdbcDecodeCases.opt("j", VARIANT, "JSON")));
            cases.add(Case.of(texts(texts), JdbcDecodeCases.opt("j", VARIANT, null)));
        }
        cases.add(Case.of("SELECT json_object('a', i, 'b', 'name-' || i) AS j FROM range(5000) t(i)",
                JdbcDecodeCases.col("j", VARIANT, "JSON")));
        cases.add(Case.of("SELECT to_json({'a': i, 'b': [i, NULL], 'c': i / 4})::VARCHAR AS j FROM range(11) t(i)",
                JdbcDecodeCases.col("j", VARIANT, "JSON")));
        return cases;
    }

    /** A value's many elements, one a row under their own slot (a property's values, a class's instances as the
     *  product plans them: a struct a row, its identity fields beside its properties): the kinds a batch holds in
     *  buffers, nulls among them, and more rows than a chunk holds. */
    private static List<Case> valuesOfMany() {
        List<String> mixed = new ArrayList<>(WRITTEN_AS_THEY_STAND);
        mixed.addAll(WRITTEN_ANOTHER_WAY);
        List<Case> cases = new ArrayList<>();
        cases.add(Case.of("SELECT CASE WHEN i % 5 = 1 THEN NULL ELSE i END AS v,"
                + " CASE WHEN i % 4 = 1 THEN NULL ELSE 'name-' || i END AS s, i / 4 AS f, i % 2 = 0 AS b,"
                + " (i / 4)::DECIMAL(10,2) AS d, (i / 8)::DECIMAL(10,3) AS d3,"
                + " TIMESTAMP '2024-01-02 10:30:00.123456' + to_days(i::INTEGER) AS t,"
                + " DATE '2024-01-02' + i::INTEGER AS day FROM range(11) t(i) ORDER BY i",
                JdbcDecodeCases.many("v", "Integer", "BIGINT"), JdbcDecodeCases.many("s", "String", "VARCHAR"),
                JdbcDecodeCases.many("f", "Float", "DOUBLE"), JdbcDecodeCases.many("b", "Boolean", "BOOLEAN"),
                JdbcDecodeCases.many("d", "Decimal", "DECIMAL(10,2)"),
                JdbcDecodeCases.many("d3", "Decimal", "DECIMAL(10,2)"),
                JdbcDecodeCases.many("t", "DateTime", "TIMESTAMP"), JdbcDecodeCases.many("day", "StrictDate", "DATE")));
        cases.add(Case.of("SELECT CASE WHEN i % 4 = 1 THEN NULL ELSE {'name': 'name-' || i, 'age': i,"
                + " 'tags': CASE WHEN i % 3 = 0 THEN NULL ELSE ['t' || i, NULL] END, 'boss': CASE WHEN i % 2 = 0 THEN NULL"
                + " ELSE {'name': 'b', '__id': 'o2', '__type': 't::P'} END, '__id': 'o1#' || i, '__type': 't::P'} END"
                + " AS value FROM range(11) t(i) ORDER BY i",
                JdbcDecodeCases.many("value", "t::P", "STRUCT<name VARCHAR, age BIGINT, tags ARRAY<VARCHAR>,"
                        + " boss STRUCT<name VARCHAR, __id VARCHAR, __type VARCHAR>, __id VARCHAR, __type VARCHAR>")));
        cases.add(Case.of("SELECT {'name': 'name-' || i, 'age': i, '__id': 'o1#' || i, '__type': 't::P'} AS value"
                + " FROM range(5000) t(i)",
                JdbcDecodeCases.many("value", "t::P", "STRUCT<name VARCHAR, age BIGINT, __id VARCHAR, __type VARCHAR>")));
        cases.add(Case.of("SELECT CASE WHEN i % 4 = 1 THEN NULL ELSE MAP {'a': i, 'b': NULL} END::MAP(VARCHAR, BIGINT)"
                + " AS value FROM range(11) t(i) ORDER BY i",
                JdbcDecodeCases.many("value", "meta::pure::metamodel::type::Any", "MAP<VARCHAR, BIGINT>")));
        cases.add(Case.of("SELECT json_object('a', i, 'b', 'name-' || i) AS value FROM range(11) t(i)",
                JdbcDecodeCases.many("value", VARIANT, "JSON")));
        cases.add(Case.of(texts(mixed), JdbcDecodeCases.many("j", VARIANT, "JSON")));
        cases.add(Case.of(texts(mixed), JdbcDecodeCases.many("j", VARIANT, null)));
        cases.add(Case.of("SELECT i AS value FROM range(5000) t(i)", JdbcDecodeCases.many("value", "Integer", "BIGINT")));
        cases.add(Case.of("SELECT 'name-' || i AS value FROM range(5000) t(i) WHERE i % 3 = 0",
                JdbcDecodeCases.many("value", "String", "VARCHAR")));
        return cases;
    }

    /** A list, a struct, a map and a Variant are read whole from DuckDB's vectors where the batch holds their kind
     *  in buffers (the serving path's phase 7, 2026-12-15), and every cell is the cell the driver's read answers:
     *  the same statement read through DuckDB's JDBC driver, which decodes each cell alone, and through the
     *  product's session, in batches of three rows (a chunk's rows from the middle of it) and in batches a whole
     *  chunk fits. */
    @Test
    void aStructureReadWholeAnswersEveryCellAsTheDriversReadDoes() throws Exception {
        List<Case> cases = structures();
        cases.addAll(variants());
        cases.addAll(valuesOfMany());
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:");
                Sessions.Session s = com.legend.testbackend.TestBackends.of(DUCKDB).openSession()) {
            for (Case k : cases) {
                List<List<Object>> driver = JdbcDecodeCases.rows(c, DUCKDB, k.sql(), k.columns());
                assertEquals(driver, JdbcDecodeCases.rows(s, DUCKDB, k.sql(), k.columns()), k.sql());
                assertEquals(driver, JdbcDecodeCases.rows(s, DUCKDB, k.sql(), k.columns(), 4096), k.sql());
            }
        }
    }

    private static final String[] WORDS = {"NaN", "Infinity", "-Infinity", "a", "name-1", " ", "caf\u00e9", "\\n",
            "\\\"", "\\\\", "x y", "", "\ud83d\ude00", "\\u0001", "/", "e", "-"};

    /** A JSON document as a database's writer might write one, no space in it. */
    private static void document(java.util.Random r, int depth, StringBuilder out) {
        switch (r.nextInt(depth > 3 ? 6 : 8)) {
            case 0 -> out.append(r.nextBoolean());
            case 1 -> out.append("null");
            case 2 -> out.append(r.nextInt(2000) - 1000);
            case 3 -> out.append(r.nextInt(100)).append('.').append(r.nextInt(100))
                    .append(r.nextInt(4) == 0 ? "e" + r.nextInt(5) : "");
            case 4, 5 -> string(r, out);
            case 6 -> {
                out.append('[');
                for (int i = r.nextInt(4); i > 0; i--) {
                    document(r, depth + 1, out);
                    out.append(i > 1 ? "," : "");
                }
                out.append(']');
            }
            default -> {
                out.append('{');
                for (int i = r.nextInt(4); i > 0; i--) {
                    out.append('"').append((char) ('a' + i)).append(WORDS[r.nextInt(WORDS.length)]).append("\":");
                    document(r, depth + 1, out);
                    out.append(i > 1 ? "," : "");
                }
                out.append('}');
            }
        }
    }

    private static void string(java.util.Random r, StringBuilder out) {
        out.append('"');
        for (int i = r.nextInt(4); i > 0; i--) {
            out.append(WORDS[r.nextInt(WORDS.length)]);
        }
        out.append('"');
    }

    /** The read of a Variant column whole rests on one fact: a text {@code Json.CompactCheck} calls compact is the
     *  text the cell read answers for it -- the document DuckDB's cell is read as ({@link NonFiniteJson#parse}: a
     *  bare NaN or Infinity is a number there), written by lite's writer. Over generated documents and each damaged
     *  a byte at a time (a space, a quote, a bare token, half a character), every one called compact is that text,
     *  byte for byte; and most documents a database writes are called compact, or the whole read gains nothing. */
    @Test
    void aVariantTextCalledCompactIsTheTextTheCellReadAnswers() {
        com.legend.json.Json.CompactCheck check = new com.legend.json.Json.CompactCheck();
        java.util.Random r = new java.util.Random(20261215);
        byte[] alphabet = "NaIfy-0e.,:[]{} \\\"ntu1\u00e9".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int written = 0;
        int compact = 0;
        int damagedAndCompact = 0;
        for (int k = 0; k < 3000; k++) {
            StringBuilder out = new StringBuilder();
            document(r, 0, out);
            byte[] bytes = out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            written++;
            for (int m = 0; m <= 12; m++) {
                byte[] text = bytes;
                if (m > 0 && bytes.length > 0) {
                    // one byte put in, taken out or changed
                    int at = r.nextInt(bytes.length);
                    byte b = alphabet[r.nextInt(alphabet.length)];
                    int kind = r.nextInt(3);
                    text = new byte[bytes.length + (kind == 0 ? 1 : kind == 1 ? -1 : 0)];
                    System.arraycopy(bytes, 0, text, 0, at);
                    if (kind != 1) {
                        text[at] = b;
                    }
                    System.arraycopy(bytes, at + (kind == 0 ? 0 : 1), text, at + (kind == 1 ? 0 : 1),
                            bytes.length - at - (kind == 0 ? 0 : 1));
                }
                if (!check.compact(text, 0, text.length)) {
                    continue;
                }
                String held = new String(text, java.nio.charset.StandardCharsets.UTF_8);
                assertEquals(held, com.legend.json.Json.toCompact(NonFiniteJson.parse(held)), held);
                org.junit.jupiter.api.Assertions.assertArrayEquals(text,
                        held.getBytes(java.nio.charset.StandardCharsets.UTF_8), held);
                compact += m == 0 ? 1 : 0;
                damagedAndCompact += m == 0 ? 0 : 1;
            }
        }
        assertTrue(compact > written * 9 / 10, compact + " of " + written + " written documents are called compact");
        assertTrue(damagedAndCompact > 500, damagedAndCompact + " damaged documents are called compact");
    }

    /** A Variant's text that is no JSON is refused by the product's read as the driver's read refuses it. */
    @Test
    void aVariantThatIsNoJsonIsRefusedAsTheDriversReadRefusesIt() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:");
                Sessions.Session s = com.legend.testbackend.TestBackends.of(DUCKDB).openSession()) {
            for (String text : List.of("{\"a\":", "[1,]", "{\"a\":1}{", "\"a\tb\"", "01", "tru",
                    // a number in JSON's grammar whose exponent the reader's exact decimal refuses (the audit of
                    // phase 7, 2026-12-15, M1: these were called compact and answered, a batch of them whole)
                    "1e99999999999", "[1e99999999999]", "{\"a\":1e2147483649}", "1e-2147483648", "1.5e-2147483647",
                    "0e99999999999")) {
                String sql = texts(List.of("{\"a\":1}", text));
                List<ExecutionPlan.Column> columns = List.of(JdbcDecodeCases.opt("j", VARIANT, "JSON"));
                Exception driver = assertThrows(Exception.class, () -> JdbcDecodeCases.rows(c, DUCKDB, sql, columns),
                        text);
                Exception product = assertThrows(Exception.class, () -> JdbcDecodeCases.rows(s, DUCKDB, sql, columns),
                        text);
                assertEquals(driver.getClass(), product.getClass(), text);
                assertEquals(driver.getMessage(), product.getMessage(), text);
            }
        }
    }
}
