// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.ValueSpecification;

import java.util.List;
import java.util.Objects;

/**
 * What a mapping's generated function computes, as the normalizer says it: a closed tree the normalizer builds and the
 * type-checker reads. A node holds no source position and no parser marker; a call holds the functions it can mean,
 * so no reader works a name out of a spelling.
 */
public sealed interface SetNode {

    /** Pure a person wrote (a mapping's own expression or transform), carried as it was written. */
    record Pure(ValueSpecification written) implements SetNode {
        public Pure {
            Objects.requireNonNull(written, "written");
        }
    }

    /**
     * A call. {@code referents}: the full names {@code function} can mean, empty where {@code function} is itself a
     * full name. {@code infix}: an operator run, its operands one collection.
     */
    record Call(String function, List<SetNode> parameters, List<String> referents, boolean infix)
            implements SetNode {
        public Call {
            Objects.requireNonNull(function, "function");
            parameters = List.copyOf(parameters);
            referents = List.copyOf(referents);
        }

        /** A call of the function {@code function} names in full. */
        public Call(String function, List<SetNode> parameters) {
            this(function, parameters, List.of(), false);
        }
    }

    /** {@code receiver.property}: a column of a row, or a row a join put beside it. */
    record Read(SetNode receiver, String property) implements SetNode {
        public Read {
            Objects.requireNonNull(receiver, "receiver");
            Objects.requireNonNull(property, "property");
        }
    }

    /** A variable, by the name its binder gives it: a row, nearly always. */
    record Row(String name) implements SetNode {
        public Row {
            Objects.requireNonNull(name, "name");
        }
    }

    /** A function written in place: its parameters and its statements. */
    record Lambda(List<Row> parameters, List<SetNode> body) implements SetNode {
        public Lambda {
            parameters = List.copyOf(parameters);
            body = List.copyOf(body);
        }
    }

    /** A String. */
    record Text(String value) implements SetNode {
        public Text {
            Objects.requireNonNull(value, "value");
        }
    }

    /** An Integer. */
    record Whole(Number value) implements SetNode {
        public Whole {
            Objects.requireNonNull(value, "value");
        }
    }

    /** A Boolean. */
    record Truth(boolean value) implements SetNode {
    }

    /** A Float. */
    record Real(double value) implements SetNode {
    }

    /** A value of an enumeration. */
    record EnumOf(String fullPath, String value) implements SetNode {
        public EnumOf {
            Objects.requireNonNull(fullPath, "fullPath");
            Objects.requireNonNull(value, "value");
        }
    }

    /** A collection written in place; none of them is {@code []}. */
    record Many(List<SetNode> values) implements SetNode {
        public Many {
            values = List.copyOf(values);
        }
    }

    /** An element of the model by its full name: a class, a store, a mapping. */
    record Element(String fullPath) implements SetNode {
        public Element {
            Objects.requireNonNull(fullPath, "fullPath");
        }
    }

    /** A type a call names ({@code @Float}), by its resolved name. */
    record TypeOf(String name) implements SetNode {
        public TypeOf {
            Objects.requireNonNull(name, "name");
        }
    }

    /** A column a relation step makes: its name and the functions that compute it. */
    record Col(String name, @Nullable Lambda function1, @Nullable Lambda function2) implements SetNode {
        public Col {
            Objects.requireNonNull(name, "name");
        }
    }

    /** The columns a relation step makes. */
    record Cols(List<Col> colSpecs) implements SetNode {
        public Cols {
            colSpecs = List.copyOf(colSpecs);
        }
    }

    /** An instance of {@code className} built from its bindings. */
    record Made(String className, List<Bound> properties) implements SetNode {
        public Made {
            Objects.requireNonNull(className, "className");
            properties = List.copyOf(properties);
        }
    }

    /** One binding of an instance: a property and its value. {@code isLocal}: a property of the mapping, not the
     *  class. */
    record Bound(String name, SetNode value, boolean isAdd, boolean isLocal) {
        public Bound {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
        }
    }
}
