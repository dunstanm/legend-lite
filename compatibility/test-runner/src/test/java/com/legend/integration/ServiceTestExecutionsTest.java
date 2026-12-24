// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.legend.Compiler;
import com.legend.compat.ServiceTestRunner;
import com.legend.testing.LaneFloor;
import com.legend.testing.Own;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A service's test runs over the mapping its execution names, whichever others the runtime lists; a service of several
 *  executions by key, over each its test names, or every one where it names none. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class ServiceTestExecutionsTest {

    private static final String MODEL = """
            ###Pure
            Class ex::P { name: String[0..1]; }
            ###Relational
            Database ex::DB ( Table T (ID INTEGER PRIMARY KEY, NAME VARCHAR(32)) )
            ###Mapping
            Mapping ex::Plain ( *ex::P: Relational { ~mainTable [ex::DB] T name: [ex::DB] T.NAME } )
            Mapping ex::Upper ( *ex::P: Relational { ~mainTable [ex::DB] T name: toUpper([ex::DB] T.NAME) } )
            ###Connection
            RelationalDatabaseConnection ex::D { store: ex::DB; type: H2; specification: LocalH2 {}; auth: DefaultH2; }
            RelationalDatabaseConnection ex::C { store: ex::DB; type: H2; specification: LocalH2 {}; auth: DefaultH2; }
            ###Runtime
            Runtime ex::Both { mappings: [ ex::Plain, ex::Upper ]; connections: [ ex::DB: [ c: ex::C ] ]; }
            Runtime ex::Other { mappings: [ ex::Plain ]; connections: [ ex::DB: [ d: ex::D ] ]; }
            Runtime ex::Own { mappings: [ ex::Upper ]; connections: [ ex::DB: [ c: ex::C ] ]; }
            ###Service
            Service ex::Named
            {
              pattern: '/named'; documentation: '';
              execution: Single { query: |ex::P.all()->project(~[n: x|$x.name])->sort(~n->ascending()); mapping: ex::Upper; runtime: ex::Both; }
              testSuites: [ s: { data: [ connections: [ c: Relational #{ default.T: 'ID,NAME\\n1,Ann\\n2,Bob\\n'; }# ] ] tests: [ t: { serializationFormat: PURE_TDSOBJECT; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"ANN"},{"n":"BOB"}]'; }#; }# ] } ] } ]
            }
            Service ex::Keyed
            {
              pattern: '/keyed'; documentation: '';
              execution: Multi
              {
                query: |ex::P.all()->project(~[n: x|$x.name])->sort(~n->ascending());
                key: 'env';
                executions['plain']: { mapping: ex::Plain; runtime: ex::Both; }
                executions['upper']: { mapping: ex::Upper; runtime: ex::Own; }
              }
              testSuites: [ s: { data: [ connections: [ c: Relational #{ default.T: 'ID,NAME\\n1,Ann\\n2,Bob\\n'; }# ] ] tests: [
                plain: { serializationFormat: PURE_TDSOBJECT; keys: [ 'plain' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"Ann"},{"n":"Bob"}]'; }#; }# ] },
                upper: { serializationFormat: PURE_TDSOBJECT; keys: [ 'upper' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"ANN"},{"n":"BOB"}]'; }#; }# ] },
                wrong: { serializationFormat: PURE_TDSOBJECT; keys: [ 'upper' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"Ann"},{"n":"Bob"}]'; }#; }# ] },
                both: { serializationFormat: PURE_TDSOBJECT; keys: [ 'plain', 'upper' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"Ann"},{"n":"Bob"}]'; }#; }# ] },
                every: { serializationFormat: PURE_TDSOBJECT; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"ANN"},{"n":"BOB"}]'; }#; }# ] },
                none: { serializationFormat: PURE_TDSOBJECT; keys: [ 'other' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"Ann"},{"n":"Bob"}]'; }#; }# ] } ] } ]
            }
            Service ex::Places
            {
              pattern: '/places'; documentation: '';
              execution: Multi
              {
                query: |ex::P.all()->project(~[n: x|$x.name])->sort(~n->ascending());
                key: 'env';
                executions['one']: { mapping: ex::Plain; runtime: ex::Both; }
                executions['two']: { mapping: ex::Plain; runtime: ex::Other; }
              }
              testSuites:
              [
                s: { data: [ connections: [ c: Relational #{ default.T: 'ID,NAME\\n1,Ann\\n2,Bob\\n'; }#,
                    d: Relational #{ default.T: 'ID,NAME\\n1,Cy\\n'; }# ] ] tests: [
                  one: { serializationFormat: PURE_TDSOBJECT; keys: [ 'one' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"Ann"},{"n":"Bob"}]'; }#; }# ] },
                  two: { serializationFormat: PURE_TDSOBJECT; keys: [ 'two' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"Cy"}]'; }#; }# ] } ] },
                unknown: { data: [ connections: [ e: Relational #{ default.T: 'ID,NAME\\n1,Cy\\n'; }# ] ] tests: [ lost: { serializationFormat: PURE_TDSOBJECT; keys: [ 'one' ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"n":"Ann"},{"n":"Bob"}]'; }#; }# ] } ] }
              ]
            }
            """;

    @Test
    void aTestRunsEachExecutionItIsOf() {
        List<String> verdicts;
        try (ServiceTestRunner runner = new ServiceTestRunner(Compiler.compileModel(MODEL),
                () -> ServiceSessions.of(LaneFloor.backend()), ServiceTestRunner.Sessions.SHARED,
                LaneFloor.backend().type())) {
            verdicts = Own.model(MODEL).elements().stream().flatMap(e -> runner.run(e).stream())
                    .map(r -> r.testable() + "." + r.testId() + (r.pass() ? "" : ": " + r.reason())).toList();
        }
        assertEquals(List.of("ex::Named.t", "ex::Keyed.plain", "ex::Keyed.upper",
                "ex::Keyed.wrong: key 'upper': " + noRow("Ann"), "ex::Keyed.both: key 'upper': " + noRow("Ann"),
                "ex::Keyed.every: key 'plain': " + noRow("ANN"),
                "ex::Keyed.none: refused by name: the test's keys [other] name none of the service's executions",
                "ex::Places.one", "ex::Places.two",
                "ex::Places.lost: refused by name: the suite gives data to none of the connections of runtime"
                        + " 'ex::Both'"),
                verdicts);
    }

    private static String noRow(String name) {
        return "a: $[0] expected {n=" + name + "} has no equal element in the actual array (no actual element shares its"
                + " first field)";
    }
}
