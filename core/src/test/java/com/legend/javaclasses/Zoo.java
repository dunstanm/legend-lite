// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.javaclasses;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import java.util.HashMap;
import java.util.Map;

/** A model that holds what is hard to write in Java: several supertypes, names Java keeps, names of java.lang's types,
 *  two classes of one name in two packages, associations that loop, defaults, keys, and text a comment must not end
 *  on. */
final class Zoo {

    private Zoo() {
    }

    static final String MODEL = """
            ###Pure
            Enum zoo::Color { RED, 'dark blue', class }
            Enum <<doc.deprecated>> {doc.doc = 'A size. */ <b>'} zoo::Size { {doc.doc = 'small */ one'} S, L }

            Class <<typemodifiers.abstract>> {doc.doc = 'A living thing. */ \\\\u0041 <b> @see {x}'} zoo::Animal
            {
                <<equality.Key>> id: Integer[1];
                {doc.doc = 'Its name.'} name: String[1];
                nickname: String[0..1];
                tags: String[*];
                color: zoo::Color[0..1];
            }
            Class zoo::Named { label: String[0..1]; }
            Class <<temporal.businesstemporal>> zoo::Dog extends zoo::Animal, zoo::Named
            {
                weight: Float[1];
                good: Boolean[1] = true;
                born: StrictDate[0..1];
                seen: DateTime[0..1];
                any: Date[0..1];
                price: Decimal[0..1];
                count: Number[0..1];
                legs: Integer[1] = 4;
                toys: zoo::Toy[1..*];
                pair: Integer[2];
                upTo: String[0..3];
                kind: zoo::Color[1] = zoo::Color.RED;
                'odd name': String[0..1];
                class: String[0..1];
                int: Integer[0..1];
                <<doc.deprecated>> old: String[0..1];
                fullName() { $this.name + ' the dog' }: String[1];
            }
            Class zoo::Puppy extends zoo::Dog
            [ young: $this.legs > 0 ]
            {
                ageWeeks: Integer[1];
            }
            Class zoo::Toy { squeaks: Boolean[0..1]; label: String[1]; }
            Class zoo::Builder { x: String[0..1]; }
            Class zoo::Fields { x: String[0..1]; }
            Class zoo::Object { b: zoo::Builder[0..1]; f: zoo::Fields[0..1]; list: zoo::List[*]; o: zoo::Objects[0..1]; }
            Class zoo::List { items: String[*]; }
            Class zoo::Objects { n: Integer[1]; over: zoo::Override[0..1]; }
            Class zoo::Override { n: Integer[0..1]; hashCode: Integer[0..1]; toString: String[0..1]; }
            Class other::Toy { owner: zoo::Toy[0..1]; self: other::Toy[0..1]; all: zoo::Animal[*]; }
            Association zoo::Ownership { owner: zoo::Named[0..1]; pets: zoo::Toy[*]; }
            Association zoo::Friends { friends: zoo::Toy[*]; friendOf: zoo::Toy[*]; }
            """;

    private static final Map<String, ModelContext> COMPILED = new HashMap<>();

    static ModelContext model() {
        return of(MODEL);
    }

    static synchronized ModelContext of(String text) {
        return COMPILED.computeIfAbsent(text, Compiler::compileModel);
    }

    static Map<String, String> generate(Map<String, String> settings) {
        return JavaClassGenerator.generate(model(), JavaClassOptions.of(settings));
    }
}
