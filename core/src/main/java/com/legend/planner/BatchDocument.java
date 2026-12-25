// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.cache.Hash;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.Property;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.json.Json;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * WHAT A BATCH SAYS OF ITSELF beside its rows, its business date say
 * (docs/designs/2026-12-24-materialized-views-and-availability.md, step 4): one document of the class its ingest names
 * ({@code batchAttributesType}), given with the command that lands the batch and kept in its record. {@code text} is its
 * JSON, its members in the class's order and none that is null, so that one document is one text however it was given.
 */
record BatchDocument(String text) {

    /** The document {@code given} with {@code what}, "a load" say, of {@code ingest}, or null where none is; one that does
     *  not fit the ingest's class, or comes where it names none, is refused by name. */
    static @Nullable BatchDocument of(ModelContext ctx, String ingest, Json.@Nullable Obj given, String what) {
        if (given == null) {
            return null;
        }
        String type = ctx.findIngest(ingest).orElseThrow().ingest().batchAttributesType();
        if (type == null) {
            throw new IllegalArgumentException(what + " of " + ingest + " gives its batch attributes, and the ingest names"
                    + " no class for them (batchAttributesType=...)");
        }
        return new BatchDocument(Json.toCompact(new Reading(ctx, what + " of " + ingest + " gives batch attributes that are"
                + " no " + type + ": ").object(type, "", given)));
    }

    String digest() {
        return Hash.ofUtf8(text).hex();
    }

    /** A document read by the model's classes. {@code refused}: how a refusal of it begins. */
    private record Reading(ModelContext ctx, String refused) {

        Json.Obj object(String type, String at, Json.Node given) {
            if (!(given instanceof Json.Obj o)) {
                throw no(at, given, type);
            }
            List<Property.Stored> properties = ctx.storedProperties(type);
            for (String member : o.fields().keySet()) {
                if (properties.stream().noneMatch(p -> p.name().equals(member))) {
                    throw new IllegalArgumentException(refused + type + " has no property " + member + " (it has "
                            + String.join(", ", properties.stream().map(Property.Stored::name).toList()) + ")");
                }
            }
            LinkedHashMap<String, Json.Node> read = new LinkedHashMap<>();
            for (Property.Stored p : properties) {
                Json.Node value = o.has(p.name()) ? o.get(p.name()) : Json.Null.INSTANCE;
                String named = at.isEmpty() ? p.name() : at + "." + p.name();
                Multiplicity.Bounded many = (Multiplicity.Bounded) p.multiplicity();
                if (value instanceof Json.Null) {
                    if (many.lower() > 0) {
                        throw new IllegalArgumentException(refused + "it says no " + named + ", which a " + type
                                + " always has");
                    }
                } else if (Integer.valueOf(1).equals(many.upper())) {
                    read.put(p.name(), value(p.type(), named, value));
                } else {
                    read.put(p.name(), list(p.type(), many, named, value));
                }
            }
            return new Json.Obj(read);
        }

        private Json.Arr list(Type type, Multiplicity.Bounded many, String at, Json.Node given) {
            if (!(given instanceof Json.Arr list)) {
                throw no(at, given, "list of " + type.typeName());
            }
            Integer upper = many.upper();
            if (list.items().size() < many.lower() || upper != null && list.items().size() > upper) {
                throw new IllegalArgumentException(refused + at + " has " + list.items().size() + " values, not "
                        + many.lower() + (upper == null ? " or more" : " to " + upper));
            }
            List<Json.Node> read = new ArrayList<>();
            for (Json.Node item : list.items()) {
                read.add(value(type, at, item));
            }
            return new Json.Arr(read);
        }

        private Json.Node value(Type type, String at, Json.Node given) {
            boolean fits = switch (type) {
                case Type.ClassType c -> {
                    if (ctx.findClass(c.fqn()).orElseThrow().isNative()) {
                        throw unread(type, at);
                    }
                    yield true;
                }
                case Type.EnumType e -> given instanceof Json.Str s
                        && ctx.findEnum(e.fqn()).orElseThrow().values().contains(s.value());
                case Type.Primitive p -> switch (p) {
                    case STRING -> given instanceof Json.Str;
                    case BOOLEAN -> given instanceof Json.Bool;
                    case INTEGER -> given instanceof Json.Num n && n.isInteger();
                    case FLOAT, DECIMAL, NUMBER -> given instanceof Json.Num;
                    case STRICT_DATE -> given instanceof Json.Str s && day(s.value());
                    case DATE_TIME -> given instanceof Json.Str s && time(s.value());
                    case DATE -> given instanceof Json.Str s && (day(s.value()) || time(s.value()));
                    case BYTE, LATEST_DATE, STRICT_TIME -> throw unread(type, at);
                };
                default -> throw unread(type, at);
            };
            if (!fits) {
                throw no(at, given, type.typeName());
            }
            return type instanceof Type.ClassType c ? object(c.fqn(), at, given) : given;
        }

        private IllegalArgumentException no(String at, Json.Node given, String type) {
            return new IllegalArgumentException(refused + at + " is " + Json.toCompact(given) + ", which is no " + type
                    + (type.equals("StrictDate") ? " (\"2026-12-24\")" : type.equals("DateTime")
                            ? " (\"2026-12-24T17:30:00\", in UTC)" : ""));
        }

        private IllegalArgumentException unread(Type type, String at) {
            return new IllegalArgumentException(refused + at + " is of the type " + type.typeName() + ", which no batch"
                    + " attribute is so far");
        }

        private static boolean day(String text) {
            try {
                LocalDate.parse(text);
                return true;
            } catch (DateTimeException e) {
                return false;
            }
        }

        private static boolean time(String text) {
            try {
                LocalDateTime.parse(text.endsWith("Z") ? text.substring(0, text.length() - 1) : text);
                return true;
            } catch (DateTimeException e) {
                return false;
            }
        }
    }
}
