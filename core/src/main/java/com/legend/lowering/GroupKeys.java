// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import com.legend.sql.OutputCol;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlSelect;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.List;

/**
 * The rows a grouping reads, and its keys there. A key is written in the GROUP BY and again in the SELECT, and one that
 * takes a value the run hands over would be two keys to the database ({@link Fold#takesAValue}): there the keys are
 * computed in a select below, and the grouping reads them by name:
 * {@code SELECT k, SUM(v) FROM (SELECT v, v + ? AS k FROM t) GROUP BY k}.
 */
record GroupKeys(SqlSelect rows, List<GroupKeys.Key> keys) {

    /** What a grouping groups {@code by}, and its {@code answer} for it in {@code column}: the same, but for an
     *  enumeration's key, which groups by the stored value and answers the name. */
    record Key(OutputCol column, SqlExpr by, SqlExpr answer) {
    }

    static GroupKeys of(Lowerer lw, SqlSelect rows, List<Key> keys) {
        if (keys.stream().noneMatch(k -> Fold.takesAValue(k.by()))) {
            return new GroupKeys(rows, keys);
        }
        List<SqlSelect.Projection> computed = new ArrayList<>(keys.size());
        for (Key k : keys) {
            String name = "_key" + computed.size();
            computed.add(new SqlSelect.Projection(k.by(), name, k.by().equals(k.answer())
                    ? new OutputCol(name, k.column().type(), k.column().nullable()) : stored(name, k.by())));
        }
        SqlSelect over = lw.isolate(Fold.showing(rows, computed));
        List<Key> read = new ArrayList<>(keys.size());
        for (Key k : keys) {
            SqlExpr by = lw.resolveOrThrow(over, "_key" + read.size());
            read.add(new Key(k.column(), by, reading(k.answer(), k.by(), by)));
        }
        return new GroupKeys(over, read);
    }

    /** The column of what an enumeration's key groups by: its stored value, of the stored column's own type. */
    private static OutputCol stored(String name, SqlExpr by) {
        if (!(by.type() instanceof TypeFact.Typed t)) {
            throw new IllegalStateException("a grouping by a stored value of no known type: " + by);
        }
        return new OutputCol(name, t.type(), t.nullable());
    }

    private static SqlExpr reading(SqlExpr e, SqlExpr part, SqlExpr read) {
        return e.equals(part) ? read : e.mapChildren(c -> reading(c, part, read));
    }
}
