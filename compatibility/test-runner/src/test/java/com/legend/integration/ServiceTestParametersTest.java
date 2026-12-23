// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.Compiler;
import com.legend.compat.ServiceTestRunner;
import com.legend.model.ServiceDefinition;
import com.legend.testing.LaneFloor;
import com.legend.testing.Own;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A service whose query takes parameters is tested with each bound to the test's value: the query's body runs, never
 *  the lambda as a value. A parameter that may be empty and is given no value is empty; a required one given none is
 *  the model's compile error; a value for no parameter of the query is not read. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class ServiceTestParametersTest {

    private static final String OPTIONAL = "{p: String[0..1]|local::P.all()"
            + "->filter(x|$p->isEmpty() || $x.name->in($p))->project(~[name: x | $x.name])}";
    private static final String MANY = "{ns: Integer[*]|local::P.all()"
            + "->filter(x|$ns->isEmpty() || $x.id->in($ns))->project(~[name: x | $x.name])}";
    private static final String REQUIRED = "{n: Integer[1]|local::P.all()"
            + "->filter(x|$x.id >= $n)->project(~[name: x | $x.name])}";

    private static String model(String query, String parameters, String expected) {
        return """
                ###Pure
                Class local::P { id: Integer[1]; name: String[1]; }
                ###Relational
                Database local::DB ( Table T (ID INTEGER PRIMARY KEY, NAME VARCHAR(32)) )
                ###Mapping
                Mapping local::M ( *local::P: Relational { ~mainTable [local::DB] T
                    id: [local::DB] T.ID, name: [local::DB] T.NAME } )
                ###Connection
                RelationalDatabaseConnection local::Conn
                { type: DuckDB; specification: DuckDB { }; auth: Test; }
                ###Runtime
                Runtime local::RT
                { mappings: [ local::M ]; connections: [ local::DB: [ c1: local::Conn ] ]; }
                ###Service
                Service local::S
                {
                  pattern: '/s';
                  documentation: '';
                  execution: Single
                  {
                    query: %s;
                    mapping: local::M;
                    runtime: local::RT;
                  }
                  testSuites:
                  [
                    suite:
                    {
                      data:
                      [
                        connections:
                        [
                          c1:
                            Relational
                            #{
                              default.T:
                                'ID,NAME\\n1,a\\n2,b\\n';
                            }#
                        ]
                      ]
                      tests:
                      [
                        reads:
                        {
                          %s
                          serializationFormat: PURE_TDSOBJECT;
                          asserts:
                          [
                            rows:
                              EqualToJson
                              #{
                                expected:
                                  ExternalFormat
                                  #{
                                    contentType: 'application/json';
                                    data: '%s';
                                  }#;
                              }#
                          ]
                        }
                      ]
                    }
                  ]
                }
                """.formatted(query, parameters, expected);
    }

    private static ServiceTestRunner.Result run(String query, String parameters, String expected) {
        String model = model(query, parameters, expected);
        var ctx = Compiler.compileModel(model);
        ServiceDefinition svc = Own.model(model).elements().stream()
                .filter(e -> e instanceof ServiceDefinition)
                .map(e -> (ServiceDefinition) e).findFirst().orElseThrow();
        try (ServiceTestRunner runner = new ServiceTestRunner(ctx, () -> ServiceSessions.of(LaneFloor.backend()),
                ServiceTestRunner.Sessions.FRESH_PER_TEST, LaneFloor.backend().type())) {
            List<ServiceTestRunner.Result> results = runner.run(svc);
            assertEquals(1, results.size(), results.toString());
            return results.get(0);
        }
    }

    @Test
    void aValueGivenIsBound() {
        ServiceTestRunner.Result r = run(REQUIRED, "parameters: [ n = 2 ]", "[{\"name\":\"b\"}]");
        assertEquals(ServiceTestRunner.Status.PASS, r.status(), r.reason());
    }

    @Test
    void anOptionalParameterGivenAValueFilters() {
        ServiceTestRunner.Result r = run(OPTIONAL, "parameters: [ p = 'a' ]", "[{\"name\":\"a\"}]");
        assertEquals(ServiceTestRunner.Status.PASS, r.status(), r.reason());
    }

    @Test
    void anOptionalParameterGivenNoValueIsEmpty() {
        ServiceTestRunner.Result r = run(OPTIONAL, "", "[{\"name\":\"a\"},{\"name\":\"b\"}]");
        assertEquals(ServiceTestRunner.Status.PASS, r.status(), r.reason());
    }

    @Test
    void aListParameterGivenValuesFilters() {
        ServiceTestRunner.Result r = run(MANY, "parameters: [ ns = [2, 3] ]", "[{\"name\":\"b\"}]");
        assertEquals(ServiceTestRunner.Status.PASS, r.status(), r.reason());
    }

    @Test
    void aListParameterGivenNoValueIsEmpty() {
        ServiceTestRunner.Result r = run(MANY, "", "[{\"name\":\"a\"},{\"name\":\"b\"}]");
        assertEquals(ServiceTestRunner.Status.PASS, r.status(), r.reason());
    }

    @Test
    void aRequiredParameterGivenNoValueIsTheModelsCompileError() {
        com.legend.error.ModelException e = assertThrows(com.legend.error.ModelException.class,
                () -> run(REQUIRED, "", "[]"));
        assertTrue(e.getMessage().contains("Parameter value required for parameter: 'n'"), e.getMessage());
    }

    @Test
    void aValueForNoParameterOfTheQueryIsNotRead() {
        ServiceTestRunner.Result r = run(REQUIRED, "parameters: [ n = 2, other = 'unread' ]", "[{\"name\":\"b\"}]");
        assertEquals(ServiceTestRunner.Status.PASS, r.status(), r.reason());
    }
}
