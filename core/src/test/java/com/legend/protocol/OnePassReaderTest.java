// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol;

import com.legend.json.Json;
import com.legend.parser.PmcdParser;
import com.legend.protocol.spec.ValueSpecification;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * THE ONE-PASS READER (docs/designs/2026-12-16-pmcd-one-pass-reader.md): the JSON text read once into an index and
 * the records read from it. The older shapes upstream's converters bring current are read as the current shapes they
 * mean, where the reader meets them (until 2026-12-16 a walk of the whole tree rewrote them first; the corpus holds the
 * readers to that walk's answer, parser-equivalence's ModelReaderParityTest), and a refusal names the line and column
 * of what it refuses.
 */
class OnePassReaderTest {

    /** What lite writes for a lambda's JSON, read. */
    private static String read(String lambda) {
        return ProtocolEmitter.emitLambda(ProtocolReader.lambda(lambda));
    }

    private static String lambda(String parameter, String body) {
        return "{\"_type\":\"lambda\",\"body\":[" + body + "],\"parameters\":[" + parameter + "]}";
    }

    private static String type(String path) {
        return "{\"rawType\":{\"_type\":\"packageableType\",\"fullPath\":\"" + path + "\"},\"typeArguments\":[],"
                + "\"multiplicityArguments\":[],\"typeVariableValues\":[]}";
    }

    private static final String ONE = "\"multiplicity\":{\"lowerBound\":1,\"upperBound\":1}";
    private static final String X = "{\"_type\":\"var\",\"name\":\"x\"}";

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "a class | String",
        "a class by path | my::P",
    })
    void aVariableItsClassNamesIsReadAsItsType(String what, String path) {
        String older = lambda("{\"_type\":\"var\",\"name\":\"x\",\"class\":\"" + path + "\"," + ONE + "}", X);
        String current = lambda("{\"_type\":\"var\",\"name\":\"x\",\"genericType\":" + type(path) + "," + ONE + "}", X);
        assertEquals(read(current), read(older));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "named by its class | `\"class\":\"meta::pure::mapping::Result\"`",
        "a type with no type argument | `\"genericType\":{\"rawType\":{\"_type\":\"packageableType\",\"fullPath\":"
                + "\"meta::pure::mapping::Result\"},\"typeArguments\":[],\"multiplicityArguments\":[],"
                + "\"typeVariableValues\":[]}`",
        "a type with no type arguments field | `\"genericType\":{\"rawType\":{\"_type\":\"packageableType\","
                + "\"fullPath\":\"meta::pure::mapping::Result\"},\"multiplicityArguments\":[],"
                + "\"typeVariableValues\":[]}`",
    })
    void aResultWithNoTypeArgumentIsAResultOfAny(String what, String typed) {
        // upstream's converter: Result is Result<Any|1..*>
        String any = "{\"rawType\":{\"_type\":\"packageableType\",\"fullPath\":\"meta::pure::mapping::Result\"},"
                + "\"typeArguments\":[" + type("meta::pure::metamodel::type::Any") + "],"
                + "\"multiplicityArguments\":[{\"lowerBound\":1}],\"typeVariableValues\":[]}";
        String older = lambda("{\"_type\":\"var\",\"name\":\"x\"," + typed + "," + ONE + "}", X);
        String current = lambda("{\"_type\":\"var\",\"name\":\"x\",\"genericType\":" + any + "," + ONE + "}", X);
        assertEquals(read(current), read(older));
    }

    private static String key(String name, String expression) {
        return "{\"_type\":\"keyExpression\",\"add\":false,\"key\":{\"_type\":\"string\",\"value\":\"" + name + "\"},"
                + "\"expression\":" + expression + "}";
    }

    private static String newOf(String path, String... keys) {
        return "{\"_type\":\"func\",\"function\":\"new\",\"parameters\":[{\"_type\":\"packageableElementPtr\","
                + "\"fullPath\":\"" + path + "\"},{\"_type\":\"string\",\"value\":\"\"},{\"_type\":\"collection\","
                + "\"multiplicity\":{\"lowerBound\":" + keys.length + ",\"upperBound\":" + keys.length + "},"
                + "\"values\":[" + String.join(",", keys) + "]}]}";
    }

    private static String call(String function, String fControl, String... parameters) {
        return "{\"_type\":\"func\",\"function\":\"" + function + "\",\"fControl\":\"" + fControl + "\","
                + "\"parameters\":[" + String.join(",", parameters) + "]}";
    }

    private static final String ONE_INT = "{\"_type\":\"integer\",\"value\":1}";
    private static final String NAME = "{\"_type\":\"string\",\"value\":\"n\"}";
    private static final String DOC = "{\"_type\":\"string\",\"value\":\"d\"}";
    private static final String FN = "{\"_type\":\"lambda\",\"body\":[{\"_type\":\"var\",\"name\":\"r\"}],"
            + "\"parameters\":[{\"_type\":\"var\",\"name\":\"r\"}]}";
    private static final String EMPTY = "{\"_type\":\"collection\",\"values\":[]}";

    @Test
    void aNewOfAPairIsThePairCall() {
        assertEquals(read(lambda("", call("meta::pure::functions::collection::pair", "pair_U_1__V_1__Pair_1_",
                        ONE_INT, NAME))),
                read(lambda("", newOf("meta::pure::functions::collection::Pair", key("first", ONE_INT),
                        key("second", NAME)))));
        // a key left out is the empty collection
        assertEquals(read(lambda("", call("meta::pure::functions::collection::pair", "pair_U_1__V_1__Pair_1_",
                        EMPTY, NAME))),
                read(lambda("", newOf("Pair", key("second", NAME)))));
    }

    @Test
    void aNewOfAColumnSpecificationIsTheColCall() {
        assertEquals(read(lambda("", call("meta::pure::tds::col",
                        "col_Function_1__String_1__BasicColumnSpecification_1_", FN, NAME))),
                read(lambda("", newOf("meta::pure::tds::BasicColumnSpecification", key("func", FN),
                        key("name", NAME)))));
        assertEquals(read(lambda("", call("meta::pure::tds::col",
                        "col_Function_1__String_1__String_1__BasicColumnSpecification_1_", FN, NAME, DOC))),
                read(lambda("", newOf("BasicColumnSpecification", key("name", NAME), key("func", FN),
                        key("documentation", DOC)))));
    }

    @Test
    void aNewOfAnOlapRankIsTheFuncCall() {
        assertEquals(read(lambda("", call("meta::pure::tds::func", "func_FunctionDefinition_1__TdsOlapRank_1_", FN))),
                read(lambda("", newOf("meta::pure::tds::TdsOlapRank", key("func", FN)))));
    }

    @Test
    void aNewOfAnAggregateValueIsTheAggCall() {
        assertEquals(read(lambda("", call("meta::pure::tds::agg",
                        "agg_String_1__FunctionDefinition_1__FunctionDefinition_1__AggregateValue_1_", NAME, FN, FN))),
                read(lambda("", newOf("AggregateValue", key("name", NAME), key("mapFn", FN),
                        key("aggregateFn", FN)))));
        assertEquals(read(lambda("", call("meta::pure::functions::collection::agg",
                        "agg_FunctionDefinition_1__FunctionDefinition_1__AggregateValue_1_", FN, FN))),
                read(lambda("", newOf("meta::pure::functions::collection::AggregateValue", key("mapFn", FN),
                        key("aggregateFn", FN)))));
        IllegalArgumentException one = assertThrows(IllegalArgumentException.class,
                () -> read(lambda("", newOf("AggregateValue", key("mapFn", FN)))));
        assertEquals("Unexpected number of parameters values for AggregateValue, got 1", one.getMessage());
    }

    @Test
    void aNewOfAnotherClassIsReadAsWritten() {
        String other = newOf("my::P", key("name", NAME));
        assertFalse(read(lambda("", other)).contains("fControl"));
    }

    @Test
    void aNewWhoseKeysAreNoCollectionIsRefused() {
        String bad = "{\"_type\":\"func\",\"function\":\"new\",\"parameters\":[{\"_type\":\"packageableElementPtr\","
                + "\"fullPath\":\"Pair\"},{\"_type\":\"string\",\"value\":\"\"},{\"_type\":\"string\",\"value\":\"\"}]}";
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> read(lambda("", bad)));
        assertTrue(e.getMessage().contains("a new of Pair whose keys are not a collection"), e.getMessage());
    }

    @Test
    void aRefusalNamesTheLineAndColumnOfWhatItRefuses() {
        // a model's JSON as Studio sends it, on many lines; a field no rule takes, in its second element
        String json = Json.toPretty(Json.parse(SourceInformation.stripAll(PmcdParser.parseDocument("""
                Class my::A
                {
                  name: String[1];
                }

                Class my::B
                {
                  size: Integer[1];
                }
                """))));
        int b = json.indexOf("\"name\": \"B\"");
        assertTrue(b > 0, json);
        String bad = json.substring(0, b) + "\"bogus\": 1, " + json.substring(b);
        int line = 1;
        int lineStart = 0;
        for (int i = 0; i < b; i++) {
            if (bad.charAt(i) == '\n') {
                line++;
                lineStart = i + 1;
            }
        }
        // the place of the refused field's value, after "bogus":
        String at = ", at line " + line + ", column " + (b - lineStart + "\"bogus\": ".length() + 1);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ModelReader.read(bad));
        assertTrue(e.getMessage().contains("'bogus'"), e.getMessage());
        assertTrue(e.getMessage().endsWith(at), e.getMessage() + " (expected " + at + ")");
    }

    @Test
    void aRefusalOfJsonHeldAsATreeHasNoPlace() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ModelReader.read(
                Json.parse("{\"_type\":\"data\",\"elements\":[{\"_type\":\"aNewElement\"}]}")));
        assertFalse(e.getMessage().contains(", at line "), e.getMessage());
    }

    @Test
    void aLambdaRefusalNamesItsPlace() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ProtocolReader.lambda("{\"_type\":\"lambda\",\n \"body\":[{\"_type\":\"var\",\"name\":\"x\","
                        + "\"what\":1}],\"parameters\":[]}"));
        // the place of the refused field's value, 1, on the second line
        assertTrue(e.getMessage().endsWith(", at line 2, column 43"), e.getMessage());
    }

    @Test
    void aTypeNoRuleReadsIsRefusedAtItsObject() {
        // the body's second value, of a _type no rule reads: its object, on the third line at column 2
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ProtocolReader.lambda("{\"_type\":\"lambda\",\"parameters\":[],\n\"body\":[{\"_type\":\"integer\","
                        + "\"value\":1},\n {\"_type\":\"aNewValue\"}]}"));
        assertTrue(e.getMessage().contains("no reader rule for value specification _type 'aNewValue'"), e.getMessage());
        assertTrue(e.getMessage().endsWith(", at line 3, column 2"), e.getMessage());
    }

    @Test
    void aRuleCheckingWhatItReadIsRefusedAtItsObject() {
        // a string the wire never spells (multiLine:false), refused by its rule's own check, which holds no value to
        // name: the place of the object the rule reads, on the second line at column 9 -- named once
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ProtocolReader.lambda("{\"_type\":\"lambda\",\"parameters\":[],\n\"body\":[{\"_type\":\"string\","
                        + "\"value\":\"a\",\"multiLine\":false}]}"));
        assertTrue(e.getMessage().contains("multiLine:false"), e.getMessage());
        assertTrue(e.getMessage().endsWith(", at line 2, column 9"), e.getMessage());
        assertEquals(1, e.getMessage().split(", at line ", -1).length - 1, e.getMessage());
    }

    /** A request's parameter value is bound as the let the reader reads of
     *  {@code {"_type":"func","function":"letFunction","parameters":[{"_type":"string","value":name}, value]}} (the
     *  JSON the edge wrote into the lambda's until 2026-12-16), from its place in a request's text and from a tree
     *  alike. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"_type\":\"string\",\"value\":\"EMEA\"}",
            "{\"_type\":\"integer\",\"value\":5}",
            "{\"_type\":\"collection\",\"multiplicity\":{\"lowerBound\":1,\"upperBound\":1},\"values\":"
                    + "[{\"_type\":\"string\",\"value\":\"Alpha\"}]}",
            "{\"_type\":\"strictDate\",\"value\":\"2026-12-16\"}",
            "{\"_type\":\"classInstance\",\"type\":\"colSpec\",\"value\":{\"name\":\"a\"}}",
            "{\"_type\":\"property\",\"property\":\"EMEA\",\"parameters\":[{\"_type\":\"packageableElementPtr\","
                    + "\"fullPath\":\"my::Region\"}]}"})
    void aParameterValueIsBoundAsTheLetTheReaderReads(String value) {
        ValueSpecification read = ProtocolReader.valueSpec(Json.parse("{\"_type\":\"func\",\"function\":\"letFunction\","
                + "\"parameters\":[{\"_type\":\"string\",\"value\":\"x\"}," + value + "]}"));
        String request = "{\"parameterValues\": [{\"name\": \"x\", \"value\": " + value + "}]}";
        assertEquals(read, ProtocolReader.let("x", request, request.indexOf(value)));
        assertEquals(read, ProtocolReader.let("x", Json.parse(value)));
    }

    @Test
    void theTextAndTheTreeReadTheSameModel() {
        String json = SourceInformation.stripAll(PmcdParser.parseDocument("""
                Class my::A
                {
                  name: String[1];
                  derived() {$this.name + '!'}: String[1];
                }
                function my::f(r: meta::pure::mapping::Result[1]): Any[*] { $r.values }
                """));
        assertEquals(ProtocolEmitter.emit(ModelReader.read(Json.parse(json, new Json.Config(4096)))),
                ProtocolEmitter.emit(ModelReader.read(json)));
    }
}
