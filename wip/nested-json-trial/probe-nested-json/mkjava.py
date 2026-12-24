import os
d=os.path.dirname(os.path.abspath(__file__))
m=open(d+'/lite.pure').read()
m+='###Relational\nDatabase store::TestDb ()\n###Connection\nRelationalDatabaseConnection store::TestConnection { type: DuckDB; specification: DuckDB { }; auth: Test; }\n'
qs=[l.rstrip('\n').split('\t') for l in open(d+'/queries') if l.strip()]
def block(t): return '"""\n'+t.replace('\\','\\\\').replace('"""','\\"\\"\\"')+'"""'
secs=['###'+p for p in m.split('###') if p.strip()]
def lit(x): return '"'+x.replace('\\','\\\\').replace('"','\\"')+'"'
out='''package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import org.junit.jupiter.api.Test;

class ZzNest2Test {
    static final String MODEL = String.join("\\n", '''+',\n'.join(block(s) for s in secs)+''');
    static final String[][] QS = { '''+', '.join('{'+lit(n)+', '+lit(q)+'}' for n,q in qs)+''' };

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
                System.out.println("ZZ " + p[0] + ": " + got.replace('\\n', ' '));
            }
        }
    }
}
'''
open(d+'/ZzNest2Test.java','w').write(out)
