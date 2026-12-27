// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.base.Nullable;
import com.legend.compiler.ModelBuilder;
import com.legend.compiler.SynthFqn;
import com.legend.model.ClassMapping;
import com.legend.model.LegacyMappingDefinition;
import java.util.List;

/**
 * A set a mapping names by its id, where a route goes or a union's member is: the set as that mapping sees it, the
 * mapping that defines it, and the table its rows are read from ({@code main}), null for a set that has none.
 */
record NamedSet(LegacyMappingDefinition defining, ClassMapping set,
        LegacyMappingDefinition.@Nullable TableReference main) {

    /** {@code set}, one {@code md} sees: its own, or one its includes show it. */
    static NamedSet seen(ClassMapping set, ResolvedMapping md) {
        return new NamedSet(md.defining(set), set,
                set instanceof ClassMapping.Relational relational ? md.mainOf(relational) : null);
    }

    /**
     * The set of the id {@code setId} as {@code md} names it: the one it sees, else the model's only one of the id.
     * Both upstreams compile a line that names a set its mapping does not include, and find it where a query runs;
     * lite's function of the line names the set's own function, so it is found here. Null where no set has the id,
     * and where several outside the mapping's includes do.
     */
    static @Nullable NamedSet of(String setId, ResolvedMapping md, ModelBuilder model) {
        ClassMapping set = md.set(setId);
        if (set != null) {
            return seen(set, md);
        }
        List<ModelBuilder.LegacySet> elsewhere = model.legacySetsWithId(setId);
        if (elsewhere.size() != 1) {
            return null;
        }
        ClassMapping only = elsewhere.get(0).set();
        return new NamedSet(elsewhere.get(0).defining(), only,
                only instanceof ClassMapping.Relational relational ? SetFrame.tableOf(relational) : null);
    }

    String id() {
        return ResolvedMapping.idOf(set);
    }

    /** The function that makes the set's rows, named under the mapping that defines the set: by its class where it
     *  is the class's root or only set there, else by its class and its id. */
    String function() {
        String cls = set.className();
        return set.root() || defining.classMappings().stream().filter(cm -> cm.className().equals(cls)).count() <= 1
                ? SynthFqn.mappingClass(defining.qualifiedName(), cls)
                : SynthFqn.mappingClassSet(defining.qualifiedName(), cls, id());
    }
}
