package com.legend.compiler.spec;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.MappingExpansion;

import java.util.List;

/**
 * An M2M mapping's property mappings checked by one rule on every edition (docs/records/m2m-one-pass-2026-12-21.md):
 * each expression, typed with {@code $src} the set's source class, is of each type the mapping's record names for it
 * ({@link MappingExpansion#propertyTypings}) or a subtype of it, and the property's multiplicity subsumes its own. A
 * supertype's value is a narrowing, written explicitly ({@code ->cast(@T)}) or refused: legend-engine compiles it and
 * then cannot run it or reads a null (register m2m-narrowing-refused); legend-pure refuses it. legend-pure's own rule
 * on its edition: a value handed on to another set is of that set's source class itself. A value the set's own
 * typing checked already is not checked again here; this checks the values handed on to other sets, and the sets the
 * typer refused or lite cannot expand.
 */
final class M2mChecks {

    private M2mChecks() {
    }

    /** Refuse the mapping's first property that breaks the rule, its refusal the mapping's, each property judged on
     *  its own ({@link SpecCompiler#program}: one the check sets aside hides no other). {@code engineOnlyToo}:
     *  whether this edition holds the cases legend-pure compiles, and with them legend-engine's rule of a milestoned
     *  association end ({@code ends}, the compile check's). {@code typedWithoutRefusal}: of a function's path,
     *  whether the compile check typed it with nothing refused, so its set's values are not typed again
     *  ({@link MappingExpansion#propertyTypings}); {@code routed}: of such a function, the values its typed body hands
     *  on to another set, by property ({@link #routedValues}). */
    static void check(MappingExpansion record, SpecCompiler specs, boolean engineOnlyToo, MilestonedEndChecks ends,
            java.util.function.Predicate<String> typedWithoutRefusal,
            java.util.function.Function<String, java.util.Map<String, ExprType>> routed) {
        for (MappingExpansion.PropertyTyping typing : record.propertyTypings(typedWithoutRefusal,
                (function, property) -> routed.apply(function).containsKey(property))) {
            if (typing.engineOnly() && !engineOnlyToo) {
                continue;
            }
            // each property's expression a program of its own (SpecCompiler.program)
            specs.program(() -> property(record, typing, specs, engineOnlyToo, ends, routed));
        }
    }

    /** The rule over one of {@code record}'s property mappings. */
    private static void property(MappingExpansion record, MappingExpansion.PropertyTyping typing, SpecCompiler specs,
            boolean engineOnlyToo, MilestonedEndChecks ends,
            java.util.function.Function<String, java.util.Map<String, ExprType>> routed) {
        ExprType typed;
        if (typing.typedIn() != null) {
            // typed where its set's function was, its milestoned ends read there (SpecCompiler.checkEveryBody)
            typed = java.util.Objects.requireNonNull(routed.apply(typing.typedIn()).get(typing.property()));
        } else {
            try {
                List<com.legend.compiler.spec.typed.TypedSpec> body = specs.typeQueryBody(typing.program());
                typed = body.get(body.size() - 1).info();
                if (engineOnlyToo) {
                    // legend-engine's refusal of a milestoned association end read with no date
                    ends.check(body);
                }
            } catch (LegendCompileException e) {
                throw ModelException.attributed(e, record.mappingFqn());
            }
        }
        String actual = rawPath(typed.type());
        for (String expected : typing.types()) {
            String expectedPath = primitiveName(expected);
            if (actual == null || actual.equals(expectedPath)) {
                continue;
            }
            // one rule on every edition: the value's type is the type it maps to or a subtype of it; a supertype's
            // value is a narrowing, written explicitly (docs/records/m2m-one-pass-2026-12-21.md: legend-engine
            // compiles it, then cannot run it or reads a null; legend-pure refuses it)
            CompileKind refused = null;
            if (typing.engineOnly()) {
                // legend-engine's own checks, which legend-pure does not make: a union's members (a dispatch by each
                // value's class the mapping declares: a superclass's value handed to a union of its subclasses' sets
                // is no hidden narrowing, legend-engine's testOperationWithSubtype) and an enumeration mapping's
                // source values, by its rule: the expected type, a subtype or a supertype
                if (!subtype(actual, expectedPath, specs) && !subtype(expectedPath, actual, specs)) {
                    refused = CompileKind.M2M_PROPERTY_TYPE;
                }
            } else if (!engineOnlyToo && specs.ctx().findClass(expectedPath).isPresent()) {
                // legend-pure's own, on its edition: a value handed on to another set is of that set's source class
                throw new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.M2M_PROPERTY_NOT_THE_SOURCE,
                        List.of(record.mappingFqn(), typing.property(), expectedPath, actual), record.mappingFqn());
            } else if (subtype(expectedPath, actual, specs)) {
                refused = CompileKind.M2M_PROPERTY_NARROWING;
            } else if (!subtype(actual, expectedPath, specs)) {
                refused = CompileKind.M2M_PROPERTY_TYPE;
            }
            if (refused != null) {
                throw new ModelException(LegendCompileException.Phase.MAPPING, refused,
                        List.of(record.mappingFqn(), typing.property(), actual, expectedPath), record.mappingFqn());
            }
        }
        Multiplicity declared = Multiplicity.from(typing.multiplicity());
        if (declared instanceof Multiplicity.Bounded d && typed.multiplicity() instanceof Multiplicity.Bounded a
                && !(a.lower() >= d.lower() && (d.upper() == null || (a.upper() != null
                        && a.upper() <= d.upper())))) {
            throw new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.M2M_PROPERTY_MULTIPLICITY,
                    List.of(record.mappingFqn(), typing.property(), d.text(), a.text()), record.mappingFqn());
        }
    }

    /** The values an M2M set's typed function hands on to another set, by property: the type of each mapping cast's
     *  source in the constructor the set's function is written as (MappingNormalizer.synthM2M,
     *  {@code map(source, src | ^Class(...))}), as the function's typing typed it. */
    static java.util.Map<String, ExprType> routedValues(List<com.legend.compiler.spec.typed.TypedSpec> body) {
        if (body.size() == 1 && body.get(0) instanceof com.legend.compiler.spec.typed.TypedMap map
                && !map.mapper().body().isEmpty()
                && map.mapper().body().get(map.mapper().body().size() - 1)
                        instanceof com.legend.compiler.spec.typed.TypedNewInstance constructed) {
            java.util.Map<String, ExprType> out = new java.util.HashMap<>();
            constructed.properties().forEach((property, value) -> {
                if (value instanceof com.legend.compiler.spec.typed.TypedNewInstanceCast cast) {
                    out.put(property, cast.source().info());
                }
            });
            return out;
        }
        throw new IllegalStateException("type-checker bug: an M2M set's function typed as no map of a constructor");
    }

    /** A type's raw path as legend-engine's getTypeFullPath prints it: a primitive by its name, a class or an
     *  enumeration by its path; null for a type no path names (a function, a relation). */
    private static @com.legend.base.Nullable String rawPath(Type t) {
        return switch (t) {
            case Type.Primitive p -> p.typeName();
            case Type.ClassType c -> primitiveName(c.fqn());
            case Type.EnumType e -> e.fqn();
            case Type.GenericType g -> primitiveName(g.rawFqn());
            default -> null;
        };
    }

    /** A primitive's path as its name (legend-engine prints {@code String}, never its package). */
    private static String primitiveName(String path) {
        String name = com.legend.protocol.Protocol.splitFqn(path)[1];
        return primitive(name) != null && (path.equals(name)
                || path.equals(com.legend.builtin.Pure.TYPE_PKG + "::" + name)) ? name : path;
    }

    /** The primitive named {@code name}, or null. */
    private static Type.@com.legend.base.Nullable Primitive primitive(String name) {
        for (Type.Primitive p : Type.Primitive.values()) {
            if (p.typeName().equals(name)) {
                return p;
            }
        }
        return null;
    }

    /** Pure's generalizations among the primitives: each number is a Number, each date a Date. */
    private static boolean primitiveSubtype(Type.Primitive child, Type.Primitive parent) {
        return child == parent
                || parent == Type.Primitive.NUMBER && child.isNumeric()
                || parent == Type.Primitive.DATE && (child == Type.Primitive.STRICT_DATE
                        || child == Type.Primitive.DATE_TIME || child == Type.Primitive.LATEST_DATE);
    }

    /** Whether {@code child} is {@code parent} or a subtype of it (Pure's Type.subTypeOf: a primitive's
     *  generalizations, a class's, Any above all and Nil below). */
    private static boolean subtype(String child, String parent, SpecCompiler specs) {
        if ("Any".equals(parent) || PlatformTypes.ANY.equals(parent) || "Nil".equals(child)
                || PlatformTypes.NIL.equals(child)) {
            return true;
        }
        Type.Primitive c = primitive(child);
        Type.Primitive p = primitive(parent);
        if (c != null && p != null) {
            return primitiveSubtype(c, p);
        }
        return c == null && p == null && specs.ctx().isSubtype(child, parent);
    }
}
