package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.model.AssociationDefinition;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.EnumerationMapping;
import com.legend.model.MappingExpansion.PropertyTyping;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.TypeExpression;

import java.util.ArrayList;
import java.util.List;

/**
 * A mapping's M2M property mappings as legend-engine's third pass checks them (ClassMappingThirdPassBuilder's
 * PureInstanceClassMapping arm at the pin), over the mapping as it is written: for each property an M2M set of the
 * mapping maps, the types its expression must be in the class hierarchy of and the multiplicity that must subsume
 * its own. The type-checker types the expressions ({@code compiler.spec.M2mChecks}); this reads the mapping alone,
 * expanding nothing, so a set lite cannot expand (no source, an enumeration mapping's transform) is checked too.
 */
final class M2mTypings {

    private M2mTypings() {
    }

    static List<PropertyTyping> of(ResolvedMapping pp, ModelBuilder model) {
        List<PropertyTyping> out = new ArrayList<>();
        // the Pure sets, and the sets of each AggregationAware view whose main mapping is Pure (legend-engine types
        // a view's set as it types any set)
        List<ClassMapping.Pure> sets = new ArrayList<>();
        for (ClassMapping cm : pp.classMappings()) {
            if (cm instanceof ClassMapping.Pure pcm) {
                sets.add(pcm);
                pcm.aggregateViews().forEach(v -> sets.add(v.set()));
            }
        }
        for (ClassMapping.Pure pcm : sets) {
            // a class the model lacks is refused by its name elsewhere: nothing to type beneath it
            ClassDefinition target = MissProbe.knownMiss(model.knowledge().hierarchyClass(pcm.className()));
            if (target == null) {
                continue;
            }
            for (ClassMapping.Pure.PropertyBinding pb : pcm.propertyBindings()) {
                if (pb.local()) {
                    continue;
                }
                TypeExpression type = model.knowledge().propertyType(target, pb.propertyName());
                Multiplicity declared = multiplicity(target, pb.propertyName(), model);
                if (type == null || declared == null) {
                    // a property the class does not have: the record's own refusal
                    continue;
                }
                String head = head(type);
                List<String> types = new ArrayList<>();
                boolean engineOnly = false;
                if (head != null && model.findClass(head).isPresent()) {
                    ClassMapping set = pb.targetSetId() != null ? pp.set(pb.targetSetId()) : firstOfClass(pp, head);
                    engineOnly = set instanceof ClassMapping.Union;
                    sourceClasses(set, pp, types, new java.util.HashSet<>());
                } else if (pb.enumMappingId() != null) {
                    engineOnly = true;
                    String first = firstSourceValueType(pp, pb.enumMappingId());
                    if (first != null) {
                        types.add(first);
                    }
                } else if (head != null) {
                    types.add(head);
                }
                out.add(new PropertyTyping(pb.propertyName(), pcm.sourceClass(), pb.expression(), types,
                        pb.explode() ? new Multiplicity.Concrete(0, null) : declared, engineOnly));
            }
        }
        return out;
    }

    /** Each ModelJoin association mapping of the mapping, with the sets of each end's class or a subtype of it, the
     *  mapping's own then its includes', each with its local properties. */
    static List<com.legend.model.MappingExpansion.ModelJoinTyping> modelJoins(ResolvedMapping pp, ModelBuilder model) {
        List<com.legend.model.MappingExpansion.ModelJoinTyping> out = new ArrayList<>();
        for (com.legend.model.AssociationMapping am : pp.associationMappings()) {
            if (!(am instanceof com.legend.model.AssociationMapping.ModelJoin mj)) {
                continue;
            }
            AssociationDefinition ad = MissProbe.knownMiss(model.findAssociation(mj.associationName()));
            if (ad == null) {
                // an association the model lacks is refused by its name elsewhere
                continue;
            }
            out.add(new com.legend.model.MappingExpansion.ModelJoinTyping(mj,
                    joinSets(pp, head(ad.property1().targetClass()), model),
                    joinSets(pp, head(ad.property2().targetClass()), model)));
        }
        return out;
    }

    private static List<com.legend.model.MappingExpansion.JoinSet> joinSets(ResolvedMapping pp,
            @com.legend.base.Nullable String classFqn, ModelBuilder model) {
        List<com.legend.model.MappingExpansion.JoinSet> out = new ArrayList<>();
        if (classFqn == null) {
            return out;
        }
        List<ClassMapping> sets = new ArrayList<>(pp.classMappings());
        sets.addAll(pp.includedSets().values());
        for (ClassMapping cm : sets) {
            if (!cm.className().equals(classFqn) && !model.knowledge().isSubtype(cm.className(), classFqn)) {
                continue;
            }
            java.util.Map<String, ClassMapping.Pure.LocalType> locals = new java.util.LinkedHashMap<>();
            if (cm instanceof ClassMapping.Pure p) {
                for (ClassMapping.Pure.PropertyBinding pb : p.propertyBindings()) {
                    if (pb.local() && pb.localType() != null) {
                        locals.putIfAbsent(pb.propertyName(), pb.localType());
                    }
                }
            } else if (cm instanceof ClassMapping.RelationFunction rf) {
                // a relation function's mapping-local columns (+key: Integer[1]: KEY), the keys a ModelJoin joins on
                for (ClassMapping.RelationFunction.Col c : rf.columns()) {
                    if (c.local() && c.localType() != null) {
                        locals.putIfAbsent(c.property(), c.localType());
                    }
                }
            }
            out.add(new com.legend.model.MappingExpansion.JoinSet(cm.className(), locals));
        }
        return out;
    }

    /** The property's declared multiplicity: a stored property's (the class's or a supertype's), else an association
     *  end's that the class owns. */
    private static @com.legend.base.Nullable Multiplicity multiplicity(ClassDefinition owner, String property,
            ModelBuilder model) {
        Multiplicity stored = model.knowledge().propertyMultiplicity(owner, property);
        if (stored != null) {
            return stored;
        }
        java.util.Set<String> classes = model.knowledge().ancestorsAndSelf(owner.qualifiedName());
        for (AssociationDefinition a : model.associations().toList()) {
            if (a.property1().propertyName().equals(property) && classes.contains(head(a.property2().targetClass()))) {
                return a.property1().multiplicity();
            }
            if (a.property2().propertyName().equals(property) && classes.contains(head(a.property1().targetClass()))) {
                return a.property2().multiplicity();
            }
        }
        return null;
    }

    /** The mapping's first set of {@code classFqn}: its own, in order, then its includes' (Pure's
     *  classMappingByClass, its first). */
    private static @com.legend.base.Nullable ClassMapping firstOfClass(ResolvedMapping pp,
            String classFqn) {
        for (ClassMapping cm : pp.classMappings()) {
            if (cm.className().equals(classFqn)) {
                return cm;
            }
        }
        for (ClassMapping cm : pp.includedSets().values()) {
            if (cm.className().equals(classFqn)) {
                return cm;
            }
        }
        return null;
    }

    /** The source classes of the M2M sets {@code set} resolves to: an M2M set's own, a union's members' (legend-engine
     *  reads each member's source class; a member of another kind has none). */
    private static void sourceClasses(@com.legend.base.Nullable ClassMapping set, ResolvedMapping pp,
            List<String> out, java.util.Set<String> seen) {
        if (set == null || !seen.add(ResolvedMapping.idOf(set))) {
            return;
        }
        if (set instanceof ClassMapping.Pure p && p.sourceClass() != null) {
            out.add(p.sourceClass());
        } else if (set instanceof ClassMapping.Union u) {
            for (String member : u.memberSetIds()) {
                sourceClasses(pp.set(member), pp, out, seen);
            }
        }
    }

    /** The type of the first source value of the enumeration mapping {@code id}: String, Integer, or the
     *  enumeration a value of another enumeration names. */
    private static @com.legend.base.Nullable String firstSourceValueType(ResolvedMapping pp, String id) {
        for (EnumerationMapping em : pp.enumerationMappingsWithIncludes()) {
            String emId = em.mappingId() != null ? em.mappingId() : em.enumName().replace("::", "_");
            if (!emId.equals(id) || em.valueMappings().isEmpty()) {
                continue;
            }
            return switch (em.valueMappings().get(0).sourceValues().get(0)) {
                case EnumerationMapping.SourceValue.StringValue s -> "String";
                case EnumerationMapping.SourceValue.IntegerValue i -> "Integer";
                case EnumerationMapping.SourceValue.EnumRef r -> r.enumPath();
            };
        }
        return null;
    }

    private static @com.legend.base.Nullable String head(TypeExpression type) {
        return switch (type) {
            case TypeExpression.NameRef nr -> nr.name();
            case TypeExpression.Generic g -> g.name();
            default -> null;
        };
    }
}
