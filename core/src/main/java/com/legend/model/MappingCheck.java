// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

/**
 * A CHECK OF A RELATIONAL MAPPING THE COMPILE CHECK MAKES IN SOME EDITIONS AND NOT IN OTHERS (the normalizer on
 * demand, {@code docs/designs/2026-12-16-normalizer-on-demand.md}, amended 2026-12-18: the compile check by
 * edition). Names, and the structure both upstream compilers refuse, are the record's, checked in every edition
 * where the model is built; these are the rest. Which an edition holds is its row
 * ({@code compiler.spec.edition.EditionRules.mappingChecks}): legend-engine's none, legend-pure's its own structure
 * rules, lite's those and the types.
 *
 * <p>Each was run through both upstream compilers
 * ({@code docs/records/normalizer-on-demand-2026-12-16/FOLLOW_PURE.md}): legend-pure 5.99.0 refuses the first five,
 * legend-engine 4.145.0 compiles them, and neither types a relational mapping.
 */
public enum MappingCheck {

    /** One line a property and target set: a second line of a property routing to the same set, or of a data type's
     *  property, is refused. */
    PROPERTY_MAPPED_ONCE,

    /** A property of an enumeration is read through an enumeration mapping. */
    ENUMERATION_PROPERTY_ENUM_MAPPED,

    /** A property of a data type is not mapped to a bare join. */
    DATA_TYPE_NOT_A_JOIN,

    /** A property of a class is mapped by a join, with no column or function after it. */
    CLASS_MAPPED_BY_A_JOIN,

    /** A class mapping's filter through joins starts at the set's table, each hop from the table reached. */
    FILTER_JOIN_FROM_ITS_TABLE,

    /** Lite's own: a set's or an association's function written in the relational language is typed, a column
     *  against its property, a formula's type, a multiplicity, a function that exists. Where an edition does not
     *  hold it, the same is refused when a query first reads the property. */
    RELATIONAL_TYPES
}
