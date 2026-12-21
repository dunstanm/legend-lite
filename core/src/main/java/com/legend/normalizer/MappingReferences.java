// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.model.AssociationDefinition;
import com.legend.model.AssociationMapping;
import com.legend.model.AssociationPropertyMapping;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.FilterMapping;
import com.legend.model.FilterPointer;
import com.legend.model.JoinChainElement;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;
import com.legend.protocol.TypeExpression;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * THE RECORD'S REFERENCE AND STRUCTURE CHECKS (the normalizer on demand, step 1:
 * {@code docs/designs/2026-12-16-normalizer-on-demand.md}; the census,
 * {@code docs/records/normalizer-on-demand-2026-12-16/ERRORS.md}): every name the mapping's expansion looks up and
 * every shape it requires, checked in the pre-pass ({@link MappingValidation}) before anything is expanded, on every
 * route. Each check makes the expansion's own lookup on the expansion's own inputs (a hop's database, the set's
 * resolved main table, the enumeration mappings the closure sees, a join's source table) over the sets the expansion
 * synthesizes ({@link #expansionView}: the mapping's own sets with the association ends injected and the included
 * sets hoisted with them; an AggregationAware node's views; an inheritance operation's one member), and refuses in
 * the words the expansion's site used. The site then meets nothing the record let through: it is an
 * {@link IllegalStateException} ({@link #missedByRecord}), a bug, never a model error.
 *
 * <p>Two kinds of check. A NAME is checked where the census found the expansion looking it up (a join, every join of
 * an association mapping's lines, a filter, an enumeration mapping, a class, a set id, a table, a column, the columns
 * of {@code ~groupBy} and {@code ~primaryKey} and a navigation's terminal among them), and where only typing the
 * class function found it (a written {@code ~mainTable}'s database and relation: 2026-12-17; the compile route types
 * no relational set since the design's amendment of 2026-12-18): legend-engine's compiler binds every one. An M2M
 * set's {@code ~src} is a type in the user's code, resolved by the typer as {@code $src}'s type, platform types
 * included (the first audit of PR #332, M1): the compile route types that code. The names are checked, not bound: the
 * expansion looks each up
 * again, with the same lookup, and meets nothing the record let through (the design's "bound once, read by both" is
 * not step 1's: brought to the user by the audit of PR #323, 2026-12-17). A SHAPE is checked where the expansion
 * would meet it, stopping where the expansion stops at a gap of lite's ({@code NotImplementedException}) first. A
 * join that names one table and no {@code {target}}, none, or more than two is the database's error, refused when the
 * database is checked
 * (phase F, {@code ModelIntegrity}, in legend-engine's words); in a mapping,
 * {@link MappingNormalizer#determineTargetTable}'s landing with no table but the source is a gap of lite's view
 * resolution, so the record's landing stops there and the database's check answers (the second audit of PR #323,
 * M1(a) and M3, 2026-12-17). A relational set with no main table to name or infer, where neither legend-engine nor
 * legend-pure finds one, is refused here in legend-pure's words.
 */
final class MappingReferences {

    private MappingReferences() {
    }

    /** The expansion meeting what its record refuses first: a bug in the record (a check missing), never the
     *  model's error (the design's guard: the expansion constructs no model error). */
    static IllegalStateException missedByRecord(String refusal) {
        return new IllegalStateException("the mapping's record (MappingReferences) refuses this before the"
                + " expansion runs, so the expansion reaching it is a bug: " + refusal);
    }

    /** The record's refusal: the site's words, the site's phase. */
    static ModelException refused(String message) {
        return new ModelException(LegendCompileException.Phase.NORMALIZE, message);
    }

    /** The record the expansion reads ({@code MappingNormalizer.normalizeMapping}'s first step): the multi-hop and
     *  routed association ends injected as class-typed join property mappings, included sets hoisted with them. */
    static ResolvedMapping expansionView(ResolvedMapping r, ModelBuilder model) {
        return r.withMapping(AssociationSynthesis.injectMultiHopAssociationPMs(r, model));
    }

    // ====================================================================
    // The sites' words: one spelling each, the record's refusal and the site's assertion
    // ====================================================================

    static String joinNotFound(String join, String db, @com.legend.base.Nullable String property, String mapping) {
        return "Join '" + join + "' not found in db '" + db + "'; PM='" + property + "', mapping=" + mapping;
    }

    static String filterNotFound(String filter, @com.legend.base.Nullable String db, String className,
            String mapping) {
        return "~filter '" + filter + "' not found in db '" + db + "'; class=" + className + ", mapping=" + mapping;
    }

    static String innerMainTableNotFound(String table, String db, String className, String mapping) {
        return "main table '" + table + "' not found in db '" + db + "' for the (INNER) mapping ~filter of class '"
                + className + "', mapping=" + mapping;
    }

    static String jsonSourceUnknownClass(String className, String mapping) {
        return "JSON-source mapping references unknown class '" + className + "'; mapping=" + mapping;
    }

    static String embeddedUnknownOwner(String property, String owner, String mapping) {
        return "Embedded PM '" + property + "' on '" + owner + "' but owner class unknown; mapping=" + mapping;
    }

    static String embeddedNonClass(String property, String owner, String mapping) {
        return "Embedded PM '" + property + "' on '" + owner + "' has non-class property type; mapping=" + mapping;
    }

    // legend-pure's shape rules for a relational set's property mappings (RelationalInstanceSetImplementationValidator),
    // in lite's words. Until 2026-12-18 typing the set's function on the compile route found the first four (as a
    // value of another type than its property's); the last two lite compiled

    static String dataTypeMappedToJoin(String property, String owner, String mapping) {
        return "property '" + property + "' of '" + owner + "' returns a data type, but it is mapped to a join;"
                + " mapping=" + mapping;
    }

    static String classNotMappedToJoin(String property, String owner, String type, String mapping) {
        return "property '" + property + "' of '" + owner + "' is of the class '" + type
                + "', not a data type, but its mapping is not a join; mapping=" + mapping;
    }

    static String classMappedToJoinAndValue(String property, String owner, String type, String mapping) {
        return "property '" + property + "' of '" + owner + "' is of the class '" + type
                + "', not a data type, but it is mapped to a column or a function after its join; mapping=" + mapping;
    }

    static String enumPropertyNotEnumMapped(String property, String owner, String mapping) {
        return "Missing an EnumerationMapping for the enum property '" + property + "' of '" + owner
                + "': an enumeration property needs one to read its values from the store; mapping=" + mapping;
    }

    static String propertyMappedTwice(String property, String owner, @com.legend.base.Nullable String embeddedIn,
            String mapping) {
        return "Duplicate mappings found for the property '" + property + "'"
                + (embeddedIn == null ? "" : " in the embedded mapping for '" + embeddedIn + "'")
                + " in the mapping for class " + owner + ": the property should have one mapping; mapping=" + mapping;
    }

    static String joinNotFromTable(String join, String table, @com.legend.base.Nullable String property,
            String mapping) {
        // a chain in a filter, a function or a ~groupBy key is no property mapping's
        return "Mapping error: the join '" + join + "' does not join the table '" + table
                + "', which its chain has reached; " + (property == null ? "" : "PM='" + property + "', ")
                + "mapping=" + mapping;
    }

    static String inlineUnknownSet(String property, String setId, String mapping) {
        return "InlineEmbedded PM '" + property + "' references unknown setId '" + setId + "' in mapping=" + mapping;
    }

    static String inlineAmbiguousSet(String property, String setId, int matches, List<String> classes,
            String mapping) {
        return "InlineEmbedded PM '" + property + "' references setId '" + setId + "', which " + matches
                + " class mappings of the include closure declare (" + classes
                + "); the engine requires exactly one match. Mapping=" + mapping;
    }

    static String inlineNotSubtype(String property, String setId, String className, String declared,
            String mapping) {
        return "InlineEmbedded PM '" + property + "' references set '" + setId + "' of class '" + className
                + "', which is not '" + declared + "' or a subclass of it; mapping=" + mapping;
    }

    static String inlineCycle(String setId, String property, String owner, Set<String> chain, String mapping) {
        return "Cycle materializing Inline embedded set '" + setId + "' via '" + property + "' on '" + owner
                + "': the splice chain " + chain + " returns to it; mapping=" + mapping;
    }

    static String otherwiseUnknownOwner(String property, String owner, String mapping) {
        return "OtherwiseEmbedded PM '" + property + "': unknown owner class '" + owner + "'; mapping=" + mapping;
    }

    static String otherwiseNonClass(String property, String mapping) {
        return "OtherwiseEmbedded PM '" + property + "' has non-class property type; mapping=" + mapping;
    }

    static String relationInlineNotARelationSet(String property, String setId, String mapping) {
        return "inline-embedded property '" + property + "' names set '" + setId
                + "' which is not a Relation set of mapping " + mapping;
    }

    static String relationEmbeddedUnknownOwner(String property, String owner) {
        return "Relation mapping embedded property '" + property + "': unknown owner class '" + owner + "'";
    }

    static String relationEmbeddedNonClass(String property, String owner) {
        return "Relation mapping embedded property '" + property + "' of '" + owner
                + "' has non-class type — cannot embed";
    }

    static String m2mUndeclaredBinding(String property, String owner, String mapping) {
        return "M2M PropertyBinding '" + property + "' is not declared on class '" + owner + "'; mapping=" + mapping;
    }

    static String unionMemberUnrelated(String setId, String memberClass, String unionClass, String mapping) {
        return "Operation union member set '" + setId + "' maps '" + memberClass + "', which is not '" + unionClass
                + "' or a subclass; mapping=" + mapping;
    }

    static String targetOutsideJoin(String column) {
        return "TargetColumnRef {target}." + column + " outside a join condition context";
    }

    static String associationUnknown(String association, String mapping) {
        return "AssociationMapping references unknown association '" + association + "'; mapping=" + mapping;
    }

    static String associationNoPropertyMappings(String association, String mapping) {
        return "AssociationMapping for '" + association + "' has no property mappings; mapping=" + mapping;
    }

    static String associationEmptyJoinChain(String association, String mapping) {
        return "AssociationMapping for '" + association + "' has empty join chain; mapping=" + mapping;
    }

    static String associationAnchorJoinNotFound(String join, String db, String mapping) {
        return "AssociationMapping join '" + join + "' not found in db '" + db + "'; mapping=" + mapping;
    }

    static String associationJoinNotFound(String join, String db, String association, String mapping) {
        return "AssociationMapping join '" + join + "' not found in db '" + db + "'; association='" + association
                + "', mapping=" + mapping;
    }

    static String xstoreNoLines(String association, String mapping) {
        return "XStore mapping for '" + association + "' has no property lines; mapping=" + mapping;
    }

    static String xstoreLineMatchesNeitherEnd(String line, String association, String mapping) {
        return "XStore line '" + line + "' matches neither end of association '" + association + "'; mapping="
                + mapping;
    }

    // ====================================================================
    // A set, as the expansion synthesizes it (MappingNormalizer.synthesizeClassMapping)
    // ====================================================================

    /**
     * LEGEND-PURE'S STRUCTURE RULES for a run of a relational set's lines, each line's shape against its property's
     * kind, as legend-pure's validator checks a set
     * ({@code RelationalInstanceSetImplementationValidator.validatePropertyMappings}, in its order): a property
     * mapped twice ({@link #once}); an enumeration property with no enumeration mapping; an embedded mapping on a
     * property that is not of a class; a data type mapped to a bare join; a class mapped to anything but a join, or
     * to a join and a value after it. They are no part of the model's build: legend-engine raises the class and
     * data-type shapes as warnings and compiles a property mapped twice, so the record answers them only where it
     * is asked ({@code MappingExpansion.structure}), and who asks is the type-checker's to say. The embedded rule
     * alone is both upstreams', and the build's ({@link #embedded}). A local property declares its own type and has
     * no rule; a property the class lacks is refused by its name, elsewhere; a property declared {@code Any} or of
     * the enumeration metaclass is no class a mapping maps; a value read through a Binding
     * ({@link PropertyMapping#binding()}, legend-engine's alone) is its property's instance, so a class needs no
     * join there. {@code within}: the set or embedded mapping {@code pms} are the lines of; {@code embeddedIn}: the
     * property whose embedded mapping they are, or null for the set's own.
     */
    static void shapes(List<PropertyMapping> pms, String owner, Within within,
            @com.legend.base.Nullable String embeddedIn, String mapping, ModelBuilder model) {
        ClassDefinition oc = linesClass(owner, model);
        if (oc == null) {
            return;
        }
        Map<String, PropertyMapping> seen = new java.util.HashMap<>();
        for (PropertyMapping pm : pms) {
            if (!(pm instanceof PropertyMapping.LocalProperty)
                    && model.knowledge().propertyType(oc, pm.propertyName()) instanceof TypeExpression.NameRef type) {
                shape(pm, type, owner, within, embeddedIn, mapping, model, seen);
            }
        }
    }

    /** The class a run of lines maps, or null where the model has none of the name (refused by that name,
     *  elsewhere). */
    private static @com.legend.base.Nullable ClassDefinition linesClass(String owner, ModelBuilder model) {
        return MissProbe.knownMiss(model.knowledge().hierarchyClass(owner));
    }

    /**
     * THE BUILD'S RULE of a line read through a Binding ({@link PropertyMapping#binding()}): legend-engine's
     * (HelperRelationalBuilder.buildSemiStructuredPropertyMapping at the pin), and legend-pure has no binding
     * transformer, so every edition holds it: the line's property is of a class, and the binding's model unit holds
     * that class ({@link ModelBuilder#bindingClasses}). A binding the model lacks is refused by its name, elsewhere.
     */
    static void binding(PropertyMapping pm, TypeExpression.NameRef type, String mapping, ModelBuilder model) {
        binding(pm.propertyName(), pm.binding(), type, mapping, model);
    }

    /** {@link #binding(PropertyMapping, TypeExpression.NameRef, String, ModelBuilder)} of a line of {@code property}
     *  read through {@code binding}, or none: a relational line's and a relation function set's alike
     *  (legend-engine's PropertyMappingBuilder holds the same rule of a relation function's line). */
    static void binding(String property, @com.legend.base.Nullable String binding, TypeExpression.NameRef type,
            String mapping, ModelBuilder model) {
        if (binding == null) {
            return;
        }
        if (!model.hasElement(binding)) {
            // legend-engine resolves the element first (context.resolvePackageableElement)
            throw new ModelException(LegendCompileException.Phase.MODEL, CompileKind.MISSING,
                    List.of("the packageable element", binding), mapping);
        }
        if (!model.isBinding(binding)) {
            // an element of another kind: legend-engine fails on both lines, a relational line's in these words
            // (HelperExternalFormat.getBinding), a relation function's casting it to a Binding with none (PR #407's
            // second audit, S-a: lite left the line as it is, so a query of the property was refused, "not mapped")
            throw new ModelException(LegendCompileException.Phase.MODEL, CompileKind.MISSING,
                    List.of("(external format) Binding", binding), mapping);
        }
        if (model.findClass(type.name()).isEmpty()) {
            throw new ModelException(LegendCompileException.Phase.MODEL, CompileKind.BINDING_TRANSFORMER_NOT_CLASS,
                    List.of(property, com.legend.protocol.Protocol.splitFqn(type.name())[1]), mapping);
        }
        if (!model.bindingClasses(binding).contains(type.name())) {
            throw new ModelException(LegendCompileException.Phase.MODEL, CompileKind.BINDING_TRANSFORMER_MODEL_UNIT,
                    List.of(type.name(), binding), mapping);
        }
    }

    /**
     * THE BUILD'S RULES of an embedded mapping, which both upstream compilers hold: an embedded mapping, or one
     * otherwise a join, is on a property of a class, itself and each one inside it; and every line inside it names
     * a property that class declares or inherits, or the edge point of one whose class is milestoned
     * ({@link #missingProperty}, {@link #edgePoint}). Every other shape rule is legend-pure's alone
     * ({@link #shapes}).
     */
    static void embedded(PropertyMapping pm, TypeExpression.NameRef type, String owner, String mapping,
            ModelBuilder model) {
        List<PropertyMapping> inside;
        if (pm instanceof PropertyMapping.Embedded emb) {
            inside = emb.propertyMappings();
        } else if (pm instanceof PropertyMapping.OtherwiseEmbedded oe) {
            inside = oe.embedded();
        } else {
            return;
        }
        boolean ofClass = !com.legend.compiler.element.type.Type.Primitive.byFqn().containsKey(type.name())
                && model.findEnum(type.name()).isEmpty() && mappableClass(type.name(), model);
        if (!ofClass) {
            throw refused(pm instanceof PropertyMapping.Embedded
                    ? embeddedNonClass(pm.propertyName(), owner, mapping)
                    : otherwiseNonClass(pm.propertyName(), mapping));
        }
        // every line inside names a property the embedded class declares or inherits (legend-engine's "Can't find
        // property 'x' in [Person, Any]"); until 2026-12-19 the line compiled on the upstream editions, and lite's
        // own refused it where it typed the set (legend-engine's own compile tests, testFaultyRelationalMapping)
        ClassDefinition embeddedClass = linesClass(type.name(), model);
        if (embeddedClass != null) {
            for (PropertyMapping line : inside) {
                if (!(line instanceof PropertyMapping.LocalProperty)
                        && model.knowledge().propertyType(embeddedClass, line.propertyName()) == null
                        && !edgePoint(line.propertyName(), embeddedClass, model)) {
                    throw missingProperty(line.propertyName(), embeddedClass, mapping, model);
                }
            }
        }
        embeddedEach(inside, type.name(), mapping, model);
    }

    /** {@link #embedded} of each of a run of lines. */
    static void embeddedEach(List<PropertyMapping> pms, String owner, String mapping, ModelBuilder model) {
        ClassDefinition oc = null;
        for (PropertyMapping pm : pms) {
            if (!(pm instanceof PropertyMapping.Embedded) && !(pm instanceof PropertyMapping.OtherwiseEmbedded)) {
                continue;
            }
            if (oc == null) {
                oc = linesClass(owner, model);
                if (oc == null) {
                    return;
                }
            }
            if (model.knowledge().propertyType(oc, pm.propertyName()) instanceof TypeExpression.NameRef type) {
                embedded(pm, type, owner, mapping, model);
            }
        }
    }

    /**
     * THE BUILD'S RULE of a line's join chain, which legend-engine holds when it compiles the set and legend-pure's
     * grammar holds by reading no join type there: a property's FIRST join is written with no join type
     * ({@code employees: (INNER) @Firm_Person}). The chain of a join, of a column or expression reached through
     * joins, of each join a function call's arguments navigate (never one inside another navigation's own
     * expression), of an otherwise mapping's join, and of each line inside an embedded mapping, as
     * {@code HelperRelationalBuilder.collectJoinTreeNodesFromPropertyMapping} walks them. Let through until
     * 2026-12-19 (legend-engine's own compile tests, testInnerJoinReferenceInRelationalMapping).
     */
    static void firstJoinUntyped(PropertyMapping pm, String mapping) {
        switch (pm) {
            case PropertyMapping.Join j -> firstJoinUntyped(j.joins(), pm.propertyName(), mapping);
            case PropertyMapping.JoinTerminalColumn j -> firstJoinUntyped(j.joins(), pm.propertyName(), mapping);
            case PropertyMapping.Expression e -> firstJoinUntyped(e.expression(), pm.propertyName(), mapping);
            case PropertyMapping.EnumeratedExpression e -> firstJoinUntyped(e.expression(), pm.propertyName(), mapping);
            case PropertyMapping.Embedded e -> e.propertyMappings().forEach(in -> firstJoinUntyped(in, mapping));
            case PropertyMapping.OtherwiseEmbedded o -> {
                o.embedded().forEach(in -> firstJoinUntyped(in, mapping));
                firstJoinUntyped(o.fallback(), mapping);
            }
            case PropertyMapping.LocalProperty l -> firstJoinUntyped(l.body(), mapping);
            case PropertyMapping.Column ignored -> { }
            case PropertyMapping.EnumeratedColumn ignored -> { }
            case PropertyMapping.InlineEmbedded ignored -> { }
        }
    }

    private static void firstJoinUntyped(RelationalOperation op, String property, String mapping) {
        if (op instanceof RelationalOperation.JoinNavigation nav) {
            firstJoinUntyped(nav.chain(), property, mapping);
        } else {
            for (RelationalOperation child : op.children()) {
                firstJoinUntyped(child, property, mapping);
            }
        }
    }

    private static void firstJoinUntyped(List<JoinChainElement> chain, String property, String mapping) {
        if (chain.get(0).joinType() != null) {
            throw new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.FIRST_JOIN_TYPED,
                    List.of(property, mapping), mapping);
        }
    }

    /** A mapping line naming a property its class neither declares nor inherits, in legend-engine's sentence: the
     *  property, then the class and its supertypes by name in legend-pure's resolution order, then {@code Any}
     *  ("Can't find property 'x' in [Firm, LegalEntity, Any]"). The one refusal of the rule, for a line of a set
     *  ({@code MappingValidation.validatePmNames}) and a line inside an embedded mapping ({@link #embedded}). */
    static ModelException missingProperty(String property, ClassDefinition cd, String mapping, ModelBuilder model) {
        StringBuilder names = new StringBuilder();
        for (ClassDefinition each : model.knowledge().resolutionOrder(cd.qualifiedName())) {
            names.append(MappingNormalizer.simpleTypeName(each.qualifiedName())).append(", ");
        }
        return new ModelException(LegendCompileException.Phase.MODEL, CompileKind.MISSING_PROPERTY_IN_HIERARCHY,
                List.of(property, names.append("Any").toString()), mapping);
    }

    /** Whether {@code name} is the edge point of a property of {@code cd} whose class is milestoned: legend-pure
     *  generates {@code <property>AllVersions} for one, and a mapping line may name it as it may name the property
     *  (legend-engine's {@code HelperModelBuilder.getPropertyOrResolvedEdgePointProperty}; run on the real engine,
     *  2026-12-19). */
    static boolean edgePoint(String name, ClassDefinition cd, ModelBuilder model) {
        return name.endsWith(MilestoningFacts.EDGE_POINT)
                && model.knowledge().propertyType(cd,
                        name.substring(0, name.length() - MilestoningFacts.EDGE_POINT.length()))
                        instanceof TypeExpression.NameRef type
                && milestoned(type.name(), model);
    }

    /** Whether {@code fqn} is a class of the model that is milestoned ({@link MilestoningFacts#isTemporal}, which
     *  is asked of classes alone: a property's type may be a primitive or an enumeration). */
    private static boolean milestoned(String fqn, ModelBuilder model) {
        return model.knowledge().hierarchyClass(fqn).isPresent() && MilestoningFacts.isTemporal(fqn, model);
    }

    /** {@link #shapes}'s rules for one property mapping, its property's declared type in hand. {@code seen}: the
     *  set's or the embedded block's lines before it, by property, or null where {@code pm} is not a line of the
     *  set as written and {@link #once} is asked of the written lines apart (a set that extends another holds its
     *  parent's property mappings beside its own). */
    static void shape(PropertyMapping pm, TypeExpression.NameRef type, String owner, Within within,
            @com.legend.base.Nullable String embeddedIn, String mapping, ModelBuilder model,
            @com.legend.base.Nullable Map<String, PropertyMapping> seen) {
        String name = pm.propertyName();
        // most properties are of a primitive, neither an enumeration nor a class, and one lookup says so
        boolean primitive = com.legend.compiler.element.type.Type.Primitive.byFqn().containsKey(type.name());
        boolean enumeration = !primitive && model.findEnum(type.name()).isPresent();
        boolean ofClass = !primitive && !enumeration && mappableClass(type.name(), model);
        if (seen != null) {
            once(pm, type.name(), ofClass, owner, within, embeddedIn, mapping, seen);
        }
        if (primitive) {
            // by far the most lines: a primitive's line is refused in three shapes alone
            if (pm instanceof PropertyMapping.Join) {
                throw refused(dataTypeMappedToJoin(name, owner, mapping));
            }
            if (pm instanceof PropertyMapping.Embedded) {
                throw refused(embeddedNonClass(name, owner, mapping));
            }
            if (pm instanceof PropertyMapping.OtherwiseEmbedded) {
                throw refused(otherwiseNonClass(name, mapping));
            }
            return;
        }
        boolean enumMapped = switch (pm) {
            case PropertyMapping.EnumeratedColumn ec -> true;
            case PropertyMapping.EnumeratedExpression ee -> true;
            case PropertyMapping.JoinTerminalColumn jtc -> jtc.enumMapped();
            default -> false;
        };
        if (enumeration && !enumMapped) {
            throw refused(enumPropertyNotEnumMapped(name, owner, mapping));
        }
        // a class's instance comes by a join, or out of the one value a Binding reads
        boolean needsJoin = ofClass && pm.binding() == null;
        switch (pm) {
            case PropertyMapping.Embedded emb -> {
                if (!ofClass) {
                    throw refused(embeddedNonClass(name, owner, mapping));
                }
                shapes(emb.propertyMappings(), type.name(), within.in(name), name, mapping, model);
            }
            case PropertyMapping.OtherwiseEmbedded oe -> {
                if (!ofClass) {
                    throw refused(otherwiseNonClass(name, mapping));
                }
                shapes(oe.embedded(), type.name(), within.in(name), name, mapping, model);
            }
            case PropertyMapping.InlineEmbedded ignored -> {
            }
            case PropertyMapping.Join j -> {
                if (!ofClass) {
                    throw refused(dataTypeMappedToJoin(name, owner, mapping));
                }
            }
            case PropertyMapping.JoinTerminalColumn jtc -> {
                if (needsJoin) {
                    throw refused(classMappedToJoinAndValue(name, owner, type.name(), mapping));
                }
            }
            case PropertyMapping.Column c -> classNeedsJoin(needsJoin, name, owner, type.name(), mapping);
            case PropertyMapping.Expression e -> classNeedsJoin(needsJoin, name, owner, type.name(), mapping);
            case PropertyMapping.EnumeratedColumn ec ->
                    classNeedsJoin(ofClass, name, owner, type.name(), mapping);
            case PropertyMapping.EnumeratedExpression ee ->
                    classNeedsJoin(ofClass, name, owner, type.name(), mapping);
            case PropertyMapping.LocalProperty ignored -> {
            }
        }
    }

    /** Whether a property's type is a class a mapping can map: Any and the enumeration metaclass hold a column's
     *  value as a data type does (the platform's own mappings read them so), and are typed where a query reads the
     *  set. */
    private static boolean mappableClass(String type, ModelBuilder model) {
        return model.knowledge().hierarchyClass(type).isPresent()
                && !type.equals(com.legend.compiler.element.type.PlatformTypes.ANY)
                && !type.equals(com.legend.compiler.spec.InferenceKernel.ENUM_METACLASS_FQN);
    }

    private static void classNeedsJoin(boolean needsJoin, String property, String owner, String type,
            String mapping) {
        if (needsJoin) {
            throw refused(classNotMappedToJoin(property, owner, type, mapping));
        }
    }

    /** What a run of property mappings are the lines of: a set, or an embedded mapping in it ({@code path}: each
     *  embedding property from the set down, {@code _}-led; empty for the set's own). Its id, as legend-pure gives an
     *  embedded mapping one, is asked only where a property has two lines: this is made for every set the
     *  structure rules read ({@link #onceEach}), and a default id is a string to build. */
    record Within(ClassMapping set, String path) {
        String id() {
            return ResolvedMapping.idOf(set) + path;
        }

        /** The embedded mapping of {@code property} among these lines. */
        Within in(String property) {
            return new Within(set, path + "_" + property);
        }
    }

    /**
     * legend-pure's count of a property's mappings among the lines of one set or embedded mapping (its validator's
     * {@code properties} map): a second line of a property is refused when the line before it routes to no set (a
     * data type's) or to the same set. Each line routes to the set legend-pure gives it ({@link #targetSet}), so a
     * property may be embedded and joined ({@code classification(...), classification: @J}), or joined to its
     * class's default set and to another ({@code firm: @J, firm[f2]: @J}); two joins to one set, and any two lines
     * of a data type's property, are refused. {@code seen}: the lines before {@code pm}, by property.
     */
    private static void once(PropertyMapping pm, String type, boolean ofClass, String owner, Within within,
            @com.legend.base.Nullable String embeddedIn, String mapping, Map<String, PropertyMapping> seen) {
        PropertyMapping before = seen.put(pm.propertyName(), pm);
        if (before != null && countedTwice(before, pm, type, ofClass, within)) {
            throw refused(propertyMappedTwice(pm.propertyName(), owner, embeddedIn, mapping));
        }
    }

    /** The count itself, of two lines of one property, {@code before} and then {@code pm}: the second is one
     *  mapping too many when the first routes to no set (a data type's) or to the set the second routes to. */
    private static boolean countedTwice(PropertyMapping before, PropertyMapping pm, String type, boolean ofClass,
            Within within) {
        String first = targetSet(before, type, ofClass, within);
        return first.isEmpty() || first.equals(targetSet(pm, type, ofClass, within));
    }

    /**
     * Whether {@code pm} is a second line of a DATA TYPE'S property among {@code lines}, the lines of one set or
     * embedded mapping as the expansion synthesizes them, {@code pm} one of them. THE EXPANSION'S QUESTION, of a
     * line whose property a line before it has mapped: a data type's property is read through its binding and
     * nothing else, so no one of two lines is its value, whichever lines they are and wherever they stand
     * (legend-engine refuses a query that reads one: "DataType properties must have exactly one mapping per set").
     * It is not legend-pure's count ({@link #once}), which the compile check asks and which goes by the line of
     * the property just before: that one is legend-pure's verdict on the mapping, and this is whether lite can
     * read the property. A class's property with two lines is no part of it (a navigation, read through its join
     * and its routes besides its binding: the normalizer on demand, the record's section 12).
     */
    static boolean dataTypeMappedAgain(List<PropertyMapping> lines, PropertyMapping pm, String owner,
            ModelBuilder model) {
        if (pm instanceof PropertyMapping.LocalProperty) {
            return false;
        }
        boolean before = false;
        for (PropertyMapping line : lines) {
            if (line == pm) {
                break;
            }
            if (!(line instanceof PropertyMapping.LocalProperty) && line.propertyName().equals(pm.propertyName())) {
                before = true;
                break;
            }
        }
        return before && dataTypeProperty(owner, pm.propertyName(), model);
    }

    /** Whether {@code property} of {@code owner} is a data type's: declared of a primitive, an enumeration, or a
     *  type no mapping maps as a class ({@link #mappableClass}). A property or a class the model lacks is none. */
    static boolean dataTypeProperty(String owner, String property, ModelBuilder model) {
        ClassDefinition oc = linesClass(owner, model);
        return oc != null && model.knowledge().propertyType(oc, property) instanceof TypeExpression.NameRef type
                && !(model.findEnum(type.name()).isEmpty() && mappableClass(type.name(), model));
    }

    /** {@link #once} of each of a set's own lines ({@code written}: the set as written, before the record holds its
     *  parents' property mappings beside them). A property's type is asked only for its second line. */
    static void onceEach(List<PropertyMapping> written, ClassDefinition oc, String owner, Within within,
            String mapping, ModelBuilder model) {
        Map<String, PropertyMapping> seen = new java.util.HashMap<>();
        for (PropertyMapping pm : written) {
            if (pm instanceof PropertyMapping.LocalProperty || seen.putIfAbsent(pm.propertyName(), pm) == null) {
                continue;
            }
            if (model.knowledge().propertyType(oc, pm.propertyName()) instanceof TypeExpression.NameRef type) {
                once(pm, type.name(), model.findEnum(type.name()).isEmpty() && mappableClass(type.name(), model),
                        owner, within, null, mapping, seen);
            }
        }
    }

    /** The id of the set a property mapping routes its property to, as legend-pure holds it when its validator
     *  counts a property's mappings ({@code PropertyMappingProcessor.processPropertyMapping},
     *  {@code RelationalPropertyMappingProcessor}): an embedded mapping's own (the id of what it is a line of, and
     *  its property); the one written ({@code firm[s1]: @J}); else the default id of the property's class, and none
     *  for a data type's. */
    private static String targetSet(PropertyMapping pm, String type, boolean ofClass, Within within) {
        return switch (pm) {
            case PropertyMapping.Embedded e -> within.in(e.propertyName()).id();
            case PropertyMapping.OtherwiseEmbedded e -> within.in(e.propertyName()).id();
            case PropertyMapping.InlineEmbedded e -> within.in(e.propertyName()).id();
            case PropertyMapping.Join j when j.targetSetId() != null -> j.targetSetId();
            default -> ofClass ? com.legend.model.SetId.defaultFor(type) : "";
        };
    }

    /**
     * The first refusal of {@code cm} as the expansion over {@code md} would meet it. {@code mapped}: the classes
     * the mapping's closure maps (the ledger's fact, {@link MappingLedger#mappedInClosure}); {@code aggregateViews}:
     * whether the expansion synthesizes the set's AggregationAware views after it (a root or sole set's).
     */
    static void checkSet(ClassMapping cm, ResolvedMapping md, ModelBuilder model, Set<String> mapped,
            boolean aggregateViews, Set<AssociationLine> associationLines) {
        switch (cm) {
            case ClassMapping.Relational rcm -> {
                relational(rcm, md, model, mapped, associationLines);
                if (aggregateViews && rcm.aggregation() != null) {
                    // AggregateViewLift: each view's set synthesizes after the main set's
                    for (ClassMapping.AggregateView view : rcm.aggregation().views()) {
                        embeddedEach(view.set().propertyMappings(), view.set().className(), md.qualifiedName(),
                                model);
                        relational(view.set(), md, model, mapped, associationLines);
                    }
                }
            }
            case ClassMapping.Pure pcm -> {
                m2m(pcm, md, model);
                // an AggregationAware set's views, its main mapping Pure: each view's set is a Pure set of the class
                for (ClassMapping.Pure.PureAggregateView view : pcm.aggregateViews()) {
                    m2m(view.set(), md, model);
                }
            }
            case ClassMapping.Union u -> union(u, md, model);
            case ClassMapping.Inheritance ih -> inheritance(ih, md, model, mapped, associationLines);
            case ClassMapping.RelationFunction rf ->
                    relationColumns(rf.columns(), rf.className(), md, model, new HashSet<>());
        }
    }

    /** An association line through joins: its property and its chain. */
    record AssociationLine(String property, List<JoinChainElement> joins) {
    }

    /** The lines through joins of the association mappings of {@code md}'s closure, which the expansion's view
     *  injects into their source sets (AssociationSynthesis.injectMultiHopAssociationPMs): read once a record, for
     *  every set its walk checks. */
    static Set<AssociationLine> associationLines(ResolvedMapping md) {
        Set<AssociationLine> lines = new HashSet<>();
        for (LegacyMappingDefinition m : md.closure()) {
            for (AssociationMapping am : m.associationMappings()) {
                if (am instanceof AssociationMapping.Relational rel) {
                    for (AssociationPropertyMapping line : rel.propertyMappings()) {
                        if (line.body() instanceof PropertyMapping.Join lj) {
                            lines.add(new AssociationLine(lj.propertyName(), lj.joins()));
                        }
                    }
                }
            }
        }
        return lines;
    }

    /**
     * Legend-pure's rule of an association mapping's line through joins, like {@link #filterJoinFromItsTable} a
     * structure rule legend-pure holds and legend-engine does not: the line's chain starts at its source set's table
     * (legend-pure's RelationalAssociationImplementationValidator and JoinTreeNodeValidation refuse the mapping;
     * legend-engine's RelationalValidator records a warning, "the join ... does not contain the source table", and
     * compiles it, testAssociationAndComplexPropertyCompilerErrors). The first refusal, with the class whose property
     * the line maps, or none. Asked with the structure rules ({@code MappingExpansion.structure}); the joins' names
     * are the record's, checked where the model is built.
     */
    static com.legend.model.MappingExpansion.@com.legend.base.Nullable Refusal associationChainsFromTheirTables(
            ResolvedMapping md, ModelBuilder model) {
        for (AssociationMapping am : md.raw().associationMappings()) {
            if (!(am instanceof AssociationMapping.Relational rel)) {
                continue;
            }
            // an association the model does not have is refused by its name where the model is built
            AssociationDefinition ad = MissProbe.knownMiss(AssociationSynthesis.resolveAssociation(model, md, am));
            if (ad == null) {
                continue;
            }
            for (AssociationPropertyMapping line : rel.propertyMappings()) {
                String owner = AssociationSynthesis.associationOwnerClass(ad, line.body().propertyName());
                ClassMapping source = line.sourceSetId() != null ? md.set(line.sourceSetId())
                        : owner == null ? null : md.roots().get(owner);
                if (!(line.body() instanceof PropertyMapping.Join join) || join.joins().isEmpty()
                        || !(source instanceof ClassMapping.Relational rcm) || rcm.sourceUrl() != null) {
                    continue;
                }
                LegacyMappingDefinition.TableReference main = rcm.mainTable() != null ? rcm.mainTable()
                        : MappingNormalizer.inferMainTable(rcm, model);
                try {
                    new RelationalWalk(rcm, main, md, model, Set.of(), Set.of()).associationChainFromItsTable(join);
                } catch (ModelException e) {
                    return new com.legend.model.MappingExpansion.Refusal(rcm.className(),
                            e.element() != null ? e : ModelException.attributed(e, md.qualifiedName()));
                }
            }
        }
        return null;
    }

    /** Legend-pure's rule of a set's filter, with {@link #shapes} the fifth of its structure rules: a filter through
     *  joins that does not start at the set's table is refused (legend-engine compiles it). Asked with them
     *  ({@code MappingExpansion.structure}); the chain's names are the record's, checked where the model is built. */
    static void filterJoinFromItsTable(ClassMapping.Relational rcm, ResolvedMapping md, ModelBuilder model) {
        if (rcm.sourceUrl() != null || !(rcm.filter() instanceof FilterMapping.JoinMediated jm)
                || jm.joinType() != null) {
            return;
        }
        LegacyMappingDefinition.TableReference main = rcm.mainTable() != null ? rcm.mainTable()
                : MappingNormalizer.inferMainTable(rcm, model);
        new RelationalWalk(rcm, main, md, model, Set.of(), Set.of()).filterChainFromItsTable(jm);
    }

    /** MappingNormalizer.synthRelational. */
    private static void relational(ClassMapping.Relational rcm, ResolvedMapping md, ModelBuilder model,
            Set<String> mapped, Set<AssociationLine> associationLines) {
        if (rcm.sourceUrl() != null) {
            // a JSON-source set reads its class's properties, nothing else (synthJsonSourceMapping)
            if (model.knowledge().hierarchyClass(rcm.className()).isEmpty()) {
                throw refused(jsonSourceUnknownClass(rcm.className(), md.qualifiedName()));
            }
            return;
        }
        if (rcm.mainTable() != null) {
            mainTable(rcm.mainTable(), model);
        }
        // the main table as written, or as the expansion infers it: the inference's own refusals (CompileKind
        // MAIN_TABLE_UNNAMED, MAIN_TABLE_DATABASES_INCONSISTENT); none to name or infer and no set to extend, where
        // neither upstream finds a table, is legend-pure's and legend-engine's refusal at compile, in legend-pure's
        // words (the second audit of PR #323, M1(b), and the third's M1, 2026-12-17: until then the expansion's, at
        // plan time where an XStore end needed it); otherwise a null is a gap of lite's inference the expansion stops
        // at -- the names are checked still
        LegacyMappingDefinition.TableReference main = rcm.mainTable() != null ? rcm.mainTable()
                : MappingNormalizer.inferMainTable(rcm, model);
        if (main == null && rcm.extendsSetId() == null && MappingNormalizer.upstreamsFindNoTable(rcm)) {
            throw new ModelException(LegendCompileException.Phase.NORMALIZE, CompileKind.MAIN_TABLE_UNNAMED,
                    List.of(com.legend.protocol.Protocol.splitFqn(rcm.className())[1], "[]"));
        }
        new RelationalWalk(rcm, main, md, model, mapped, associationLines).run();
    }

    /** A written {@code ~mainTable}: its database, then the relation it names, as the expansion's accessor
     *  ({@code tableReference(db, table)}, the table's spelling canonical) reaches them when the class function is
     *  typed (TableReferenceChecker: the table through the database's includes, else a view so spelled). legend-engine
     *  refuses an unknown one when it compiles the mapping ("Can't find database", "Can't find table", a view's name
     *  included); until 2026-12-17 only typing the class function found it, on the compile route alone (research R2,
     *  2026-12-17: the reference probes main-table, main-db and view-main). An inferred main table is read off the
     *  columns, which {@link #checkColumns} checks. */
    private static void mainTable(LegacyMappingDefinition.TableReference main, ModelBuilder model) {
        if (model.findDatabase(main.database()).isEmpty()) {
            throw new ModelException(LegendCompileException.Phase.MODEL, CompileKind.MISSING,
                    List.of("database", main.database()));
        }
        String table = MappingNormalizer.canonicalTable(main.table());
        if (model.knowledge().table(main.database(), table).isEmpty()
                && model.findView(main.database(), table).isEmpty()) {
            throw unknown("table", main.table());
        }
    }

    /** UnionSynthesis.synthInheritance: a sole member's own synthesis is the operation's function. */
    private static void inheritance(ClassMapping.Inheritance ih, ResolvedMapping md, ModelBuilder model,
            Set<String> mapped, Set<AssociationLine> associationLines) {
        List<ClassMapping.Relational> members;
        try {
            members = UnionSynthesis.inheritanceMembers(md, ih, model);
        } catch (NotImplementedException gap) {
            return;     // a member shape lite cannot expand yet: the expansion stops there
        }
        if (members.size() == 1) {
            relational(members.get(0), md, model, mapped, associationLines);
        }
    }

    /** UnionSynthesis.synthUnion's member walk: every member maps the operation's class or a subclass, up to the
     *  first member the expansion cannot stack yet (a Pure set's mixed-kind union, a missing set). */
    private static void union(ClassMapping.Union u, ResolvedMapping md, ModelBuilder model) {
        Map<String, ClassMapping> bySetId = new LinkedHashMap<>(md.includedSets());
        for (ClassMapping cm : md.classMappings()) {
            bySetId.put(ResolvedMapping.idOf(cm), cm);
        }
        for (String setId : u.memberSetIds()) {
            ClassMapping member = bySetId.get(setId);
            if (!(member instanceof ClassMapping.Relational) && !(member instanceof ClassMapping.RelationFunction)) {
                return;
            }
            if (!model.knowledge().isSubtype(member.className(), u.className())) {
                throw refused(unionMemberUnrelated(setId, member.className(), u.className(), md.qualifiedName()));
            }
        }
    }

    /** MappingNormalizer.synthM2M's binding walk, up to the first binding it cannot expand yet (a local colliding
     *  with a declared property, an explosion, an enumeration transformer); no {@code ~src} expands nothing. */
    private static void m2m(ClassMapping.Pure pcm, ResolvedMapping md, ModelBuilder model) {
        // a property's enumeration mapping is one the mapping or its includes hold, by its id (legend-engine's
        // "Can't find enumeration mapping"). The transformer itself is a gap of lite's, refused when a query needs
        // the set; the name was let through until 2026-12-19 (legend-engine's own compile tests, testMappingIncludes)
        for (ClassMapping.Pure.PropertyBinding pb : pcm.propertyBindings()) {
            String id = pb.enumMappingId();
            if (id != null && md.enumerationMappingsWithIncludes().stream()
                    .noneMatch(em -> id.equals(com.legend.model.SetId.of(em.mappingId(), em.enumName())))) {
                throw new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.MISSING,
                        List.of("enumeration mapping", id), md.qualifiedName());
            }
        }
        if (pcm.sourceClass() == null) {
            return;
        }
        ClassDefinition tgt = MissProbe.knownMiss(model.knowledge().hierarchyClass(pcm.className()));
        for (ClassMapping.Pure.PropertyBinding pb : pcm.propertyBindings()) {
            if (pb.local()) {
                // M2mRouteGuards.localField's collision: a gap of lite's (legend-engine compiles it)
                if (tgt != null && model.knowledge().propertyType(tgt, pb.propertyName()) != null) {
                    return;
                }
                continue;
            }
            if (pb.explode() || pb.enumMappingId() != null) {
                return;
            }
            String undeclared = M2mRouteGuards.undeclaredBinding(pb, tgt, md,
                    b -> model.knowledge().propertyType(tgt, b) != null);
            if (undeclared != null) {
                throw refused(undeclared);
            }
            // a class-typed property whose class no set maps is no name to check: the value passes through as
            // written, and the typer checks its type against the property's where the set's function is typed (on
            // the compile route, as every M2M set's is: the source's object of the property's own class passes, as
            // legend-engine passes it; a value of another type is refused there, as legend-engine refuses it --
            // register m2m-passthrough-refused-at-build)
        }
    }

    /** MappingNormalizer.putRelationCols: a Relation set's columns, its inline and embedded blocks. */
    private static void relationColumns(List<ClassMapping.RelationFunction.Col> cols, String owner,
            ResolvedMapping md, ModelBuilder model, Set<String> splicing) {
        for (ClassMapping.RelationFunction.Col c : cols) {
            if (c.local()) {
                continue;
            }
            if (c.inlineSetId() != null) {
                ClassMapping.RelationFunction sibling = null;
                for (ClassMapping cm : md.classMappings()) {
                    if (cm instanceof ClassMapping.RelationFunction rf2
                            && c.inlineSetId().equals(ResolvedMapping.idOf(rf2))) {
                        sibling = rf2;
                        break;
                    }
                }
                if (sibling == null) {
                    throw refused(relationInlineNotARelationSet(c.property(), c.inlineSetId(), md.qualifiedName()));
                }
                // a splice that returns to itself is walked once (the expansion recurses without end there)
                if (splicing.add(c.inlineSetId())) {
                    relationColumns(sibling.columns(), sibling.className(), md, model, splicing);
                    splicing.remove(c.inlineSetId());
                }
                continue;
            }
            if (c.isEmbedded()) {
                ClassDefinition oc = model.knowledge().hierarchyClass(owner)
                        .orElseThrow(() -> refused(relationEmbeddedUnknownOwner(c.property(), owner)));
                if (!(model.knowledge().propertyType(oc, c.property()) instanceof TypeExpression.NameRef nr)) {
                    throw refused(relationEmbeddedNonClass(c.property(), owner));
                }
                relationColumns(c.embedded(), nr.name(), md, model, splicing);
                continue;
            }
            if (c.binding() != null) {
                // a line read through a Binding: legend-engine's rule, as a relational line's; its column is the
                // binding's input, never typed against the property (MappingNormalizer.putRelationCols leaves the
                // property out, lite reading through no Binding yet). An unknown owner or property is refused
                // elsewhere
                ClassDefinition oc = linesClass(owner, model);
                if (oc != null && model.knowledge().propertyType(oc, c.property()) instanceof TypeExpression.NameRef nr) {
                    binding(c.property(), c.binding(), nr, md.qualifiedName(), model);
                }
                continue;
            }
            if (c.enumMappingId() != null) {
                enumMapped(c.property(), c.enumMappingId(), owner, md, model);
            }
        }
    }

    /** An enum-mapped read's mapping, the expansion's own resolution ({@link MappingNormalizer#enumDecode}). */
    private static void enumMapped(String property, @com.legend.base.Nullable String enumMappingId, String owner,
            ResolvedMapping md, ModelBuilder model) {
        if (enumMappingId == null && model.knowledge().hierarchyClass(owner).isEmpty()) {
            // an anonymous reference under an unknown owner: the expansion's own assertion (F7.8), not a refusal
            return;
        }
        String refusal = MappingNormalizer.enumDecode(property, enumMappingId, md, owner, model).refusal();
        if (refusal != null) {
            throw refused(refusal);
        }
    }

    // ====================================================================
    // A relational set: the walks of MappingNormalizer.synthTableBackedParts, emitting nothing
    // ====================================================================

    private static final class RelationalWalk {
        private final ClassMapping.Relational rcm;
        private final LegacyMappingDefinition.@com.legend.base.Nullable TableReference main;
        private final ResolvedMapping md;
        private final ModelBuilder model;
        private final Set<String> mapped;
        /** The set's main relation as the pipeline names it (canonical), and its database. */
        private final @com.legend.base.Nullable String mainTable;
        private final @com.legend.base.Nullable String mainDb;
        /** The properties a routed join reaches (classifyUnionRoutes' input): their chains land where the routes
         *  say (per arm, or from the navigation's route list), in the expansion alone. */
        private Set<String> routedProps = Set.of();

        /** The closure's association lines through joins ({@link MappingReferences#associationLines}). */
        private final Set<AssociationLine> associationLines;

        RelationalWalk(ClassMapping.Relational rcm,
                LegacyMappingDefinition.@com.legend.base.Nullable TableReference main, ResolvedMapping md,
                ModelBuilder model, Set<String> mapped, Set<AssociationLine> associationLines) {
            this.rcm = rcm;
            this.main = main;
            this.md = md;
            this.model = model;
            this.mapped = mapped;
            this.associationLines = associationLines;
            this.mainTable = main == null ? null : MappingNormalizer.canonicalTable(main.table());
            this.mainDb = main == null ? null : main.database();
        }

        /** {@link MappingReferences#filterJoinFromItsTable}: the filter's chain, each hop from
         *  the table it has reached. */
        void filterChainFromItsTable(FilterMapping.JoinMediated jm) {
            chain(jm.joins(), jm.sourceDb(), null, mainTable, true, true);
        }

        /** {@link MappingReferences#associationChainsFromTheirTables}: an association line's chain, each hop from
         *  the table it has reached, the first from this set's. */
        void associationChainFromItsTable(PropertyMapping.Join line) {
            chain(line.joins(), line.database(), line.propertyName(), mainTable, true, true);
        }

        /** Whether {@code j} is a line of an association mapping of the closure, which the expansion's view injects
         *  into its source set (AssociationSynthesis.injectMultiHopAssociationPMs). */
        private boolean associationLine(PropertyMapping.Join j) {
            return associationLines.contains(new AssociationLine(j.propertyName(), j.joins()));
        }

        void run() {
            // an (INNER) ~filter's row-exploding source comes first (JoinChainEmission.innerFilteredSource): its
            // chain from the main table as written, its filter, its main table
            if (rcm.filter() instanceof FilterMapping.JoinMediated inner && inner.joinType() != null) {
                chain(inner.joins(), inner.sourceDb(), null, main == null ? null : main.table(), true, true);
                filter(inner);
                if (main != null && model.findView(main.database(), main.table()).isEmpty()
                        && model.knowledge().table(main.database(), main.table()).isEmpty()) {
                    throw refused(innerMainTableNotFound(main.table(), main.database(), rcm.className(),
                            md.qualifiedName()));
                }
            }
            // the routed joins, collected as classifyUnionRoutes collects them: an Inline splice that returns to
            // itself is refused there; a property routed under two owners is a gap of lite's, where the expansion
            // stops this set
            Map<String, List<PropertyMapping.Join>> routed = new LinkedHashMap<>();
            try {
                UnionSynthesis.collectRoutedJoins(rcm.propertyMappings(), rcm.className(), md, model, routed,
                        new LinkedHashMap<>());
            } catch (NotImplementedException gap) {
                return;
            }
            routedProps = routed.keySet();
            // pass 1: the structural chains
            for (PropertyMapping pm : rcm.propertyMappings()) {
                structural(pm, rcm.className(), new HashSet<>());
            }
            // pass 2: the navigations in expressions and terminals, ~groupBy keys, a direct ~filter's condition.
            // A property mapping's are from the table, as legend-pure refuses them otherwise; a ~groupBy key's it
            // compiles (the probe g1, 2026-12-18); a store filter's are not probed, and keep main's answer
            List<JoinChainEmission.JoinNavSpec> nested = new ArrayList<>();
            JoinChainEmission.collectJoinNavigationsInPms(rcm.propertyMappings(), nested, md);
            int ofProperties = nested.size();
            for (RelationalOperation key : rcm.groupBy()) {
                JoinChainEmission.collectJoinNavigations(key, nested);
            }
            DatabaseDefinition.FilterDefinition direct = null;
            String directDb = null;
            if (rcm.filter() instanceof FilterMapping.Direct d) {
                directDb = switch (d.filter()) {
                    case FilterPointer.Cross c -> c.db();
                    case FilterPointer.Local l -> mainDb;
                };
                // a filter the database lacks is refused below, by its name (the miss is the answer here)
                direct = directDb == null ? null : MissProbe.knownMiss(model.findFilter(directDb, d.filter().name()));
                if (direct != null) {
                    JoinChainEmission.collectJoinNavigations(direct.condition(), nested);
                }
            }
            for (int i = 0; i < nested.size(); i++) {
                JoinChainEmission.JoinNavSpec spec = nested.get(i);
                chain(spec.chain(), spec.chainDb(), null, mainTable, true, i < ofProperties);
            }
            // pass 3: a join-mediated ~filter's chain. That it starts at the set's table is legend-pure's rule
            // alone (legend-engine compiles the probe j1): an edition's check, filterJoinFromItsTable
            if (rcm.filter() instanceof FilterMapping.JoinMediated jm && jm.joinType() == null) {
                chain(jm.joins(), jm.sourceDb(), null, mainTable, true, false);
            }
            // the ~filter (applyFilter); a direct one's condition is translated with no join target
            if (rcm.filter() instanceof FilterMapping.Direct d && directDb != null) {
                if (direct == null) {
                    throw refused(filterNotFound(d.filter().name(), directDb, rcm.className(), md.qualifiedName()));
                }
                directFilterTarget(direct, directDb);
            }
            if (rcm.filter() instanceof FilterMapping.JoinMediated jm && jm.joinType() == null) {
                filter(jm);
            }
            if (!rcm.groupBy().isEmpty()) {
                // ~groupBy (GroupBySynthesis.applyGroupBy): the keys and the aggregates' selectors are translated
                // with no join target; the properties read the grouped row
                for (RelationalOperation key : rcm.groupBy()) {
                    noTarget(key);
                }
                for (PropertyMapping pm : rcm.propertyMappings()) {
                    if (GroupBySynthesis.isAggregatePm(pm)
                            && ((PropertyMapping.Expression) pm).expression()
                                    instanceof RelationalOperation.FunctionCall fc
                            && fc.args().size() == 1) {
                        noTarget(fc.args().get(0));
                    }
                }
                return;
            }
            // the terminal: each property's value (translatePmToField)
            for (PropertyMapping pm : rcm.propertyMappings()) {
                terminal(pm, rcm.className(), new LinkedHashSet<>());
            }
        }

        /** A join-mediated ~filter's filter (applyJoinMediatedFilter, innerFilteredSource). */
        private void filter(FilterMapping.JoinMediated jm) {
            String db = switch (jm.filter()) {
                case FilterPointer.Cross c -> c.db();
                case FilterPointer.Local l -> jm.sourceDb();
            };
            if (db != null && model.findFilter(db, jm.filter().name()).isEmpty()) {
                throw refused(filterNotFound(jm.filter().name(), db, rcm.className(), md.qualifiedName()));
            }
        }

        /** A direct ~filter's condition as applyDirectFilter translates it: through the set's view frame, or with
         *  a view's columns read through to their expressions. */
        private void directFilterTarget(DatabaseDefinition.FilterDefinition fd, String filterDb) {
            if (mainDb == null || mainTable == null) {
                return;
            }
            RelationalOperation condition;
            try {
                condition = model.findView(mainDb, mainTable).isPresent()
                        ? ViewRelation.frameRewriteIfView(fd.condition(), mainDb, mainTable, md, model)
                        : ViewRelation.inlineViewRefs(fd.condition(), filterDb, model);
            } catch (NotImplementedException gap) {
                return;
            }
            noTarget(condition);
        }

        /**
         * One join chain as JoinChainEmission.emitJoinChain walks it: each hop's join, looked up in the hop's
         * database (its own, else the chain's, else the set's main table's); and, while the chain runs through
         * tables only, each hop's landing by the expansion's own {@link MappingNormalizer#determineTargetTable} on
         * the same condition and source table (a self-join with no {@code {target}}). {@code landings}: whether the
         * expansion lands the hops this way (not a routed property's, whose routes land them; not where it meets a
         * gap first). {@code fromTable}: whether legend-pure refuses a hop that does not read the table the chain
         * has reached: a property mapping's own chain (its validator, {@code JoinTreeNodeValidation}), one inside a
         * function and a class mapping's filter's (its processor,
         * {@code RelationalOperationElementProcessor.findAliasForJoinTreeNode}); not a {@code ~groupBy} key's.
         */
        private void chain(List<JoinChainElement> hops, @com.legend.base.Nullable String chainDb,
                @com.legend.base.Nullable String property, @com.legend.base.Nullable String source,
                boolean landings, boolean fromTable) {
            String prev = source;
            boolean exact = landings && prev != null;
            for (int i = 0; i < hops.size(); i++) {
                JoinChainElement hop = hops.get(i);
                String hopDb = hop.databaseName() != null ? hop.databaseName()
                        : (chainDb != null ? chainDb : mainDb);
                if (hopDb == null) {
                    return;     // no database to look in: the set has no main table, a gap the expansion meets first
                }
                String db = hopDb;
                DatabaseDefinition.JoinDefinition jd = model.findJoin(db, hop.joinName())
                        .orElseThrow(() -> refused(joinNotFound(hop.joinName(), db, property, md.qualifiedName())));
                if (exact) {
                    prev = landing(jd.operation(), java.util.Objects.requireNonNull(prev), hopDb, hop.joinName(),
                            property, i, fromTable);
                    exact = prev != null;
                }
            }
        }

        /** Where hop {@code i} lands, as hopTarget decides it when no view is in reach (null otherwise: the view
         *  resolution decides there, resolveViewRefsInJoin and plainClassViewCond), or null when the expansion meets
         *  a gap first (a join navigation in the condition, a join over several tables). */
        private @com.legend.base.Nullable String landing(RelationalOperation condition, String prev, String hopDb,
                String join, @com.legend.base.Nullable String property, int i, boolean fromTable) {
            if (model.findView(hopDb, prev).isPresent() || namesAView(condition, hopDb)) {
                return null;
            }
            try {
                // emitJoinChain collects the condition's tables first
                Set<String> tables = new LinkedHashSet<>();
                RelOpTranslator.collectTablesIn(condition, tables, true);
                // a hop's join reads the table the chain has reached: the set's own for the first, the one before's
                // landing for each next (legend-pure refuses one that does not, its validator for a property
                // mapping's own chain and its processor for one inside a function or a filter; legend-engine's
                // HelperRelationalBuilder refuses it but in a class mapping's filter; until 2026-12-18 lite took it
                // for a join over several tables, a gap)
                if (fromTable && !tables.contains(prev)) {
                    throw refused(joinNotFromTable(join, prev, property, md.qualifiedName()));
                }
                return MappingNormalizer.determineTargetTable(condition, prev, join,
                        property == null ? "<nested>" : property, i + 1, ViewRelation.owner(md, hopDb), true);
            } catch (NotImplementedException gap) {
                return null;
            }
        }

        /** Whether a column reference of {@code condition} names a view, by any spelling the hop's view
         *  resolution looks it up by. */
        private boolean namesAView(RelationalOperation condition, String hopDb) {
            for (RelationalOperation o : condition.descendants()) {
                if (o instanceof RelationalOperation.ColumnRef cr) {
                    String db = cr.databaseName() != null && !cr.databaseName().isEmpty() ? cr.databaseName() : hopDb;
                    String canonical = MappingNormalizer.canonicalTable(cr.table());
                    if (model.findView(db, cr.table()).isPresent() || model.findView(db, canonical).isPresent()
                            || model.findView(hopDb, cr.table()).isPresent()
                            || model.findView(hopDb, canonical).isPresent()) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** Pass 1 (JoinChainEmission.emitHopsForStructuralPm): the chains a property mapping emits, descending
         *  where the expansion descends. */
        private void structural(PropertyMapping pm, String owner, Set<String> splicing) {
            switch (pm) {
                // a line an association mapping injected: that its chain starts at the set's table is legend-pure's
                // rule alone, an edition's check (associationChainsFromTheirTables)
                case PropertyMapping.Join j -> chain(j.joins(), j.database(), j.propertyName(), mainTable,
                        !routedProps.contains(j.propertyName()), !associationLine(j));
                case PropertyMapping.JoinTerminalColumn jtc ->
                        chain(jtc.joins(), jtc.database(), null, mainTable, true, true);
                case PropertyMapping.LocalProperty lp -> structural(lp.body(), owner, splicing);
                case PropertyMapping.OtherwiseEmbedded oe -> otherwise(oe, owner, splicing);
                case PropertyMapping.Embedded emb -> {
                    ClassDefinition oc = MissProbe.knownMiss(model.knowledge().hierarchyClass(owner));
                    if (model.knowledge().propertyType(oc, emb.propertyName()) instanceof TypeExpression.NameRef nr) {
                        for (PropertyMapping sub : emb.propertyMappings()) {
                            structural(sub, nr.name(), splicing);
                        }
                    }
                }
                case PropertyMapping.InlineEmbedded ie -> {
                    ClassMapping.Relational referenced = ownRelational(ie.setId());
                    ClassDefinition oc = MissProbe.knownMiss(model.knowledge().hierarchyClass(owner));
                    if (referenced != null
                            && model.knowledge().propertyType(oc, ie.propertyName()) instanceof TypeExpression.NameRef
                            && splicing.add(ie.setId())) {
                        for (PropertyMapping sub : referenced.propertyMappings()) {
                            structural(sub, referenced.className(), splicing);
                        }
                        splicing.remove(ie.setId());
                    }
                }
                default -> {
                }
            }
        }

        /** JoinChainEmission.emitOtherwiseEmbeddedHop, then the partial's own structural hops. */
        private void otherwise(PropertyMapping.OtherwiseEmbedded oe, String owner, Set<String> splicing) {
            if (!(oe.fallback() instanceof PropertyMapping.Join fallback)) {
                return;     // a fallback other than a join: a gap of lite's, where the expansion stops this set
            }
            ClassDefinition oc = model.knowledge().hierarchyClass(owner)
                    .orElseThrow(() -> refused(otherwiseUnknownOwner(oe.propertyName(), owner, md.qualifiedName())));
            if (!(model.knowledge().propertyType(oc, oe.propertyName()) instanceof TypeExpression.NameRef nr)) {
                throw refused(otherwiseNonClass(oe.propertyName(), md.qualifiedName()));
            }
            // the fallback is a pinned route (its routes land it); an unmapped target is a gap of lite's met before
            // its chain: its joins are names still
            chain(fallback.joins(), fallback.database(), oe.propertyName(), mainTable,
                    !routedProps.contains(oe.propertyName()) && mapped.contains(nr.name()), true);
            for (PropertyMapping sub : oe.embedded()) {
                structural(sub, nr.name(), splicing);
            }
        }

        /** The terminal (MappingNormalizer.translatePmToField): what each property's value reads. */
        private void terminal(PropertyMapping pm, String owner, Set<String> inlineStack) {
            switch (pm) {
                case PropertyMapping.EnumeratedExpression ee -> {
                    noTarget(ee.expression());
                    enumMapped(ee.propertyName(), ee.enumMappingId(), owner, md, model);
                }
                case PropertyMapping.EnumeratedColumn ec ->
                        enumMapped(ec.propertyName(), ec.enumMappingId(), owner, md, model);
                case PropertyMapping.Expression e -> noTarget(e.expression());
                case PropertyMapping.JoinTerminalColumn jtc -> {
                    noTarget(jtc.terminalColumn());
                    if (jtc.enumMapped()) {
                        enumMapped(jtc.propertyName(), jtc.enumMappingId(), owner, md, model);
                    }
                }
                case PropertyMapping.LocalProperty lp -> terminal(lp.body(), owner, inlineStack);
                case PropertyMapping.Embedded emb ->
                        embedded(emb.propertyName(), emb.propertyMappings(), owner, null, inlineStack);
                case PropertyMapping.OtherwiseEmbedded oe ->
                        embedded(oe.propertyName(), oe.embedded(), owner, null, inlineStack);
                case PropertyMapping.InlineEmbedded ie -> inline(ie, owner, inlineStack);
                case PropertyMapping.Column ignored -> {
                }
                case PropertyMapping.Join ignored -> {
                }
            }
        }

        /** MappingNormalizer.materializeEmbedded. */
        private void embedded(String property, List<PropertyMapping> subs, String owner,
                @com.legend.base.Nullable String innerOverride, Set<String> inlineStack) {
            ClassDefinition oc = model.knowledge().hierarchyClass(owner)
                    .orElseThrow(() -> refused(embeddedUnknownOwner(property, owner, md.qualifiedName())));
            String inner = innerOverride != null ? innerOverride
                    : model.knowledge().propertyType(oc, property) instanceof TypeExpression.NameRef nr
                            ? nr.name() : null;
            if (inner == null) {
                throw refused(embeddedNonClass(property, owner, md.qualifiedName()));
            }
            for (PropertyMapping sub : subs) {
                terminal(sub, inner, inlineStack);
            }
        }

        /** MappingNormalizer.materializeInlineEmbedded: the referenced set, exactly one across the include
         *  closure, of the declared class or a subclass, never splicing itself. */
        private void inline(PropertyMapping.InlineEmbedded ie, String owner, Set<String> inlineStack) {
            List<ClassMapping.Relational> matches = new ArrayList<>();
            for (LegacyMappingDefinition m : md.closure()) {
                for (ClassMapping cm : m.classMappings()) {
                    if (cm instanceof ClassMapping.Relational r
                            && java.util.Objects.equals(ResolvedMapping.idOf(r), ie.setId())) {
                        matches.add(r);
                    }
                }
            }
            if (matches.isEmpty()) {
                throw refused(inlineUnknownSet(ie.propertyName(), ie.setId(), md.qualifiedName()));
            }
            if (matches.size() > 1) {
                throw refused(inlineAmbiguousSet(ie.propertyName(), ie.setId(), matches.size(),
                        matches.stream().map(ClassMapping::className).distinct().toList(), md.qualifiedName()));
            }
            ClassMapping.Relational referenced = matches.get(0);
            ClassDefinition oc = MissProbe.knownMiss(model.knowledge().hierarchyClass(owner));
            if (model.knowledge().propertyType(oc, ie.propertyName()) instanceof TypeExpression.NameRef dn
                    && !model.knowledge().isSubtype(referenced.className(), dn.name())) {
                throw refused(inlineNotSubtype(ie.propertyName(), ie.setId(), referenced.className(), dn.name(),
                        md.qualifiedName()));
            }
            if (!inlineStack.add(ie.setId())) {
                throw refused(inlineCycle(ie.setId(), ie.propertyName(), owner, inlineStack, md.qualifiedName()));
            }
            try {
                embedded(ie.propertyName(), referenced.propertyMappings(), owner, referenced.className(),
                        inlineStack);
            } finally {
                inlineStack.remove(ie.setId());
            }
        }

        /** A relational operation translated with no join target (RelOpTranslator.translate): no {@code {target}}
         *  in it, a join navigation's terminal included. */
        private void noTarget(RelationalOperation op) {
            for (RelationalOperation o : op.descendants()) {
                if (o instanceof RelationalOperation.TargetColumnRef t) {
                    throw refused(targetOutsideJoin(t.column()));
                }
            }
        }

        /** The first of this mapping's own Relational sets with id {@code setId} (the structural walks' rule). */
        private ClassMapping.@com.legend.base.Nullable Relational ownRelational(String setId) {
            for (ClassMapping cm : md.classMappings()) {
                if (cm instanceof ClassMapping.Relational r2
                        && java.util.Objects.equals(ResolvedMapping.idOf(r2), setId)) {
                    return r2;
                }
            }
            return null;
        }
    }

    // ====================================================================
    // An association mapping, as AssociationSynthesis.synthesizeAssociationMapping reads it
    // ====================================================================

    /**
     * The first refusal of {@code am}: its association resolves, for every kind, before the kind dispatch (the
     * pre-pass's own refusal of a Relational one, {@code ImplicitInheritance.implicitOpsForRoutedTargets}, in
     * legend-engine's words); then the kind's own steps.
     */
    static void checkAssociation(AssociationMapping am, ResolvedMapping md, ModelBuilder model) {
        AssociationDefinition ad = AssociationSynthesis.resolveAssociation(model, md, am)
                .orElseThrow(() -> new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.MISSING,
                        List.of("association", am.associationName())));
        switch (am) {
            case AssociationMapping.Relational rel -> predicate(rel, ad, md, model);
            case AssociationMapping.Cross xs -> {
                // synthesizeXStoreMapping / XStorePureEnds.synthesize: the same lines, either route
                if (xs.propertyMappings2().isEmpty()) {
                    throw refused(xstoreNoLines(xs.associationName(), md.qualifiedName()));
                }
                for (AssociationMapping.Cross.XStoreProperty line : xs.propertyMappings2()) {
                    if (!line.propertyName().equals(ad.property1().propertyName())
                            && !line.propertyName().equals(ad.property2().propertyName())) {
                        throw refused(xstoreLineMatchesNeitherEnd(line.propertyName(), xs.associationName(),
                                md.qualifiedName()));
                    }
                    // a line that names its sets names class mappings of the mapping or its includes, the source's
                    // first (legend-engine's PropertyMappingBuilder, "Can't find class mapping"; legend-pure: "Unable
                    // to find source class mapping (id:p1)"). The sets as written, a ServiceStore's or a merge
                    // Operation's among them, which the model does not keep. Let through until 2026-12-19, the ids
                    // never read (legend-engine's own compile tests, testCrossStoreMappingWithLocalProperties)
                    for (String id : new String[] {line.sourceSetId(), line.targetSetId()}) {
                        if (id != null && !written(md, id)) {
                            throw new ModelException(LegendCompileException.Phase.MAPPING,
                                    CompileKind.MISSING_CLASS_MAPPING, List.of(id, md.qualifiedName()),
                                    md.qualifiedName());
                        }
                    }
                }
            }
            case AssociationMapping.ModelJoin ignored -> {
            }
        }
    }

    /** Whether {@code md} or a mapping it includes writes a class mapping of the id {@code id}, kept by the model or
     *  not. */
    private static boolean written(ResolvedMapping md, String id) {
        for (LegacyMappingDefinition mapping : md.closure()) {
            for (LegacyMappingDefinition.WrittenSet set : mapping.writtenSets()) {
                if (id.equals(set.id())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether an association mapping's line names {@code end}: by its name, or by its edge point where the end's
     *  class is milestoned ({@code firmAllVersions}), as legend-engine finds it
     *  ({@code HelperRelationalBuilder.resolvePropertyForRelationalPropertyMapping}). */
    private static boolean namesEnd(String line, AssociationDefinition.AssociationEndDefinition end,
            ModelBuilder model) {
        if (line.equals(end.propertyName())) {
            return true;
        }
        String target = TypeExpression.rawClassName(end.targetClass());
        return target != null && line.equals(end.propertyName() + MilestoningFacts.EDGE_POINT)
                && milestoned(target, model);
    }

    /** The predicate path's steps over the FIRST line (a multi-hop or routed line's joins are the injected ends',
     *  checked on the sets that receive them), stopping where it withholds the predicate. */
    private static void predicate(AssociationMapping.Relational rel, AssociationDefinition ad, ResolvedMapping md,
            ModelBuilder model) {
        String name = rel.associationName();
        if (rel.propertyMappings().isEmpty()) {
            throw refused(associationNoPropertyMappings(name, md.qualifiedName()));
        }
        // every line names an end of the association (legend-engine's "Can't find property 'x' in association";
        // legend-pure: "The property 'x' is unknown in the Element"); let through until 2026-12-19, the line never
        // read (legend-engine's own compile tests, testFaultyRelationalMapping)
        for (AssociationPropertyMapping line : rel.propertyMappings()) {
            String property = line.body().propertyName();
            if (!namesEnd(property, ad.property1(), model) && !namesEnd(property, ad.property2(), model)) {
                throw new ModelException(LegendCompileException.Phase.MAPPING,
                        CompileKind.MISSING_ASSOCIATION_PROPERTY, List.of(property, ad.qualifiedName()),
                        md.qualifiedName());
            }
        }
        firstLine(rel, ad, md, model, name);
        // every line's joins are names the mapping writes, each bound to its join as legend-engine binds them ("Can't
        // find join"), though the predicate reads the first line's alone (the audit of PR #323, M2)
        for (AssociationPropertyMapping line : rel.propertyMappings()) {
            if (line.body() instanceof PropertyMapping.Join lineJoin) {
                for (JoinChainElement hop : lineJoin.joins()) {
                    String db = hop.databaseName() != null ? hop.databaseName() : lineJoin.database();
                    if (model.findJoin(db, hop.joinName()).isEmpty()) {
                        throw refused(associationJoinNotFound(hop.joinName(), db, name, md.qualifiedName()));
                    }
                }
            }
        }
    }

    /** The predicate's own steps over the first line. */
    private static void firstLine(AssociationMapping.Relational rel, AssociationDefinition ad, ResolvedMapping md,
            ModelBuilder model, String name) {
        AssociationPropertyMapping first = rel.propertyMappings().get(0);
        if (!(first.body() instanceof PropertyMapping.Join join) || join.joins().size() >= 2) {
            return;
        }
        AssociationSynthesis.OwnAnchors anchors = AssociationSynthesis.lineAnchors(md, ad, first, join, model);
        if (anchors.a() == null && anchors.b() == null) {
            return;     // withheld: neither end has a table to anchor on
        }
        if (anchors.a() == null || anchors.b() == null) {
            // endAnchors derives the missing end from the join (and the predicate reads that join again, found)
            if (join.joins().size() == 1) {
                JoinChainElement hop = join.joins().get(0);
                String db = hop.databaseName() != null ? hop.databaseName() : join.database();
                if (model.findJoin(db, hop.joinName()).isEmpty()) {
                    throw refused(associationAnchorJoinNotFound(hop.joinName(), db, md.qualifiedName()));
                }
            }
            return;
        }
        String classA = ad.property1().targetClassFqn();
        String classB = ad.property2().targetClassFqn();
        if (md.unionOf(classA) != null || md.inheritanceOf(classA) != null
                || md.unionOf(classB) != null || md.inheritanceOf(classB) != null) {
            return;     // withheld: an operation-mapped end
        }
        if (join.joins().isEmpty()) {
            throw refused(associationEmptyJoinChain(name, md.qualifiedName()));
        }
        JoinChainElement hop = join.joins().get(0);
        String hopDb = hop.databaseName() != null ? hop.databaseName() : join.database();
        if (model.findJoin(hopDb, hop.joinName()).isEmpty()) {
            throw refused(associationJoinNotFound(hop.joinName(), hopDb, name, md.qualifiedName()));
        }
    }

    // ====================================================================
    // The columns a set's property mappings read (new in the record: before, only typing the class function found
    // an unknown one, on the compile route alone; legend-engine refuses it at compile, "Can't find column")
    // ====================================================================

    /** The first column {@code cm}'s property mappings read that its table or view does not declare. */
    static void checkColumns(ClassMapping cm, ModelBuilder model, String mapping, boolean aggregateViews) {
        if (!(cm instanceof ClassMapping.Relational rcm)) {
            return;
        }
        columnsOf(rcm, model, mapping);
        if (aggregateViews && rcm.aggregation() != null) {
            for (ClassMapping.AggregateView view : rcm.aggregation().views()) {
                columnsOf(view.set(), model, mapping);
            }
        }
    }

    private static void columnsOf(ClassMapping.Relational rcm, ModelBuilder model, String mapping) {
        if (rcm.sourceUrl() != null) {
            return;
        }
        // an expression's column written without a database reads the set's main table's (the door elides it there)
        LegacyMappingDefinition.TableReference main = rcm.mainTable() != null ? rcm.mainTable()
                : MappingNormalizer.inferMainTableQuiet(rcm);
        String mainDb = main == null ? null : main.database();
        for (PropertyMapping pm : rcm.propertyMappings()) {
            columns(pm, mainDb, model, mapping);
        }
        // the clauses' columns too, which legend-engine resolves as a property mapping's (the audit of PR #323, M3)
        for (RelationalOperation key : rcm.groupBy()) {
            operation("~groupBy", key, mainDb, model, mapping);
        }
        for (RelationalOperation key : rcm.primaryKey()) {
            operation("~primaryKey", key, mainDb, model, mapping);
        }
    }

    private static void columns(PropertyMapping pm, @com.legend.base.Nullable String mainDb, ModelBuilder model,
            String mapping) {
        switch (pm) {
            case PropertyMapping.Column c -> column(c.propertyName(), c.database(), c.table(), c.column(), model,
                    mapping);
            case PropertyMapping.EnumeratedColumn ec -> column(ec.propertyName(), ec.database(), ec.table(),
                    ec.column(), model, mapping);
            case PropertyMapping.Expression e -> operation(e.propertyName(), e.expression(), mainDb, model, mapping);
            case PropertyMapping.EnumeratedExpression ee ->
                    operation(ee.propertyName(), ee.expression(), mainDb, model, mapping);
            case PropertyMapping.JoinTerminalColumn jtc ->
                    operation(jtc.propertyName(), jtc.terminalColumn(), jtc.database(), model, mapping);
            case PropertyMapping.LocalProperty lp -> columns(lp.body(), mainDb, model, mapping);
            case PropertyMapping.Embedded emb -> {
                for (PropertyMapping sub : emb.propertyMappings()) {
                    columns(sub, mainDb, model, mapping);
                }
            }
            case PropertyMapping.OtherwiseEmbedded oe -> {
                for (PropertyMapping sub : oe.embedded()) {
                    columns(sub, mainDb, model, mapping);
                }
            }
            // a join reads no column; an Inline splice reads the referenced set's, checked as that set's
            case PropertyMapping.Join ignored -> {
            }
            case PropertyMapping.InlineEmbedded ignored -> {
            }
        }
    }

    /** An operation a set writes: the columns it reads, then legend-engine's rules of an array operation
     *  ({@link com.legend.compiler.RelationalArrayRules}), which read a column's declared type. */
    private static void operation(String property, RelationalOperation op, @com.legend.base.Nullable String db,
            ModelBuilder model, String mapping) {
        columnRefs(property, op, db, model, mapping);
        com.legend.compiler.RelationalArrayRules.check(op, db, model);
    }

    /** Every column an operation reads, a join navigation's terminal among them: the terminal is read in the
     *  joined relation, whose table it writes, in the navigation's database or the operation's. */
    private static void columnRefs(String property, RelationalOperation op, @com.legend.base.Nullable String db,
            ModelBuilder model, String mapping) {
        if (op instanceof RelationalOperation.ColumnRef cr) {
            String crDb = cr.databaseName() != null && !cr.databaseName().isEmpty() ? cr.databaseName() : db;
            if (crDb != null) {
                column(property, crDb, cr.table(), cr.column(), model, mapping);
            }
            return;
        }
        if (op instanceof RelationalOperation.JoinNavigation nav) {
            // its terminal is read in the joined relation, whose table it writes: checked there (the audit of PR #323,
            // M3: an unknown column behind a join was found only by typing the class function, on the compile route)
            if (nav.terminal() != null) {
                String navDb = nav.databaseName() != null && !nav.databaseName().isEmpty() ? nav.databaseName() : db;
                columnRefs(property, nav.terminal(), navDb, model, mapping);
            }
            return;
        }
        for (RelationalOperation child : op.children()) {
            columnRefs(property, child, db, model, mapping);
        }
    }

    /** {@code column} of {@code table} in {@code db}: a view's declared column (case aside, as the frame reads a
     *  view's row), else the table's, through the database's includes. */
    private static void column(String property, String db, String table, String column, ModelBuilder model,
            String mapping) {
        java.util.Optional<DatabaseDefinition.ViewDefinition> view =
                model.findView(db, MappingNormalizer.canonicalTable(table));
        if (view.isPresent()) {
            for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.get().columnMappings()) {
                if (vc.name().equalsIgnoreCase(column)) {
                    return;
                }
            }
            throw unknown("column", column);
        }
        if (model.findDatabase(db).isEmpty()) {
            // the database itself is missing: said so, in legend-engine's words for a mapping's table reference
            // (HelperRelationalBuilder.getDatabase), as the typer's TableReferenceChecker says it of a body's
            throw new ModelException(LegendCompileException.Phase.MODEL, CompileKind.MISSING, List.of("database", db));
        }
        DatabaseDefinition.TableDefinition td = model.knowledge().table(db, table)
                .orElseThrow(() -> unknown("table", table));
        for (DatabaseDefinition.ColumnDefinition cd : td.columns()) {
            if (cd.name().equals(column)) {
                return;
            }
        }
        throw unknown("column", column);
    }

    /** A table or column the mapping reads that its store does not declare: the model's reference error, as an
     *  unknown property is ({@link MappingValidation}), a typed record in legend-engine's words ("Can't find column
     *  'X'", the record's probe unknown-column.pure), which the record's position places at the mapping. */
    private static ModelException unknown(String noun, String name) {
        return new ModelException(LegendCompileException.Phase.MODEL, CompileKind.MISSING, List.of(noun, name));
    }
}
