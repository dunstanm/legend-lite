package com.legend.protocol;

import com.legend.json.Json;
import com.legend.json.JsonCursor;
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

    /** Lite's own {@code functionType} wire shape (LITE-DESIGN-function-types-generics): emit, read, and print round-trip
     *  for simple, zero-arg, and relation-to-relation function-typed parameters, and malformed shapes are refused. */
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

        List<TypeExpression> cases = List.of(
                new Generic("Function", List.of(new FunctionType(List.of(intOne), boolOne))),
                new Generic("Function", List.of(new FunctionType(List.of(), intOne))),
                new Generic("Function", List.of(new FunctionType(
                        List.of(new TypedParameter(relIn, one)),
                        new TypedParameter(relOut, one)))));
        List<String> printed = List.of(
                "Function<{Integer[1]->Boolean[1]}>",
                "Function<{->Integer[1]}>",
                "Function<{Relation<(K:Integer[1], V:Float[1])>[1]->Relation<(I:Integer[1], SUM:Float[1])>[1]}>");

        for (int i = 0; i < cases.size(); i++) {
            TypeExpression t = cases.get(i);
            StringBuilder buf = new StringBuilder();
            ProtocolEmitter.genericType(buf, t);
            String json = ProtocolEmitter.finish(buf);
            TypeExpression readBack = ProtocolReader.genericType(JsonCursor.of(json, new Json.Config(1024)));
            assertEquals(t, readBack, json);
            assertEquals(printed.get(i), PureComposer.genericType(t));
            assertEquals(printed.get(i), PureComposer.genericType(readBack));
        }

        // a full PFunction with a Function<{Relation<...>->Relation<...>}> parameter emits cleanly (model/elements path)
        PFunction solver = new PFunction("market_model::solver", "fitted", List.of(), List.of(),
                List.of(new ParameterDefinition("out", cases.get(2), one, null)),
                new NameRef("Integer"), one, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), null);
        String fnJson = ProtocolEmitter.emitElement(solver);
        assertTrue(fnJson.contains("\"_type\":\"functionType\""), fnJson);
        assertTrue(fnJson.contains("\"name\":\"fitted_Function_1__Integer_1_\""), fnJson);

        // malformed functionType payloads are refused by name
        String missingReturn = "{\"multiplicityArguments\":[],\"rawType\":{\"_type\":\"functionType\","
                + "\"parameters\":[]},\"typeArguments\":[],\"typeVariableValues\":[]}";
        assertThrows(Exception.class, () -> ProtocolReader.genericType(JsonCursor.of(missingReturn, new Json.Config(1024))));
        String withTypeArgs = "{\"multiplicityArguments\":[],\"rawType\":{\"_type\":\"functionType\","
                + "\"parameters\":[],\"returnGenericType\":{\"multiplicityArguments\":[],"
                + "\"rawType\":{\"_type\":\"packageableType\",\"fullPath\":\"Integer\"},"
                + "\"typeArguments\":[],\"typeVariableValues\":[]},"
                + "\"returnMultiplicity\":{\"lowerBound\":1,\"upperBound\":1}},"
                + "\"typeArguments\":[{\"multiplicityArguments\":[],"
                + "\"rawType\":{\"_type\":\"packageableType\",\"fullPath\":\"Integer\"},"
                + "\"typeArguments\":[],\"typeVariableValues\":[]}],"
                + "\"typeVariableValues\":[]}";
        assertThrows(Exception.class, () -> ProtocolReader.genericType(JsonCursor.of(withTypeArgs, new Json.Config(1024))));
    }
}
