// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What a model-to-model transform reads of a JSON source as its source's own query reads it. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class ModelToModelOverJsonTest {
    private static final String NAMED = """
            ###Pure
            Enum t::Colour { ROUGE, VERT }
            Enum t::Day { FRIDAY }
            Class t::Src { f: Float[1]; c: t::Colour[1]; }
            Class t::Name { name: String[1]; }
            ###Mapping
            Mapping t::M ( t::Name: Pure { ~src t::Src name: $src.c.name } )
            Mapping t::On ( t::Name: Pure { ~src t::Src name: $src.c.name + ' on ' + t::Day.FRIDAY.name } )
            ###Runtime
            Runtime t::R { mappings: [t::M]; connections: [ ModelStore: [ j: #{ JsonModelConnection { class: t::Src;
              url: 'data:application/json,[{"f": 2.5, "c":"ROUGE"}]'; } }# ] ]; }
            Runtime t::ROn { mappings: [t::On]; connections: [ ModelStore: [ j: #{ JsonModelConnection { class: t::Src;
              url: 'data:application/json,[{"f": 2.5, "c":"ROUGE"}]'; } }# ] ]; }
            """;
    private static final String DATED = """
            ###Pure
            Class <<temporal.businesstemporal>> t::T { vehicleName: String[1]; personName: String[1]; }
            Class t::S { name: String[1]; vehicleName: String[1]; }
            ###Mapping
            Mapping t::M ( *t::T: Pure { ~src t::S vehicleName: $src.vehicleName, personName: $src.name } )
            ###Runtime
            Runtime t::R { mappings: [t::M]; connections: [ ModelStore: [ j: #{ JsonModelConnection { class: t::S;
              url: 'data:application/json,[{"name" : "Ram", "vehicleName": "B"}]'; } }# ] ]; }
            """;

    private static String rows(String model, String query, String runtime) {
        try (Sessions.Session session = LaneFloor.backend().openSession()) {
            return Lean.run(model, query, runtime, session).rows().toString();
        }
    }

    @Test
    void anEnumerationValuesNameIsReadOfTheValue() {
        String fetch = "t::Name.all()->graphFetch(#{t::Name{name}}#)->serialize(#{t::Name{name}}#)";
        assertEquals("[[{\"name\":\"ROUGE\"}]]", rows(NAMED, fetch, "t::R"));
        assertEquals("[[{\"name\":\"ROUGE on FRIDAY\"}]]", rows(NAMED, fetch, "t::ROn"));
        assertEquals("[[ROUGE]]", rows(NAMED, "t::Name.all()->project(~[n: x|$x.name])", "t::R"));
        // the source's own query reads it the same
        assertEquals("[[ROUGE]]", rows(NAMED, "t::Src.all()->project(~[n: x|$x.c.name])", "t::R"));
    }

    /** A source that keeps no dates has the one version, whatever date its class is read at. */
    @Test
    void aDatedClassOverASourceWithNoDatesIsReadAtAnyDate() {
        assertEquals("[[{\"vehicleName\":\"B\",\"personName\":\"Ram\"}]]", rows(DATED,
                "t::T.all(%2020-10-15)->graphFetch(#{t::T{vehicleName, personName}}#)"
                        + "->serialize(#{t::T{vehicleName, personName}}#)", "t::R"));
    }
}
