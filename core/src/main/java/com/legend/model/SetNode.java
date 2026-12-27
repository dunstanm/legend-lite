// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * What a mapping's generated function computes, as the normalizer says it: a closed tree the normalizer builds and the
 * type-checker reads. A node holds no source position and no parser marker; a call holds the functions it can mean,
 * so no reader works a name out of a spelling.
 */
public sealed interface SetNode {

    /** The nodes directly under this one, in order. Pure a person wrote has none: nothing here reads into it. */
    default List<SetNode> children() {
        return switch (this) {
            case Pure ignored -> List.of();
            case Call call -> call.parameters();
            case Read read -> List.of(read.receiver());
            case Trusted trusted -> List.of(trusted.value());
            case Unsupported ignored -> List.of();
            case Row ignored -> List.of();
            case Lambda lambda -> lambda.body();
            case Text ignored -> List.of();
            case Whole ignored -> List.of();
            case Truth ignored -> List.of();
            case Real ignored -> List.of();
            case EnumOf ignored -> List.of();
            case Many many -> many.values();
            case Element ignored -> List.of();
            case TypeOf ignored -> List.of();
            case Col col -> {
                List<SetNode> functions = new ArrayList<>(2);
                if (col.function1() != null) {
                    functions.add(col.function1());
                }
                if (col.function2() != null) {
                    functions.add(col.function2());
                }
                yield functions;
            }
            case Cols cols -> List.copyOf(cols.colSpecs());
            case Made made -> {
                List<SetNode> values = new ArrayList<>(made.properties().size());
                for (Bound bound : made.properties()) {
                    values.add(bound.value());
                }
                yield values;
            }
            case Handed handed -> List.of(handed.value());
        };
    }

    /** This node over {@code children}, as many and in the order {@link #children} gives them. */
    default SetNode withChildren(List<SetNode> children) {
        return switch (this) {
            case Pure ignored -> this;
            case Call call -> call.withParameters(children);
            case Read read -> new Read(children.get(0), read.property());
            case Trusted ignored -> new Trusted(children.get(0));
            case Unsupported ignored -> this;
            case Row ignored -> this;
            case Lambda lambda -> new Lambda(lambda.parameters(), children);
            case Text ignored -> this;
            case Whole ignored -> this;
            case Truth ignored -> this;
            case Real ignored -> this;
            case EnumOf ignored -> this;
            case Many ignored -> new Many(children);
            case Element ignored -> this;
            case TypeOf ignored -> this;
            case Col col -> {
                int i = 0;
                Lambda function1 = col.function1() == null ? null : (Lambda) children.get(i++);
                Lambda function2 = col.function2() == null ? null : (Lambda) children.get(i);
                yield new Col(col.name(), function1, function2, col.alias());
            }
            case Cols ignored -> {
                List<Col> cols = new ArrayList<>(children.size());
                for (SetNode child : children) {
                    cols.add((Col) child);
                }
                yield new Cols(cols);
            }
            case Made made -> {
                List<Bound> bounds = new ArrayList<>(children.size());
                int i = 0;
                for (Bound bound : made.properties()) {
                    bounds.add(new Bound(bound.name(), children.get(i++), bound.isLocal()));
                }
                yield new Made(made.className(), bounds);
            }
            case Handed handed -> new Handed(handed.className(), children.get(0), handed.setId(), handed.handoff());
        };
    }

    /** This node with each node directly under it replaced by {@code f}'s answer: this node where none changed. */
    default SetNode mapChildren(UnaryOperator<SetNode> f) {
        List<SetNode> children = children();
        if (children.isEmpty()) {
            return this;
        }
        List<SetNode> mapped = new ArrayList<>(children.size());
        boolean same = true;
        for (SetNode child : children) {
            SetNode answer = f.apply(child);
            same = same && answer == child;
            mapped.add(answer);
        }
        return same ? this : withChildren(mapped);
    }

    /**
     * Pure a person wrote (a mapping's own expression or transform), carried as it was written. Each of
     * {@code views} is a variable of it that stands for a set's row, by its name: where the expression is typed, the
     * variable is the row, and a property of it is what the set reads for that property. Nothing is re-written.
     */
    record Pure(ValueSpecification written, java.util.Map<String, View> views) implements SetNode {
        public Pure {
            Objects.requireNonNull(written, "written");
            views = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(views));
        }

        /** {@code written}, which reads no set's row by a variable of its own. */
        public Pure(ValueSpecification written) {
            this(written, java.util.Map.of());
        }

        /** {@code written} over two rows, each under the name of its variable. */
        public static Pure over(ValueSpecification written, String first, View firstRow, String second,
                View secondRow) {
            java.util.Map<String, View> views = new java.util.LinkedHashMap<>();
            views.put(first, firstRow);
            views.put(second, secondRow);
            return new Pure(written, views);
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

        /** This call over {@code parameters}. */
        public Call withParameters(List<SetNode> parameters) {
            return new Call(function, parameters, referents, infix);
        }
    }

    /** {@code receiver.property}: a column of a row, a row a join put beside it, or a property an object holds. */
    record Read(SetNode receiver, String property) implements SetNode {
        public Read {
            Objects.requireNonNull(receiver, "receiver");
            Objects.requireNonNull(property, "property");
        }
    }

    /** {@code value}, trusted to hold exactly one value where its type says it may hold none or many: what a column
     *  bound to a property declared {@code [1]} is. */
    record Trusted(SetNode value) implements SetNode {
        public Trusted {
            Objects.requireNonNull(value, "value");
        }
    }

    /** The value of a line lite cannot write, {@code gap} saying what of it: the line's property is refused with it
     *  where a query reads the property, and the set's others stand. */
    record Unsupported(com.legend.error.NotImplementedException gap) implements SetNode {
        public Unsupported {
            Objects.requireNonNull(gap, "gap");
        }
    }

    /** A variable, by the name its binder gives it: a row, nearly always. */
    record Row(String name) implements SetNode {
        private static final String OWN = "'";

        public Row {
            Objects.requireNonNull(name, "name");
        }

        /** A row that an expression a person wrote reads by another name ({@link View}). Its name is one that no
         *  binder of the expression takes, nor of a function written into it: Pure spells it in quotes alone, and a
         *  scope that holds the row refuses to bind it again. */
        public static Row own(String name) {
            return new Row(name + OWN);
        }

        /** Whether {@code name} is spelled as a row's {@link #own}. */
        public static boolean isOwn(String name) {
            return name.endsWith(OWN);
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

    /** A column a relation step makes: its name and the functions that compute it. {@code alias}: the frame a
     *  view's rows carry, where the column is a join's slot over a view. */
    record Col(String name, @Nullable Lambda function1, @Nullable Lambda function2, @Nullable String alias)
            implements SetNode {
        public Col {
            Objects.requireNonNull(name, "name");
        }

        public Col(String name, @Nullable Lambda function1, @Nullable Lambda function2) {
            this(name, function1, function2, null);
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

    /**
     * A variable of an expression a person wrote that stands for a set's row: {@code row}, the row; {@code whole},
     * whether the variable itself is the row, or an instance of which the row holds the properties alone;
     * {@code reads}, what a property of the set's instance is read as, by the property's name (a property with no
     * entry is the row's own, under its name); {@code through}, the instance a property leads to where a row beside
     * this one holds it (a join's slot), as its own view.
     */
    record View(SetNode row, boolean whole, java.util.Map<String, SetNode> reads, java.util.Map<String, View> through) {
        public View {
            Objects.requireNonNull(row, "row");
            reads = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(reads));
            through = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(through));
        }

        /** A row whose every property is its own, under its name. */
        public View(SetNode row) {
            this(row, true, java.util.Map.of(), java.util.Map.of());
        }

        /** The view {@code receiver} stands for among {@code views}, by name: a variable's own, or the one a
         *  property of such a row leads to; null for any other receiver. */
        public static @Nullable View of(ValueSpecification receiver,
                java.util.function.Function<String, @Nullable View> views) {
            if (receiver instanceof com.legend.protocol.spec.Variable v) {
                return views.apply(v.name());
            }
            if (receiver instanceof com.legend.protocol.spec.AppliedProperty inner) {
                View outer = of(inner.receiver(), views);
                return outer == null ? null : outer.through().get(inner.property());
            }
            return null;
        }
    }

    /**
     * {@code value} handed to another set of the mapping, which builds an instance of {@code className} from it: a
     * model-to-model line's value of a class a set maps. {@code setId}: the set it goes to. {@code handoff}: what the
     * type-checker checks the value by where it types it; null for a set lite's model does not keep.
     */
    record Handed(String className, SetNode value, String setId, @com.legend.base.Nullable Handoff handoff)
            implements SetNode {
        public Handed {
            Objects.requireNonNull(className, "className");
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(setId, "setId");
        }
    }

    /** A handed value's line: its mapping, its property, the source classes of the set (or of a union's members) it
     *  goes to, and whether that is a union (docs/records/m2m-one-pass-2026-12-21.md: one pass). */
    record Handoff(String mapping, String property, List<String> sourceClasses, boolean union) {
        public Handoff {
            Objects.requireNonNull(mapping, "mapping");
            Objects.requireNonNull(property, "property");
            sourceClasses = List.copyOf(sourceClasses);
        }
    }

    /** One binding of an instance: a property and its value. {@code isLocal}: a property of the mapping, not the
     *  class. */
    record Bound(String name, SetNode value, boolean isLocal) {
        public Bound {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
        }
    }
}
