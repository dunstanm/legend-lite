// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.spec.edition.Edition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * THE COMPILE CHECK'S ONE GATE ({@code SpecCompiler.counts}; the ruling {@code docs/decisions/check-what-is-asked.md}):
 * every failure the check meets, a rule's (a service's or a mapping's test, a data element, ...) as a function body's,
 * is a compile error only where the edition counts it: a gap of lite's never, a kind raised at run only in lite's
 * edition. An edge's test: the two upstream editions are installed with the edge.
 */
class CompileCheckGateByEditionTest {

    private static final List<Edition> EVERY = List.of(Edition.LITE, Edition.PURE, Edition.ENGINE);

    /** A service test's parameter written as bytes (legend-engine's testBindingServices writes {@code toBytes}). */
    private static final String BYTES_PARAMETER = """
            ###Service
            Service t::S
            {
              pattern: '/s';
              documentation: '';
              autoActivateUpdates: false;
              execution: Single
              {
                query: data: Byte[*]|$data->size();
              }
              testSuites:
              [
                testSuite1:
                {
                  tests:
                  [
                    test1:
                    {
                      parameters:
                      [
                        data = toBytes('abc')
                      ]
                      asserts:
                      [
                        assert1:
                          EqualToJson
                          #{
                            expected:
                              ExternalFormat
                              #{
                                contentType: 'application/json';
                                data: '3';
                              }#;
                          }#
                      ]
                    }
                  ]
                }
              ]
            }
            """;

    /** A mapping test's query naming, by a string, a column its legacy TDS lacks. */
    private static final String MAPPING_TEST = """
            ###Pure
            Class t::A { name: String[1]; }
            Class t::S { name: String[1]; }
            ###Mapping
            Mapping t::M
            (
              *t::A: Pure
              {
                ~src t::S
                name: $src.name
              }
              MappingTests
              [
                test1
                (
                  query: |t::A.all()->project([col(x|$x.name, 'n')])->restrict(['zz']);
                  data: [ <Object, JSON, t::S, '{"name":"a"}'> ];
                  assert: '[]';
                )
              ]
            )
            """;

    @Test
    @DisplayName("a service test's bytes are Byte[*], and the check compiles the service on every edition")
    void aServiceTestsBytesAreBytes() {
        // until the round's fix: the query typer refused the bytes as a gap, and the gap escaped the compile check
        for (Edition edition : EVERY) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(BYTES_PARAMETER, edition), edition.toString());
        }
    }

    @Test
    @DisplayName("a mapping test's legacy TDS column is raised at run on the upstream editions, at compile on lite's")
    void aMappingTestsLegacyColumnIsRaisedAtRunUpstream() {
        // the same expression in a function compiles on the upstream editions (LegacyTdsByEditionTest); a rule's
        // refusal passes the same gate as a function body's
        for (Edition edition : List.of(Edition.ENGINE, Edition.PURE)) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(MAPPING_TEST, edition), edition.toString());
        }
        List<String> lite = MappingCheckedAsPureTest.compileRoute(MAPPING_TEST, Edition.LITE);
        assertEquals(1, lite.size(), lite.toString());
        assertTrue(lite.get(0).contains("unknown column 'zz'"), lite.toString());
    }
}
