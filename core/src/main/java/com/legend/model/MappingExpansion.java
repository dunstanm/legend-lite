// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import java.util.List;
import java.util.Objects;

/**
 * A legacy mapping's EXPANSION, run when it is first needed (the normalizer on demand,
 * {@code docs/designs/2026-12-16-normalizer-on-demand.md}). Phase E checks every mapping's record on every route and
 * leaves the expansion -- the compiled binding table and the functions that realize the mapping's sets and
 * associations -- to the model's index, which runs it at the first lookup that needs it (a query planned through the
 * mapping, a listing of every function). A model whose queries read one mapping expands that one (and what it reads),
 * and a route that reads no mapping expands none.
 *
 * <p>The expansion is lowering only: it raises no model error, because the record refused every model it would refuse
 * (phase E's pre-pass). Where lite cannot write a set or an association yet, its function says so when it is compiled,
 * and a query that needs it is refused; where it cannot expand the mapping at all, {@link #expand} throws the gap, and
 * the index refuses the mapping when it is used.
 *
 * <p>Its result is a function of the model alone, so the index runs it at most once a model.
 */
public interface MappingExpansion {

    /** The mapping's path. */
    String mappingFqn();

    /** The classes the mapping's sets map, in declaration order: names its record carries, which phase F checks are
     *  types and classes while the expansion waits (the compiled binding table, which phase F checks of an expanded
     *  mapping, is not written yet). */
    List<String> mappedClasses();

    /** The stores its includes substitute, each original and replacement in declaration order, which phase F checks
     *  are stores while the expansion waits. */
    List<String> substitutedStores();

    /** The mapping expanded: its compiled binding table, and the functions realizing it with their names resolved,
     *  in the order phase E lifted them. */
    Expanded expand();

    /** What an expansion produces. */
    record Expanded(MappingDefinition mapping, List<FunctionDefinition> functions) {
        public Expanded {
            Objects.requireNonNull(mapping, "mapping");
            functions = List.copyOf(functions);
        }
    }

    /**
     * The mapping's functions written in the user's Pure, for a compile check that types them without expanding the
     * mapping (the normalizer on demand, the design's amendment of 2026-12-18,
     * {@code docs/designs/2026-12-16-normalizer-on-demand.md}): the function {@link #expand} answers for each set and
     * association whose code is the user's Pure -- an M2M set, a relation-function set, an association joined over
     * Pure -- never indexed, and expanding nothing. A relational set, a union or an inheritance of sets, and an
     * association mapped through joins are written in the relational language: their names are the record's, checked
     * where the model is built, and their functions are typed when a query first reads them, or by a check that
     * expands the mapping.
     */
    List<FunctionDefinition> functionsOfPure();

    /**
     * The mapping's first refusal under LEGEND-PURE'S STRUCTURE RULES for a relational mapping, over the mapping as
     * it is written, or null: a property mapped once; an enumeration property mapped through an enumeration mapping;
     * a data type's property on no bare join; a class's property by a join; a class mapping's filter's join from
     * its table. legend-engine compiles a mapping that breaks them, so they are no part of the model's build: the
     * record answers when it is asked, and takes nothing from who asks. The type-checker asks, where its edition's
     * compile check holds them (the compile check by edition, the design's amendment of 2026-12-18).
     */
    @com.legend.base.Nullable Refusal structure();

    /** A mapping's refusal, and the class whose mapping it is of. */
    record Refusal(String mappedClass, RuntimeException failure) {
        public Refusal {
            Objects.requireNonNull(mappedClass, "mappedClass");
            Objects.requireNonNull(failure, "failure");
        }
    }

    /**
     * Each property an M2M set of the mapping maps (its own sets, in order), as legend-engine's third pass checks it
     * (ClassMappingThirdPassBuilder at the pin), over the mapping as it is written, expanding nothing: the type-checker
     * types each expression and compares it ({@code compiler.spec.M2mChecks}), on every edition but where
     * {@link PropertyTyping#engineOnly()} says legend-pure compiles the case. {@code typedWithoutRefusal} says, of a
     * function's path, whether the compile check typed that function and refused nothing in it: where it says so of
     * the function a set is written as, each property whose value that function takes as written is left out, since
     * typing the function checked the value against its property (its type a subtype of the property's, its
     * multiplicity subsumed: stricter than the third pass's rule, so the rule holds), and the expression is typed
     * once. A set that function typed (with nothing refused) is not listed: its values were checked where they were
     * typed, each handed-on value at its cast (one pass, docs/records/m2m-one-pass-2026-12-21.md); every property of
     * a set no typed function is written for is listed, its program typed by the check.
     */
    List<PropertyTyping> propertyTypings(java.util.function.Predicate<String> typedWithoutRefusal);

    /**
     * A program the type-checker types ({@code SpecCompiler.typeProgram}): {@code statements}, written by a person in
     * a mapping, read with each of {@code parameters} in scope at its declared type and multiplicity, each of
     * {@code derived} at the type of the values another program gives; {@code reads} names, of a parameter, each
     * property that another of the parameters stands for. Stated as data: no Pure is built around the statements to
     * say what they read, and none of them is re-written.
     */
    record Program(List<FunctionDefinition.ParameterDefinition> parameters, List<Derived> derived,
            java.util.Map<String, java.util.Map<String, String>> reads,
            List<com.legend.protocol.spec.ValueSpecification> statements) {
        public Program {
            parameters = List.copyOf(parameters);
            derived = List.copyOf(derived);
            reads = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(reads));
            statements = List.copyOf(statements);
        }

        /** {@code statements} over {@code parameters} alone. */
        public Program(List<FunctionDefinition.ParameterDefinition> parameters,
                List<com.legend.protocol.spec.ValueSpecification> statements) {
            this(parameters, List.of(), java.util.Map.of(), statements);
        }
    }

    /** A variable a program reads that holds the values {@code values} gives, one for each of many instances its
     *  parameters stand for: of {@code values}' type, any number of them. */
    record Derived(String name, Program values) {
        public Derived {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(values, "values");
        }
    }

    /**
     * One M2M property mapping as legend-engine's third pass checks it: {@code program}, the expression over
     * {@code $src} the set's source class (of no parameter where the set declares none), typed by
     * the type-checker; its value is in the class hierarchy of each of {@code types} (a class or an enumeration by
     * path, a primitive by name: the property's type; a class-typed property's, the source class of each set its
     * class mapping resolves to; an enumeration mapping's, the type of its first source value), and its multiplicity
     * is subsumed by {@code multiplicity} (the property's, or [*] where it is exploded). {@code engineOnly}: a case
     * legend-pure compiles (an enumeration mapping's source values, a class mapping that is a union of sets), held on
     * legend-engine's edition and lite's.
     */
    record PropertyTyping(String property, Program program, List<String> types,
            com.legend.protocol.Multiplicity multiplicity, boolean engineOnly) {
        public PropertyTyping {
            Objects.requireNonNull(property, "property");
            Objects.requireNonNull(program, "program");
            types = List.copyOf(types);
            Objects.requireNonNull(multiplicity, "multiplicity");
        }
    }

    /**
     * Each ModelJoin association mapping of the mapping (its own, in order), as legend-engine compiles it
     * (HelperMappingBuilder's processModelJoinAssociationMapping and PropertyMappingBuilder at the pin): its lambda's
     * two parameters paired with the association's ends, by type or by name; then its body as a program for each pair
     * of sets it is compiled over (findAllSetsForClassOrSubtypes: the sets of each end's class or a subtype of it, the
     * mapping's own and its includes'), the parameters typed by the sets' classes and each set's local properties read
     * as values of their declared types. The type-checker types each program, a Boolean[1]
     * ({@code compiler.spec.ModelJoinChecks}). legend-pure has no ModelJoin, so every edition holds them.
     */
    List<ModelJoinTyping> modelJoins();

    /** A ModelJoin association mapping: the parameters it could not pair ({@code unpaired}, its refusal's kind and
     *  operands), or the programs its body is typed as, one for each pair of sets that differ in their class or their
     *  local properties. {@code function}: the path of the function the association is written as. */
    record ModelJoinTyping(AssociationMapping.ModelJoin mapping, String function,
            @com.legend.base.Nullable Unpaired unpaired, List<Program> programs) {
        public ModelJoinTyping {
            Objects.requireNonNull(mapping, "mapping");
            Objects.requireNonNull(function, "function");
            programs = List.copyOf(programs);
        }
    }

    /** A ModelJoin's parameters that pair with no end: the refusal's kind and its operands, as data (the record
     *  constructs no error; the type-checker raises it). */
    record Unpaired(com.legend.error.CompileKind kind, List<String> operands) {
        public Unpaired {
            Objects.requireNonNull(kind, "kind");
            operands = List.copyOf(operands);
        }
    }

    /**
     * The specifications of the mapping's AggregationAware views, as both upstream compilers type them, each a program
     * to type: a group-by function and a map function over {@code $this} the set's class; an aggregate function over
     * {@code $mapped}, its map function's values ({@link Derived}). The
     * type-checker types them ({@code compiler.spec.AggregateViewChecks}).
     */
    List<Program> aggregateTypings();

    /**
     * Each property a relation-function set of the mapping maps (its columns, an embedded column's too), as
     * legend-engine's MappingValidator and legend-pure's RelationFunctionInstanceSetImplementationValidator check it:
     * {@code declared}, the property's multiplicity, must subsume that of what the property's line reads of a row of
     * the set's relation ({@code compiler.spec.RelationFunctionChecks}).
     */
    List<RelationTyping> relationTypings();

    /** One property of a relation-function set: its declared multiplicity, and what its line reads of a row (named
     *  {@code row}) of {@code relation}, the set's: a {@code column}, or an {@code expression} over the row.
     *  {@code ownRead}: nothing else reads the line (one read through a Binding, which the set's function leaves out),
     *  so what does not type is the line's own refusal, never left to the set's function. */
    record RelationTyping(String property, com.legend.protocol.Multiplicity.Concrete declared,
            com.legend.protocol.spec.ValueSpecification relation, String row,
            @com.legend.base.Nullable String column,
            com.legend.protocol.spec.@com.legend.base.Nullable ValueSpecification expression, boolean ownRead) {
        public RelationTyping {
            Objects.requireNonNull(property, "property");
            Objects.requireNonNull(declared, "declared");
            Objects.requireNonNull(relation, "relation");
            Objects.requireNonNull(row, "row");
        }
    }
}
