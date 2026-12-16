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

    /** A kind of column DuckDB answers: its SQL, and the Pure type and the slot a plan would declare it under. */
    private record Kind(String sql, String type, String slot) {
    }

    private static final String ANY = "meta::pure::metamodel::type::Any";

    /** Every kind of column DuckDB 1.5.6 answers (its C library's type ids, each at least once), with the values
     *  at each kind's ends. */
    private static final List<Kind> KINDS = List.of(
            new Kind("true", "Boolean", "BOOLEAN"), new Kind("NULL", "Integer", "INTEGER"),
            new Kind("-128::TINYINT", "Integer", "TINYINT"), new Kind("-32768::SMALLINT", "Integer", "SMALLINT"),
            new Kind("-2147483648::INTEGER", "Integer", "INTEGER"),
            new Kind("-9223372036854775808::BIGINT", "Integer", "BIGINT"),
            new Kind("255::UTINYINT", "Integer", "SMALLINT"), new Kind("65535::USMALLINT", "Integer", "INTEGER"),
            new Kind("4294967295::UINTEGER", "Integer", "BIGINT"),
            new Kind("18446744073709551615::UBIGINT", "Integer", "UBIGINT"),
            new Kind("170141183460469231731687303715884105727::HUGEINT", "Integer", "HUGEINT"),
            new Kind("(-170141183460469231731687303715884105727)::HUGEINT", "Integer", "HUGEINT"),
            new Kind("340282366920938463463374607431768211455::UHUGEINT", "Integer", "UHUGEINT"),
            new Kind("0::BIGNUM", "Integer", "HUGEINT"), new Kind("255::BIGNUM", "Integer", "HUGEINT"),
            new Kind("(-256)::BIGNUM", "Integer", "HUGEINT"),
            new Kind("123456789012345678901234567890123456789012345678901234567890::BIGNUM", "Integer", "HUGEINT"),
            new Kind("(-123456789012345678901234567890123456789012345678901234567890)::BIGNUM", "Integer", "HUGEINT"),
            new Kind("1.5::FLOAT", "Float", "FLOAT"), new Kind("-0.1::DOUBLE", "Float", "DOUBLE"),
            new Kind("'NaN'::DOUBLE", "Float", "DOUBLE"), new Kind("'-Infinity'::DOUBLE", "Float", "DOUBLE"),
            new Kind("-12.5::DECIMAL(4,1)", "Decimal", "DECIMAL(4,1)"),
            new Kind("-12.500::DECIMAL(9,3)", "Decimal", "DECIMAL(9,3)"),
            new Kind("-12.500::DECIMAL(18,3)", "Decimal", "DECIMAL(18,3)"),
            new Kind("-12.5000000000::DECIMAL(38,10)", "Decimal", "DECIMAL(38,10)"),
            new Kind("'café'", "String", "VARCHAR"), new Kind("''", "String", "VARCHAR"),
            new Kind("'ab'::BLOB", "String", "VARCHAR"), new Kind("'\\xAA\\x00'::BLOB", "String", "VARCHAR"),
            new Kind("DATE '2024-01-02'", "StrictDate", "DATE"), new Kind("DATE '0044-03-15'", "StrictDate", "DATE"),
            new Kind("TIME '10:30:00.123456'", "Time", "TIME"),
            new Kind("TIME_NS '10:30:00.123456789'", "Time", "TIME"),
            new Kind("TIMETZ '10:30:00+02'", "Time", "TIME"),
            new Kind("TIMESTAMP '2024-01-02 10:30:00.123456'", "DateTime", "TIMESTAMP"),
            new Kind("TIMESTAMP '1969-12-31 23:59:59.999999'", "DateTime", "TIMESTAMP"),
            new Kind("TIMESTAMP_S '2024-01-02 10:30:00'", "DateTime", "TIMESTAMP"),
            new Kind("TIMESTAMP_MS '1969-12-31 23:59:59.999'", "DateTime", "TIMESTAMP"),
            new Kind("TIMESTAMP_NS '2024-01-02 10:30:00.123456789'", "DateTime", "TIMESTAMP"),
            new Kind("TIMESTAMP_NS '1969-12-31 23:59:59.999999999'", "DateTime", "TIMESTAMP"),
            new Kind("TIMESTAMPTZ '2024-01-02 10:30:00+02'", "DateTime", "TIMESTAMP"),
            new Kind("INTERVAL '1' DAY", "String", "VARCHAR"),
            new Kind("'6ba7b810-9dad-11d1-80b4-00c04fd430c8'::UUID", "String", "VARCHAR"),
            new Kind("'b'::ENUM('a','b')", "String", "VARCHAR"), new Kind("'101'::BIT", "String", "VARCHAR"),
            new Kind("'{\"k\": 1}'::JSON", "meta::pure::metamodel::variant::Variant", "JSON"),
            // a stored Variant in a UNION column, as the product's statement answers it: the dialect ends a whole
            // stored Variant in to_json (its Variant egress), so the read meets JSON, never DuckDB's UNION itself
            new Kind("to_json(union_value(n := 1))", "meta::pure::metamodel::variant::Variant", "JSON"),
            new Kind("to_json(union_value(s := 'a'))", "meta::pure::metamodel::variant::Variant", "JSON"),
            new Kind("[1, NULL, 3]::BIGINT[]", "Integer", "ARRAY<BIGINT>"),
            new Kind("[1, 2]::BIGINT[2]", "Integer", "ARRAY<BIGINT>"),
            new Kind("[['a'], []]::VARCHAR[][]", "String", "ARRAY<ARRAY<VARCHAR>>"),
            new Kind("{'a': 1, 'b': [DATE '2024-01-02']}", "t::P", "STRUCT<a INTEGER, b ARRAY<DATE>>"),
            new Kind("MAP {'a': 1, 'b': NULL}", ANY, "MAP<VARCHAR, INTEGER>"),
            new Kind("union_value(n := 1)", ANY, null), new Kind("1::VARIANT", ANY, null),
            new Kind("'POINT(0 0)'::GEOMETRY", ANY, null));

    /** The ways a plan declares a column over a kind: as the kind's own Pure type and slot, as text, with no slot
     *  under Any (a raw grid's column) and under Integer, and as a Float. */
    private static List<ExecutionPlan.Column> declared(Kind k, int way) {
        return List.of(switch (way) {
            case 0 -> k.slot() != null && k.slot().startsWith("ARRAY") ? JdbcDecodeCases.many("v", k.type(), k.slot())
                    : JdbcDecodeCases.opt("v", k.type(), k.slot());
            case 1 -> JdbcDecodeCases.opt("v", "String", "VARCHAR");
            case 2 -> JdbcDecodeCases.opt("v", ANY, null);
            case 3 -> JdbcDecodeCases.opt("v", "Integer", null);
            default -> JdbcDecodeCases.opt("v", "Float", "DOUBLE");
        });
    }

    private static final String[] WAYS = {"as itself", "as text", "as Any", "as Integer", "as Float"};

    private interface Read {
        List<List<Object>> rows() throws Exception;
    }

    /** What a read answered: each cell's Java class and value, or the refusal's kind and words. A refusal of a cell
     *  for its kind names the Java class that carried it, which is each read's own: its words end before that. */
    private static String answered(Read read) {
        try {
            StringBuilder out = new StringBuilder();
            for (List<Object> row : read.rows()) {
                for (Object cell : row) {
                    out.append(cell == null ? "null" : cell.getClass().getSimpleName() + " " + cell).append("; ");
                }
            }
            return out.toString();
        } catch (Exception e) {
            String words = String.valueOf(e.getMessage());
            int carrier = words.indexOf(", and the driver's value, a ");
            return "REFUSED " + e.getClass().getSimpleName() + ": " + (carrier < 0 ? words : words.substring(0, carrier));
        }
    }

    private static final String NOT_READ = "REFUSED NotImplementedException: DuckDB's %s cell is not read: cast it in"
            + " the SQL to a type the plan reads";

    /**
     * WHERE THE PRODUCT'S READ DOES NOT ANSWER WHAT DUCKDB'S JDBC DRIVER'S READ ANSWERED, each by name: the column
     * and the way it is declared, and what the product's read answers there. Every one is a refusal by name of what
     * that driver answered in a form of its own: its text of a list, a struct or a map under a text slot; a UNION's
     * member and a VARIANT's value read as the column; a GEOMETRY as its text (and, where that driver refused a
     * GEOMETRY for its kind, the refusal in other words). A row here the two reads agree on fails the test, as does
     * a difference that is no row.
     */
    private static final Map<String, String> DIFFERENCES = Map.ofEntries(
            Map.entry("[1, NULL, 3]::BIGINT[] as text", "REFUSED NotImplementedException: DuckDB's BIGINT[] cell is"
                    + " not read as text: a text slot reads a scalar"),
            Map.entry("[1, 2]::BIGINT[2] as text", "REFUSED NotImplementedException: DuckDB's BIGINT[2] cell is not"
                    + " read as text: a text slot reads a scalar"),
            Map.entry("[['a'], []]::VARCHAR[][] as text", "REFUSED NotImplementedException: DuckDB's VARCHAR[][] cell"
                    + " is not read as text: a text slot reads a scalar"),
            Map.entry("{'a': 1, 'b': [DATE '2024-01-02']} as text", "REFUSED NotImplementedException: DuckDB's"
                    + " STRUCT(a INTEGER, b DATE[]) cell is not read as text: a text slot reads a scalar"),
            Map.entry("MAP {'a': 1, 'b': NULL} as text", "REFUSED NotImplementedException: DuckDB's MAP(VARCHAR,"
                    + " INTEGER) cell is not read as text: a text slot reads a scalar"),
            Map.entry("union_value(n := 1) as itself", "REFUSED NotImplementedException: a raw grid's column 'v' of"
                    + " the database's type UNION: no Pure type is named for it (WireTypes)"),
            Map.entry("union_value(n := 1) as Any", "REFUSED NotImplementedException: a raw grid's column 'v' of the"
                    + " database's type UNION: no Pure type is named for it (WireTypes)"),
            Map.entry("union_value(n := 1) as text", "REFUSED NotImplementedException: DuckDB's UNION cell is not"
                    + " read as text: a text slot reads a scalar"),
            Map.entry("union_value(n := 1) as Integer", "REFUSED NotImplementedException: DuckDB's UNION cell is not"
                    + " read: cast it in the SQL to a type the plan reads"),
            Map.entry("union_value(n := 1) as Float", "REFUSED NotImplementedException: DuckDB's UNION cell is not"
                    + " read: cast it in the SQL to a type the plan reads"),
            Map.entry("1::VARIANT as text", NOT_READ.formatted("VARIANT")),
            Map.entry("1::VARIANT as Integer", NOT_READ.formatted("VARIANT")),
            Map.entry("1::VARIANT as Float", NOT_READ.formatted("VARIANT")),
            Map.entry("'POINT(0 0)'::GEOMETRY as text", NOT_READ.formatted("GEOMETRY")),
            Map.entry("'POINT(0 0)'::GEOMETRY as Integer", NOT_READ.formatted("GEOMETRY")),
            Map.entry("'POINT(0 0)'::GEOMETRY as Float", NOT_READ.formatted("GEOMETRY")));

    /**
     * THE PRODUCT'S READ ANSWERS WHAT DUCKDB'S JDBC DRIVER'S READ ANSWERED (the serving path's phase 6, 2026-12-15:
     * DuckDB's sessions are its C library's, read by {@code DuckDbDecode}; the audit of PR #316, M5, asked for this
     * test). Every kind of column DuckDB answers ({@link #KINDS}), declared each way a plan declares one
     * ({@link #declared}), is read through DuckDB's JDBC driver ({@code JdbcDecode}) and through the product's
     * session: the same cell of the same Java class, or the same refusal in the same words, but where
     * {@link #DIFFERENCES} names what the product's read answers instead.
     */
    @Test
    void theSessionsReadAnswersEveryCellAsTheDriversReadDoes() throws Exception {
        java.util.Set<String> differing = new java.util.TreeSet<>();
        List<String> unnamed = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:");
                Sessions.Session s = com.legend.testbackend.TestBackends.of(DUCKDB).openSession()) {
            for (Kind k : KINDS) {
                String sql = "SELECT " + k.sql() + " AS v";
                for (int way = 0; way < WAYS.length; way++) {
                    List<ExecutionPlan.Column> columns = declared(k, way);
                    String driver = answered(() -> JdbcDecodeCases.rows(c, DUCKDB, sql, columns));
                    String session = answered(() -> JdbcDecodeCases.rows(s, DUCKDB, sql, columns));
                    String row = k.sql() + " " + WAYS[way];
                    String named = DIFFERENCES.get(row);
                    if (named == null) {
                        // every one is read before any fails, so a failure shows them all
                        if (!driver.equals(session)) {
                            unnamed.add(row + ": the driver's read answers <" + driver + ">, the session's <" + session
                                    + ">");
                        }
                    } else {
                        assertEquals(named, session, row);
                        assertTrue(!driver.equals(session), row + " is named a difference, and the two reads agree: "
                                + driver);
                        differing.add(row);
                    }
                }
            }
        }
        assertEquals(List.of(), unnamed, "the two reads differ where no row of DIFFERENCES names it");
        assertEquals(new java.util.TreeSet<>(DIFFERENCES.keySet()), differing, "every named difference was read");
    }

    /** Many rows of every plain kind, their nulls among them, in batches of three rows (a read that crosses each of
     *  DuckDB's chunks in the middle): the product's read answers each row as the driver's read does. And a blob
     *  under a text slot is DuckDB's own text of it, for every byte there is. */
    @Test
    void theSessionsReadAnswersManyRowsAsTheDriversReadDoes() throws Exception {
        String many = "SELECT CASE WHEN i % 5 = 0 THEN NULL ELSE i END AS a, (i * 1.5)::DOUBLE AS f,"
                + " CASE WHEN i % 7 = 0 THEN NULL ELSE 'n' || i END AS s, i % 2 = 0 AS b,"
                + " DATE '2024-01-01' + (i % 400)::INTEGER AS d, TIMESTAMP '1969-12-31 00:00:00' + INTERVAL (i) SECOND AS ts,"
                + " (i / 7)::DECIMAL(18,3) AS n, (i * 1000000007)::HUGEINT AS h, [i, NULL]::BIGINT[] AS l"
                + " FROM range(5000) t(i) ORDER BY i";
        List<ExecutionPlan.Column> columns = List.of(JdbcDecodeCases.opt("a", "Integer", "BIGINT"),
                JdbcDecodeCases.col("f", "Float", "DOUBLE"), JdbcDecodeCases.opt("s", "String", "VARCHAR"),
                JdbcDecodeCases.col("b", "Boolean", "BOOLEAN"), JdbcDecodeCases.col("d", "StrictDate", "DATE"),
                JdbcDecodeCases.col("ts", "DateTime", "TIMESTAMP"), JdbcDecodeCases.col("n", "Decimal", "DECIMAL(18,3)"),
                JdbcDecodeCases.col("h", "Integer", "HUGEINT"), JdbcDecodeCases.many("l", "Integer", "ARRAY<BIGINT>"));
        String bytes = "SELECT unhex(lpad(hex(i), 2, '0')) AS v FROM range(256) t(i) ORDER BY i";
        List<ExecutionPlan.Column> text = List.of(JdbcDecodeCases.col("v", "String", "VARCHAR"));
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:");
                Sessions.Session s = com.legend.testbackend.TestBackends.of(DUCKDB).openSession()) {
            List<List<Object>> driver = JdbcDecodeCases.rows(c, DUCKDB, many, columns);
            assertEquals(5000, driver.size());
            assertEquals(driver, JdbcDecodeCases.rows(s, DUCKDB, many, columns));
            List<List<Object>> blobs = JdbcDecodeCases.rows(c, DUCKDB, bytes, text);
            assertEquals(256, blobs.size());
            assertEquals("\\x00", blobs.get(0).get(0));
            assertEquals("a", blobs.get('a').get(0));
            assertEquals(blobs, JdbcDecodeCases.rows(s, DUCKDB, bytes, text));
        }
    }
}
