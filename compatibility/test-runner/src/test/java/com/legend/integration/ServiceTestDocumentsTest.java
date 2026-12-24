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

/** A test's JSON document takes the place of the one its runtime's model connection holds, whether the runtime names the
 *  connection or writes it in place; a mapping's test and a function's name the document's class themselves. The verdicts
 *  are legend-engine's. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class ServiceTestDocumentsTest {

    private static final String MODEL = """
            ###Pure
            Class js::In { first: String[1]; last: String[1]; age: Integer[0..1]; }
            Class js::Out { name: String[1]; age: Integer[0..1]; }
            function js::outs(): String[1]
            { js::Out.all()->graphFetch(#{ js::Out { name, age } }#)->serialize(#{ js::Out { name, age } }#)->from(js::M, js::Named) }
            { s ( ModelStore: ModelStore #{ js::In: ExternalFormat #{ contentType: 'application/json'; data: '[{"first":"Ann","last":"Lee","age":3},{"first":"Bob","last":"Ray"}]'; }# }#; two | outs() => (JSON) '[{"name":"Ann Lee","age":3},{"name":"Bob Ray","age":null}]'; ) }
            ###Data
            Data js::Doc { ExternalFormat #{ contentType: 'application/json'; data: '{"first":"Cy","last":"Dow","age":5}'; }# }
            ###Mapping
            Mapping js::M
            (
              *js::Out: Pure { ~src js::In name: $src.first + ' ' + $src.last, age: $src.age }
              testSuites:
              [
                s:
                {
                  function: |js::Out.all()->graphFetch(#{ js::Out { name, age } }#)->serialize(#{ js::Out { name, age } }#);
                  tests:
                  [
                    two: { data: [ ModelStore: ModelStore #{ js::In: ExternalFormat #{ contentType: 'application/json'; data: '[{"first":"Ann","last":"Lee","age":3},{"first":"Bob","last":"Ray"}]'; }# }# ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"name":"Ann Lee","age":3},{"name":"Bob Ray","age":null}]'; }#; }# ]; },
                    one: { data: [ ModelStore: ModelStore #{ js::In: ExternalFormat #{ contentType: 'application/json'; data: '{"first":"Cy","last":"Dow","age":5}'; }# }# ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '{"name":"Cy Dow","age":5}'; }#; }# ]; },
                    referred: { data: [ ModelStore: ModelStore #{ js::In: Reference #{ js::Doc }# }# ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '{"name":"Cy Dow","age":5}'; }#; }# ]; },
                    none: { data: [ ModelStore: ModelStore #{ js::In: ExternalFormat #{ contentType: 'application/json'; data: '[]'; }# }# ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[]'; }#; }# ]; },
                    wrong: { data: [ ModelStore: ModelStore #{ js::In: ExternalFormat #{ contentType: 'application/json'; data: '{"first":"Cy","last":"Dow","age":5}'; }# }# ]; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"name":"Ann Lee","age":3},{"name":"Bob Ray","age":null}]'; }#; }# ]; }
                  ];
                }
              ]
            )
            ###Connection
            JsonModelConnection js::C { class: js::In; url: 'data:application/json,{"first":"Not","last":"This"}'; }
            ###Runtime
            Runtime js::Named { mappings: [ js::M ]; connections: [ ModelStore: [ json: js::C ] ]; }
            Runtime js::InPlace { mappings: [ js::M ]; connections: [ ModelStore: [ json: #{ JsonModelConnection { class: js::In; url: 'data:application/json,{"first":"Nor","last":"This"}'; } }# ] ]; }
            ###Service
            Service js::ByName
            {
              pattern: '/ByName'; documentation: '';
              execution: Single { query: |js::Out.all()->graphFetch(#{ js::Out { name, age } }#)->serialize(#{ js::Out { name, age } }#); mapping: js::M; runtime: js::Named; }
              testSuites: [ s: { data: [ connections: [ json: ExternalFormat #{ contentType: 'application/json'; data: '[{"first":"Ann","last":"Lee","age":3},{"first":"Bob","last":"Ray"}]'; }# ] ]
                tests: [ t: { serializationFormat: PURE; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"name":"Ann Lee","age":3},{"name":"Bob Ray","age":null}]'; }#; }# ] } ] } ]
            }
            Service js::Within
            {
              pattern: '/Within'; documentation: '';
              execution: Single { query: |js::Out.all()->graphFetch(#{ js::Out { name, age } }#)->serialize(#{ js::Out { name, age } }#); mapping: js::M; runtime: js::InPlace; }
              testSuites: [ s: { data: [ connections: [ json: ExternalFormat #{ contentType: 'application/json'; data: '[{"first":"Ann","last":"Lee","age":3},{"first":"Bob","last":"Ray"}]'; }# ] ]
                tests: [ t: { serializationFormat: PURE; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[{"name":"Ann Lee","age":3},{"name":"Bob Ray","age":null}]'; }#; }# ] } ] } ]
            }
            Service js::Referred
            {
              pattern: '/Referred'; documentation: '';
              execution: Single { query: |js::Out.all()->graphFetch(#{ js::Out { name, age } }#)->serialize(#{ js::Out { name, age } }#); mapping: js::M; runtime: js::Named; }
              testSuites: [ s: { data: [ connections: [ json: Reference #{ js::Doc }# ] ]
                tests: [ t: { serializationFormat: PURE; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '{"name":"Cy Dow","age":5}'; }#; }# ] } ] } ]
            }
            """;

    @Test
    void theTestsDocumentIsRead() {
        for (ServiceTestRunner.Sessions sessions : ServiceTestRunner.Sessions.values()) {
            try (ServiceTestRunner runner = new ServiceTestRunner(Compiler.compileModel(MODEL),
                    () -> ServiceSessions.of(LaneFloor.backend()), sessions, LaneFloor.backend().type())) {
                assertEquals(List.of("js::outs.two: refused by name: the suite gives the model store a document, and the function"
                                + " reads its runtime js::Named's own",
                        "js::M.two", "js::M.one", "js::M.referred", "js::M.none",
                        "js::M.wrong: a: $ expected array [{name=Ann Lee, age=3}, {name=Bob Ray, age=null}], got object"
                                + " {name=Cy Dow, age=5}",
                        "js::ByName.t", "js::Within.t", "js::Referred.t"),
                        Own.model(MODEL).elements().stream().flatMap(e -> runner.run(e).stream())
                                .map(r -> r.testable() + "." + r.testId() + (r.pass() ? "" : ": " + r.reason()))
                                .toList());
            }
        }
    }
}
