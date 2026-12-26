package com.legend.protocol;

import com.legend.json.Json;
import com.legend.json.JsonCursor;
import com.legend.parser.PmcdParser;
import com.legend.protocol.Protocol.PClass;
import com.legend.protocol.Protocol.PFunction;
import com.legend.protocol.Protocol.PProperty;
import com.legend.protocol.Protocol.PSection;
import com.legend.protocol.Protocol.PSectionIndex;
import com.legend.protocol.Protocol.PureModelContextData;
import com.legend.protocol.SourceInfo;
import com.legend.protocol.TypeExpression.Column;
import com.legend.protocol.TypeExpression.FunctionType;
import com.legend.protocol.TypeExpression.Generic;
import com.legend.protocol.TypeExpression.NameRef;
import com.legend.protocol.TypeExpression.RelationType;
import com.legend.protocol.TypeExpression.TypedParameter;
import com.legend.protocol.spec.CInteger;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structural facts of {@link ProtocolEmitter} that need no referee: an absent
 * upper bound is omitted, strings escape the way Jackson escapes. The
 * byte-identity pins that lived here (17 hand-copied JSON strings, captured
 * 2026-08-04 from engine 4.133.0 and re-derived by nothing) are the seeds of
 * the LIVE differential now — {@code ProtocolSeedParityTest} in
 * parser-equivalence compares the same sources against the referee on every
 * run (upstream boundary batch 6, 2026-09-11); core holds no wire golden.
 */
class ProtocolEmitterTest {

    /** {@code NON_NULL}: a {@code [1..*]} upper bound is null upstream and vanishes from the wire. */
    @Test
    void nullUpperBoundIsOmittedNotEmittedAsNull() {
        PClass c = new PClass("m", "C", List.of(), List.of(),
                List.of(new PProperty("xs",
                        new com.legend.protocol.TypeExpression.NameRef("String", new SourceInfo("", 1, 1, 1, 1)),
                        new com.legend.protocol.Multiplicity.Concrete(1, null),
                        List.of(), List.of(),
                        new SourceInfo("", 1, 1, 1, 1), null)),
                List.of(), List.of(), List.of(), List.of(), false, new SourceInfo("", 1, 1, 1, 1));
        String json = ProtocolEmitter.emit(new PureModelContextData(List.of(c)));

        org.junit.jupiter.api.Assertions.assertTrue(json.contains("\"multiplicity\":{\"lowerBound\":1}"),
                "an absent upper bound must be omitted entirely, not rendered as null: " + json);
        org.junit.jupiter.api.Assertions.assertFalse(json.contains("upperBound"), json);
    }

    /** Strings are escaped the way Jackson escapes them, or the bytes diverge on any quoted name. */
    @Test
    void stringEscapingMatchesJackson() {
        PClass c = new PClass("m", "A\"B\\C\nD", List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), false, new SourceInfo("", 1, 1, 1, 1));
        assertEquals("\"A\\\"B\\\\C\\nD\"",
                ProtocolEmitter.emit(new PureModelContextData(List.of(c)))
                        .replaceAll(".*\"name\":(\".*?[^\\\\]\"),\"original.*", "$1"));
    }

    /** Lite's own {@code functionType} wire shape (LITE-DESIGN-function-types-generics;
     *  docs/designs/2026-12-26-a-wire-shape-for-function-types.md): six shapes -- one parameter, none, two, a relation
     *  to a relation, a function that takes and gives functions, a function-typed parameter of many -- each emitted,
     *  read and printed as records, and each from text as a function's parameter and as its return type. */
    @Test
    void functionTypeRoundTripsThroughEmitterReaderAndComposer() {
        Multiplicity one = Multiplicity.Concrete.PURE_ONE;
        TypedParameter intOne = new TypedParameter(new NameRef("Integer"), one);
        TypedParameter boolOne = new TypedParameter(new NameRef("Boolean"), one);
        TypeExpression relIn = new Generic("Relation", List.of(new RelationType(List.of(
                new Column("K", new NameRef("Integer"), one),
                new Column("V", new NameRef("Float"), one)))));
        TypeExpression relOut = new Generic("Relation", List.of(new RelationType(List.of(
                new Column("I", new NameRef("Integer"), one),
                new Column("SUM", new NameRef("Float"), one)))));

        TypeExpression predicate = new Generic("Function", List.of(new FunctionType(List.of(intOne), boolOne)));
        List<TypeExpression> cases = List.of(
                predicate,
                new Generic("Function", List.of(new FunctionType(List.of(), intOne))),
                new Generic("Function", List.of(new FunctionType(
                        List.of(intOne, new TypedParameter(new NameRef("String"), Multiplicity.Concrete.ZERO_MANY)),
                        new TypedParameter(new NameRef("Float"), Multiplicity.Concrete.ZERO_ONE)))),
                new Generic("Function", List.of(new FunctionType(
                        List.of(new TypedParameter(relIn, one)),
                        new TypedParameter(relOut, one)))),
                new Generic("Function", List.of(new FunctionType(
                        List.of(new TypedParameter(predicate, one)),
                        new TypedParameter(new Generic("Function", List.of(new FunctionType(List.of(), intOne))),
                                Multiplicity.Concrete.ZERO_MANY)))),
                new Generic("Function", List.of(new FunctionType(
                        List.of(new TypedParameter(predicate, Multiplicity.Concrete.ZERO_MANY)), boolOne))));
        List<String> printed = List.of(
                "Function<{Integer[1]->Boolean[1]}>",
                "Function<{->Integer[1]}>",
                "Function<{Integer[1], String[*]->Float[0..1]}>",
                "Function<{Relation<(K:Integer[1], V:Float[1])>[1]->Relation<(I:Integer[1], SUM:Float[1])>[1]}>",
                "Function<{Function<{Integer[1]->Boolean[1]}>[1]->Function<{->Integer[1]}>[*]}>",
                "Function<{Function<{Integer[1]->Boolean[1]}>[*]->Boolean[1]}>");
        assertEquals(cases.size(), printed.size());

        for (int i = 0; i < cases.size(); i++) {
            TypeExpression t = cases.get(i);
            StringBuilder buf = new StringBuilder();
            ProtocolEmitter.genericType(buf, t);
            String json = ProtocolEmitter.finish(buf);
            TypeExpression readBack = ProtocolReader.genericType(JsonCursor.of(json, DEEP));
            assertEquals(t, readBack, json);
            assertEquals(printed.get(i), PureComposer.genericType(t));
            assertEquals(printed.get(i), PureComposer.genericType(readBack));

            // THE WHOLE ROUND TRIP, FROM TEXT, the type as a function's parameter and as what it returns: the text is
            // the composer's own print of the record. At lite's grammar the text parsed to protocol JSON, printed and
            // parsed again is the same JSON, and the print is stable; at legend-engine's grammar the printed text is
            // refused, as the written one is
            List<PFunction> functions = List.of(
                    new PFunction("my", "f", List.of(), List.of(), List.of(new ParameterDefinition("f", t, one, null)),
                            new NameRef("Integer"), one, List.of(new CInteger(1L, null)),
                            List.of(), List.of(), List.of(), List.of(), List.of(), null),
                    new PFunction("my", "g", List.of(), List.of(), List.of(), t, Multiplicity.Concrete.ZERO_MANY,
                            List.of(new CInteger(1L, null)), List.of(), List.of(), List.of(), List.of(), List.of(), null));
            for (PFunction function : functions) {
                String text = ModelComposer.element(function);
                String parsed = lite(text);
                assertTrue(parsed.contains("\"_type\":\"functionType\""), parsed);
                String again = ModelComposer.model((Json.Obj) Json.parse(parsed, DEEP));
                assertTrue(again.contains(printed.get(i)), again);
                assertEquals(parsed, lite(again), again);
                assertEquals(again, ModelComposer.model((Json.Obj) Json.parse(lite(again), DEEP)));
                Exception refused = assertThrows(Exception.class, () -> PmcdParser.parseDocument(again));
                assertTrue(refused.getMessage().contains("is not supported yet"), refused.getMessage());
            }
        }

        // a full PFunction with a Function<{Relation<...>->Relation<...>}> parameter emits cleanly (model/elements path)
        PFunction solver = new PFunction("market_model::solver", "fitted", List.of(), List.of(),
                List.of(new ParameterDefinition("out", cases.get(3), one, null)),
                new NameRef("Integer"), one, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), null);
        String fnJson = ProtocolEmitter.emitElement(solver);
        assertTrue(fnJson.contains("\"_type\":\"functionType\""), fnJson);
        assertTrue(fnJson.contains("\"name\":\"fitted_Function_1__Integer_1_\""), fnJson);

        // malformed functionType payloads are refused by name
        String missingReturn = "{\"multiplicityArguments\":[],\"rawType\":{\"_type\":\"functionType\","
                + "\"parameters\":[]},\"typeArguments\":[],\"typeVariableValues\":[]}";
        assertRefused("has no 'returnGenericType'", missingReturn);
        assertRefused("has no 'parameters'", missingReturn.replace("\"parameters\":[]", "\"returnGenericType\":" + INTEGER
                + ",\"returnMultiplicity\":{\"lowerBound\":1,\"upperBound\":1}"));
        assertRefused("has a field no reader rule takes: 'name'", missingReturn.replace("\"parameters\":[]",
                "\"parameters\":[{\"genericType\":" + INTEGER
                        + ",\"multiplicity\":{\"lowerBound\":1,\"upperBound\":1},\"name\":\"x\"}]"));
        assertRefused("has a field no reader rule takes: 'typeParameters'",
                missingReturn.replace("\"parameters\":[]", "\"typeParameters\":[]"));
        String withTypeArgs = "{\"multiplicityArguments\":[],\"rawType\":{\"_type\":\"functionType\","
                + "\"parameters\":[],\"returnGenericType\":" + INTEGER + ","
                + "\"returnMultiplicity\":{\"lowerBound\":1,\"upperBound\":1}},"
                + "\"typeArguments\":[" + INTEGER + "],"
                + "\"typeVariableValues\":[]}";
        assertRefused("a function type with type, multiplicity or value arguments", withTypeArgs);
    }

    private static final Json.Config DEEP = new Json.Config(1024);

    private static final String INTEGER = "{\"multiplicityArguments\":[],"
            + "\"rawType\":{\"_type\":\"packageableType\",\"fullPath\":\"Integer\"},"
            + "\"typeArguments\":[],\"typeVariableValues\":[]}";

    /** A model's text as its protocol JSON at lite's own grammar, no span in it: the product's parse door. */
    private static String lite(String text) {
        return com.legend.door.Parse.documentJson(text, false);
    }

    /** The reader refuses a generic type's JSON, saying {@code why}. */
    private static void assertRefused(String why, String genericTypeJson) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ProtocolReader.genericType(JsonCursor.of(genericTypeJson, DEEP)));
        assertTrue(refused.getMessage().contains(why), refused.getMessage());
    }
}
