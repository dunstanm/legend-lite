// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol;

import com.legend.json.JsonCursor;
import com.legend.protocol.Protocol.PTestPayload;
import com.legend.protocol.spec.ValueSpecification;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static com.legend.protocol.DomainReader.orEmpty;

/**
 * A function's {@code functionTestSuite}s read back -- the mirror of {@link ProtocolEmitter}'s
 * {@code testSuite}, {@code assertion}, {@code testPayload} and {@code relationElement} rules. An
 * unnamed suite is written {@code "default"} and reads back unnamed; a test's single assertion is
 * always {@code "default"}. Each object is one switch over its fields ({@link Fields}).
 */
final class FunctionTestReader {

    private FunctionTestReader() {
    }

    /** A function test suite, the cursor at it. */
    static Protocol.PTestSuite testSuite(JsonCursor c) {
        return Fields.open(c, "function test suite").read(s -> {
            s.type("functionTestSuite");
            String id = null;
            SourceInfo pos = null;
            List<Protocol.PTestData> data = null;
            List<Protocol.PFunctionTest> tests = null;
            for (String k; (k = s.next()) != null; ) {
                switch (k) {
                    case "id" -> id = s.str();
                    case "sourceInformation" -> pos = s.span();
                    case "testData" -> data = s.objects("function test data", FunctionTestReader::testData);
                    case "tests" -> tests = s.objects("function test", FunctionTestReader::test);
                    default -> throw s.unknown();
                }
            }
            String name = s.need(id, "id");
            return new Protocol.PTestSuite("default".equals(name) ? null : name, pos, s.need(data, "testData"),
                    s.need(tests, "tests"));
        });
    }

    /** A store pointer as written: a bare path, or the pointer object's path, span and type. */
    private record Pointer(String path, boolean bare, @com.legend.base.Nullable SourceInfo span,
            @com.legend.base.Nullable String type) {
    }

    private static Pointer pointer(Fields d) {
        if (d.kind() == JsonCursor.STRING) {
            return new Pointer(d.str(), true, null, null);
        }
        return d.obj(p -> {
            String path = null;
            SourceInfo pos = null;
            String type = null;
            for (String k; (k = p.next()) != null; ) {
                switch (k) {
                    case "path" -> path = p.str();
                    case "sourceInformation" -> pos = p.span();
                    case "type" -> type = p.str();
                    default -> throw p.unknown();
                }
            }
            return new Pointer(p.need(path, "path"), false, pos, type);
        });
    }

    /**
     * A function test's data. Older JSON names the store in {@code store} ({@code StoreProviderPointer}: a bare path,
     * a STORE, or the pointer object), which the engine reads as the pointer and writes back as
     * {@code packageableElementPointer} ({@code Function.FunctionDeserializer}); it reads the newer key first, so
     * both at once is refused.
     */
    private static Protocol.PTestData testData(Fields d) {
        Pointer older = null;
        Pointer current = null;
        PTestPayload data = null;
        SourceInfo pos = null;
        for (String k; (k = d.next()) != null; ) {
            switch (k) {
                case "store" -> older = pointer(d);
                case "packageableElementPointer" -> current = pointer(d);
                case "data" -> data = payload(d.value());
                case "sourceInformation" -> pos = d.span();
                default -> throw d.unknown();
            }
        }
        if (older != null && current != null) {
            throw Fields.refuse("function test data with both 'packageableElementPointer' and the older 'store': the"
                    + " engine reads the first and drops the other");
        }
        // neither: refused, naming the current key
        Pointer p = d.need(current != null ? current : older, "packageableElementPointer");
        PTestPayload payload = d.need(data, "data");
        if (p.bare()) {
            // a bare path: under `store` a STORE (StoreProviderPointer's string creator), under
            // packageableElementPointer untyped (PackageableElementPointer's)
            return new Protocol.PTestData(p.path(), null, payload, current == null ? "STORE" : null, pos);
        }
        return new Protocol.PTestData(p.path(), p.span(), payload, p.type(), pos);
    }

    private static Protocol.PFunctionTest test(Fields t) {
        t.type("functionTest");
        boolean assertions = false;
        Protocol.PAssertion assertion = null;
        List<Protocol.PTestParam> params = null;
        String id = null;
        SourceInfo pos = null;
        String doc = null;
        for (String k; (k = t.next()) != null; ) {
            switch (k) {
                case "assertions" -> {
                    // none is read (the engine prints 'id | f() => ;'); more than one the engine's printer refuses
                    int n = t.count();
                    if (n > 1) {
                        throw Fields.refuse("a function test with " + n + " assertions (the grammar has one)");
                    }
                    JsonCursor a = t.array();
                    assertion = null;
                    if (a.nextItem()) {
                        assertion = assertion(a);
                        a.nextItem();
                    }
                    assertions = true;
                }
                case "parameters" -> {
                    params = t.objects("function test parameter", FunctionTestReader::param);
                    if (params.isEmpty()) {
                        throw Fields.refuse("a function test with an empty parameters array (the wire omits it)");
                    }
                }
                case "id" -> id = t.str();
                case "sourceInformation" -> pos = t.span();
                case "doc" -> doc = t.str();
                default -> throw t.unknown();
            }
        }
        t.need(assertions, "assertions");
        return new Protocol.PFunctionTest(t.need(id, "id"), pos, orEmpty(params), assertion, doc);
    }

    private static Protocol.PTestParam param(Fields p) {
        String name = null;
        ValueSpecification value = null;
        SourceInfo pos = null;
        for (String k; (k = p.next()) != null; ) {
            switch (k) {
                case "name" -> name = p.str();
                case "value" -> value = ProtocolReader.valueSpec(p.value());
                case "sourceInformation" -> pos = p.span();
                default -> throw p.unknown();
            }
        }
        return new Protocol.PTestParam(name, p.need(value, "value"), pos);
    }

    private static Protocol.PAssertion assertion(JsonCursor c) {
        Fields a = Fields.open(c, "function test assertion");
        String type = a.type();
        boolean equalTo = "equalTo".equals(type);
        boolean json = "equalToJson".equals(type);
        boolean relation = "equalToRelation".equals(type);
        if (!equalTo && !json && !relation) {
            throw a.refuseHere("no reader rule for function test assertion _type '" + type + "'");
        }
        return a.read(x -> {
            boolean id = false;
            SourceInfo span = null;
            ValueSpecification value = null;
            PTestPayload.ExternalFormat format = null;
            PTestPayload.RelationElement element = null;
            for (String k; (k = x.next()) != null; ) {
                switch (k) {
                    case "id" -> {
                        x.constant("default");
                        id = true;
                    }
                    case "sourceInformation" -> span = x.span();
                    case "expected" -> {
                        if (equalTo) {
                            value = ProtocolReader.valueSpec(x.value());
                        } else if (json) {
                            if (!(payload(x.value()) instanceof PTestPayload.ExternalFormat ef)) {
                                throw Fields.refuse("an equalToJson whose expected value is not externalFormat");
                            }
                            format = ef;
                        } else {
                            element = relationElement(x.value());
                        }
                    }
                    default -> throw x.unknown();
                }
            }
            x.need(id, "id");
            if (equalTo) {
                return new Protocol.PAssertion.EqualTo(x.need(value, "expected"), span);
            }
            if (json) {
                return new Protocol.PAssertion.EqualToJson(x.need(format, "expected"), span);
            }
            return new Protocol.PAssertion.EqualToRelation(x.need(element, "expected"), span);
        });
    }

    /** The reader rule for each test-data payload {@code _type}. */
    private static final Map<String, Function<Fields, PTestPayload>> PAYLOADS = Map.of(
            "externalFormat", FunctionTestReader::externalFormat,
            "reference", FunctionTestReader::reference,
            "relationAccessor", FunctionTestReader::relationAccessor,
            "modelStore", FunctionTestReader::modelStore,
            "relationalCSVData", FunctionTestReader::relationalCsv);

    /** A test-data payload, the cursor at it. */
    static PTestPayload payload(JsonCursor c) {
        Fields w = Fields.open(c, "test data");
        return w.read(PAYLOADS, w.type(), "test data");
    }

    private static PTestPayload.ExternalFormat externalFormat(Fields w) {
        String contentType = null;
        String data = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "contentType" -> contentType = w.str();
                case "data" -> data = w.str();
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new PTestPayload.ExternalFormat(w.need(contentType, "contentType"), w.need(data, "data"), pos);
    }

    private static PTestPayload relationAccessor(Fields w) {
        List<PTestPayload.RelationElement> elements = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "relationElements" -> elements = w.list(FunctionTestReader::relationElement);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new PTestPayload.RelationElements(w.need(elements, "relationElements"), pos);
    }

    private static PTestPayload modelStore(Fields w) {
        List<PTestPayload.ModelEmbedded> data = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "modelData" -> data = w.objects("model embedded data", FunctionTestReader::modelEmbedded);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new PTestPayload.ModelStoreData(w.need(data, "modelData"), pos);
    }

    private static PTestPayload relationalCsv(Fields w) {
        List<PTestPayload.CsvTable> tables = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "tables" -> tables = w.objects("csv table", FunctionTestReader::csvTable);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new PTestPayload.RelationalCsv(w.need(tables, "tables"), pos);
    }

    /**
     * A data-element reference: the pointer and the payload share one span; {@code DATA} is the default type. Older
     * JSON writes the bare path ({@code PackageableElementPointer}'s string creator): that DATA pointer, no span.
     */
    private static PTestPayload reference(Fields w) {
        String bare = null;
        DataPointer pointer = null;
        SourceInfo outer = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "dataElement" -> {
                    if (w.kind() == JsonCursor.STRING) {
                        bare = w.str();
                        pointer = null;
                    } else {
                        pointer = w.obj(FunctionTestReader::dataPointer);
                        bare = null;
                    }
                }
                case "sourceInformation" -> outer = w.span();
                default -> throw w.unknown();
            }
        }
        if (bare != null) {
            if (outer != null) {
                throw Fields.refuse("a reference to " + bare + " with a span and a bare path");
            }
            return new PTestPayload.Reference(bare, null, null);
        }
        DataPointer p = w.need(pointer, "dataElement");
        if (!java.util.Objects.equals(p.span(), outer)) {
            throw Fields.refuse("a reference whose pointer span " + p.span() + " is not its own " + outer);
        }
        return new PTestPayload.Reference(p.path(), "DATA".equals(p.type()) ? null : p.type(), outer);
    }

    /** A reference's data-element pointer: path, span and type. */
    private record DataPointer(String path, @com.legend.base.Nullable SourceInfo span, String type) {
    }

    private static DataPointer dataPointer(Fields de) {
        String path = null;
        SourceInfo pos = null;
        String type = null;
        for (String k; (k = de.next()) != null; ) {
            switch (k) {
                case "path" -> path = de.str();
                case "sourceInformation" -> pos = de.span();
                case "type" -> type = de.str();
                default -> throw de.unknown();
            }
        }
        return new DataPointer(de.need(path, "path"), pos, de.need(type, "type"));
    }

    private static PTestPayload.ModelEmbedded modelEmbedded(Fields m) {
        m.type("modelEmbeddedData");
        PTestPayload.ExternalFormat data = null;
        String model = null;
        SourceInfo pos = null;
        for (String k; (k = m.next()) != null; ) {
            switch (k) {
                case "data" -> {
                    if (!(payload(m.value()) instanceof PTestPayload.ExternalFormat ef)) {
                        throw Fields.refuse("model embedded data that is not externalFormat");
                    }
                    data = ef;
                }
                case "model" -> model = m.str();
                case "sourceInformation" -> pos = m.span();
                default -> throw m.unknown();
            }
        }
        return new PTestPayload.ModelEmbedded(m.need(model, "model"), m.need(data, "data"), pos);
    }

    private static PTestPayload.CsvTable csvTable(Fields t) {
        String schema = null;
        String table = null;
        String values = null;
        SourceInfo pos = null;
        for (String k; (k = t.next()) != null; ) {
            switch (k) {
                case "schema" -> schema = t.str();
                case "table" -> table = t.str();
                case "values" -> values = t.str();
                case "sourceInformation" -> pos = t.span();
                default -> throw t.unknown();
            }
        }
        return new PTestPayload.CsvTable(t.need(schema, "schema"), t.need(table, "table"), values, pos);
    }

    /** The bare columns/paths/rows shape -- every cell a string -- the cursor at it. */
    static PTestPayload.RelationElement relationElement(JsonCursor c) {
        return Fields.open(c, "relation element").read(r -> {
            List<List<String>> rows = null;
            List<String> columns = null;
            List<String> paths = null;
            SourceInfo pos = null;
            for (String k; (k = r.next()) != null; ) {
                switch (k) {
                    case "rows" -> rows = r.objects("relation row", FunctionTestReader::row);
                    case "columns" -> columns = r.strings();
                    case "paths" -> paths = r.strings();
                    case "sourceInformation" -> pos = r.span();
                    default -> throw r.unknown();
                }
            }
            return new PTestPayload.RelationElement(r.need(columns, "columns"), r.need(paths, "paths"),
                    r.need(rows, "rows"), pos);
        });
    }

    private static List<String> row(Fields rw) {
        List<String> values = null;
        for (String k; (k = rw.next()) != null; ) {
            if (k.equals("values")) {
                values = rw.strings();
            } else {
                throw rw.unknown();
            }
        }
        return rw.need(values, "values");
    }
}
