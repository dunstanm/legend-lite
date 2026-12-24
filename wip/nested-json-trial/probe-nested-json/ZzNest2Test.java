package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import org.junit.jupiter.api.Test;

class ZzNest2Test {
    static final String MODEL = String.join("\n", """
###Pure
Class demo::Person { who: String[1]; }
Class demo::Firm { code: String[1]; name: String[1]; staff: demo::Person[*]; }
Class demo::Src { k: String[1]; firms: demo::Firm[*]; main: demo::Firm[0..1]; }
Class demo::TPerson { who: String[1]; }
Class demo::TFirm { name: String[1]; headcount: Integer[0..1]; staff: demo::TPerson[*]; }
Class demo::Tgt { k: String[1]; n: Integer[0..1]; mainName: String[0..1]; names: String[*]; firms: demo::TFirm[*]; main: demo::TFirm[0..1]; }
Class demo::TopFirm { name: String[1]; }
Class demo::Top { k: String[1]; firms: demo::TopFirm[*]; }
""",
"""
###Mapping
Mapping demo::M_one ( demo::Tgt: Pure { ~src demo::Src k: $src.k, main: $src.main }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_many ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_deep ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name, staff: $src.staff }
 demo::TPerson: Pure { ~src demo::Person who: $src.who } )
Mapping demo::M_calc ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.code + '-' + $src.name } )
Mapping demo::M_kept ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms->filter(f|$f.name != 'G') }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_childFilter ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm ~filter $src.name != 'G' name: $src.name } )
Mapping demo::M_rootFilter ( demo::Tgt: Pure { ~src demo::Src ~filter $src.main.name == 'M' k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_count ( demo::Tgt: Pure { ~src demo::Src k: $src.k, n: $src.firms->size(), firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name, headcount: $src.staff->size() } )
Mapping demo::M_flat ( demo::Tgt: Pure { ~src demo::Src k: $src.k, mainName: $src.main.name, names: $src.firms.name }
  )
Mapping demo::M_nullOne ( demo::Tgt: Pure { ~src demo::Src k: $src.k, main: $src.main }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_sameRecords ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_sameElements ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_absentList ( demo::Tgt: Pure { ~src demo::Src k: $src.k, n: $src.firms->size(), names: $src.firms.name }
  )
Mapping demo::M_firstOf ( demo::Tgt: Pure { ~src demo::Src k: $src.k, main: $src.firms->first() }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_mainStaff ( demo::Tgt: Pure { ~src demo::Src k: $src.k, names: $src.main.staff.who }
  )
Mapping demo::M_deepNames ( demo::Tgt: Pure { ~src demo::Src k: $src.k, names: $src.firms.staff.who }
  )
Mapping demo::M_existsIn ( demo::Tgt: Pure { ~src demo::Src ~filter $src.firms->exists(f|$f.name == 'G') k: $src.k }
  )
Mapping demo::M_deepExists ( demo::Tgt: Pure { ~src demo::Src ~filter $src.firms.staff->exists(p|$p.who == 'w2') k: $src.k }
  )
Mapping demo::M_emptyMain ( demo::Tgt: Pure { ~src demo::Src ~filter $src.main->isEmpty() k: $src.k }
  )
Mapping demo::M_sorted ( demo::Tgt: Pure { ~src demo::Src k: $src.k, names: $src.firms->sortBy(f|$f.name)->reverse().name }
  )
Mapping demo::M_joined ( demo::Tgt: Pure { ~src demo::Src k: $src.k, mainName: $src.firms.name->joinStrings('+') }
  )
Mapping demo::M_chainLow ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }
 demo::TFirm: Pure { ~src demo::Firm name: $src.name } )
Mapping demo::M_chain ( include demo::M_chainLow demo::Top: Pure { ~src demo::Tgt k: $src.k + '!', firms: $src.firms }
 demo::TopFirm: Pure { ~src demo::TFirm name: $src.name + '?' } )
""",
"""
###Runtime
Runtime demo::R_one { mappings: [ demo::M_one ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_many { mappings: [ demo::M_many ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_deep { mappings: [ demo::M_deep ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_calc { mappings: [ demo::M_calc ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_kept { mappings: [ demo::M_kept ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_childFilter { mappings: [ demo::M_childFilter ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_rootFilter { mappings: [ demo::M_rootFilter ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_count { mappings: [ demo::M_count ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_flat { mappings: [ demo::M_flat ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_nullOne { mappings: [ demo::M_nullOne ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":null,"firms":[{"code":"c1","name":"F","staff":[]}]},{"k":"b","firms":[]},{"k":"c","firms":[{"code":"c1","name":"F","staff":[]}]},{"k":"c","firms":[{"code":"c1","name":"F","staff":[]}]}]'; } }# ] ]; }
Runtime demo::R_sameRecords { mappings: [ demo::M_sameRecords ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":null,"firms":[{"code":"c1","name":"F","staff":[]}]},{"k":"b","firms":[]},{"k":"c","firms":[{"code":"c1","name":"F","staff":[]}]},{"k":"c","firms":[{"code":"c1","name":"F","staff":[]}]}]'; } }# ] ]; }
Runtime demo::R_sameElements { mappings: [ demo::M_sameElements ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","firms":[{"code":"c1","name":"F","staff":[]},{"code":"c1","name":"F","staff":[]}]},{"k":"b"}]'; } }# ] ]; }
Runtime demo::R_absentList { mappings: [ demo::M_absentList ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","firms":[{"code":"c1","name":"F","staff":[]},{"code":"c1","name":"F","staff":[]}]},{"k":"b"}]'; } }# ] ]; }
Runtime demo::R_firstOf { mappings: [ demo::M_firstOf ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_mainStaff { mappings: [ demo::M_mainStaff ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_deepNames { mappings: [ demo::M_deepNames ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_existsIn { mappings: [ demo::M_existsIn ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_deepExists { mappings: [ demo::M_deepExists ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_emptyMain { mappings: [ demo::M_emptyMain ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_sorted { mappings: [ demo::M_sorted ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_joined { mappings: [ demo::M_joined ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
Runtime demo::R_chain { mappings: [ demo::M_chain ]; connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ chain: #{ ModelChainConnection { mappings: [ demo::M_chainLow ]; } }#, json: #{ JsonModelConnection { class: demo::Src; url: 'data:application/json,[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]'; } }# ] ]; }
""",
"""
###Relational
Database store::TestDb ()
""",
"""
###Connection
RelationalDatabaseConnection store::TestConnection { type: DuckDB; specification: DuckDB { }; auth: Test; }
""");
    static final String[][] QS = { {"one", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, main{name}}}#)->serialize(#{demo::Tgt{k, main{name}}}#)"}, {"many", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name}}}#)->serialize(#{demo::Tgt{k, firms{name}}}#)"}, {"deep", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name, staff{who}}}}#)->serialize(#{demo::Tgt{k, firms{name, staff{who}}}}#)"}, {"calc", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name}}}#)->serialize(#{demo::Tgt{k, firms{name}}}#)"}, {"kept", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name}}}#)->serialize(#{demo::Tgt{k, firms{name}}}#)"}, {"childFilter", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name}}}#)->serialize(#{demo::Tgt{k, firms{name}}}#)"}, {"rootFilter", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name}}}#)->serialize(#{demo::Tgt{k, firms{name}}}#)"}, {"count", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, n, firms{name, headcount}}}#)->serialize(#{demo::Tgt{k, n, firms{name, headcount}}}#)"}, {"flat", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, mainName, names}}#)->serialize(#{demo::Tgt{k, mainName, names}}#)"}, {"nullOne", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, main{name}}}#)->serialize(#{demo::Tgt{k, main{name}}}#)"}, {"sameRecords", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name}}}#)->serialize(#{demo::Tgt{k, firms{name}}}#)"}, {"sameElements", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, firms{name}}}#)->serialize(#{demo::Tgt{k, firms{name}}}#)"}, {"absentList", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, n, names}}#)->serialize(#{demo::Tgt{k, n, names}}#)"}, {"firstOf", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, main{name}}}#)->serialize(#{demo::Tgt{k, main{name}}}#)"}, {"mainStaff", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, names}}#)->serialize(#{demo::Tgt{k, names}}#)"}, {"deepNames", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, names}}#)->serialize(#{demo::Tgt{k, names}}#)"}, {"existsIn", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k}}#)->serialize(#{demo::Tgt{k}}#)"}, {"deepExists", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k}}#)->serialize(#{demo::Tgt{k}}#)"}, {"emptyMain", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k}}#)->serialize(#{demo::Tgt{k}}#)"}, {"sorted", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, names}}#)->serialize(#{demo::Tgt{k, names}}#)"}, {"joined", "demo::Tgt.all()->graphFetch(#{demo::Tgt{k, mainName}}#)->serialize(#{demo::Tgt{k, mainName}}#)"}, {"chain", "demo::Top.all()->graphFetch(#{demo::Top{k, firms{name}}}#)->serialize(#{demo::Top{k, firms{name}}}#)"} };

    @Test
    void probe() {
        try (Sessions.Session s = LaneFloor.backend().openSession()) {
            for (String[] p : QS) {
                String q = p[1];
                String got;
                try {
                    got = Lean.run(MODEL, q, "demo::R_" + p[0], s).json();
                } catch (RuntimeException e) {
                    got = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                System.out.println("ZZ " + p[0] + ": " + got.replace('\n', ' '));
            }
        }
    }
}
