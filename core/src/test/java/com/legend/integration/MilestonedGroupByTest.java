package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.Lean;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A {@code ~groupBy} set over a milestoned table: a date selects the versions, and those are grouped. The answers are
 *  legend-engine 4.145.0's. */
class MilestonedGroupByTest extends AbstractDatabaseTest {

    private static final String MODEL = """
            ###Pure
            Class <<temporal.businesstemporal>> t::T { k: String[0..1]; total: Integer[0..1]; }
            ###Relational
            Database t::DB ( Table T ( milestoning( business(BUS_FROM = FROM_Z, BUS_THRU = THRU_Z) ) ID INTEGER PRIMARY KEY, K VARCHAR(5), V INTEGER, FROM_Z DATE, THRU_Z DATE) )
            ###Mapping
            Mapping t::M
            (
              *t::T: Relational { ~groupBy([t::DB]T.K) ~mainTable [t::DB]T k: [t::DB]T.K, total: sum([t::DB]T.V) }
            )
            ###Connection
            RelationalDatabaseConnection t::C { store: t::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ c: t::C ] ]; }
            """;

    @BeforeEach
    void setUp() {
        connection = backend().openSession();
        try (Fixture f = Fixture.on(connection)) {
            f.seed(com.legend.Compiler.parseModel(MODEL).elements(), Map.of(
                    "T", List.of(
                            List.of("1", "x", "1", "2024-01-01", "2024-02-01"),
                            List.of("2", "x", "2", "2024-01-01", "9999-12-31"),
                            List.of("3", "x", "4", "2024-02-01", "9999-12-31"),
                            List.of("4", "y", "8", "2024-03-01", "9999-12-31"))));
        }
    }

    @AfterEach
    void tearDown() {
        if (connection != null && !Sessions.closed(connection)) {
            connection.close();
        }
    }

    /** The rows {@code query} answers, in no order. */
    private String rows(String query) {
        return Lean.run(MODEL, query, "t::RT", connection).rows().stream().map(String::valueOf).sorted().toList()
                .toString();
    }

    @Test
    void theVersionsOfTheDateAreGrouped() {
        assertEquals("[[x, 3]]",
                rows("t::T.all(%2024-01-15)->project(~[k: x|$x.k, t: x|$x.total])"));
        assertEquals("[[x, 6], [y, 8]]",
                rows("t::T.all(%2024-03-15)->project(~[k: x|$x.k, t: x|$x.total])"));
    }

    @Test
    void filtered() {
        assertEquals("[[y, 8]]",
                rows("t::T.all(%2024-03-15)->filter(x|$x.total > 6)->project(~[k: x|$x.k, t: x|$x.total])"));
    }
}
