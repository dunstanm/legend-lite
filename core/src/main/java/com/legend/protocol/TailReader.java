// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol;

import com.legend.json.Json;
import com.legend.json.JsonCursor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The small tail-section elements read back -- the mirror of {@link TailEmitter}'s {@code text},
 * {@code generationSpecification}, {@code fileGeneration}, {@code deephavenStore},
 * {@code elasticsearch7Store}, {@code MongoDatabase}, {@code externalFormatSchemaSet}, {@code binding},
 * the ServiceStore {@code serviceStore} and the {@code diagram}. The engine serializer's DOUBLED keys
 * ({@code _type}, {@code _pure_protocol_type}) arrive once (a JSON object keeps one of each) and are
 * written twice again by the emitter. Each object is one switch over its fields ({@link Fields}).
 */
final class TailReader {

    private TailReader() {
    }

    static Protocol.Element text(Fields w) {
        String pkg = null;
        String name = null;
        String type = null;
        String content = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "type" -> type = w.str();
                case "content" -> content = w.str();
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new Protocol.PText(w.need(pkg, "package"), w.need(name, "name"), type, w.need(content, "content"),
                pos);
    }

    static Protocol.Element generationSpecification(Fields w) {
        String pkg = null;
        String name = null;
        List<Protocol.PGenerationNode> nodes = null;
        List<Protocol.PPointer> files = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "generationNodes" -> nodes = w.objects("generation node", TailReader::generationNode);
                case "fileGenerations" -> files = w.objects("file generation pointer", TailReader::fileGenerationPtr);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new Protocol.PGenerationSpecification(w.need(pkg, "package"), w.need(name, "name"),
                w.need(nodes, "generationNodes"), w.need(files, "fileGenerations"), pos);
    }

    private static Protocol.PGenerationNode generationNode(Fields g) {
        String element = null;
        String id = null;
        SourceInfo pos = null;
        for (String k; (k = g.next()) != null; ) {
            switch (k) {
                case "generationElement" -> element = g.str();
                case "id" -> id = g.str();
                case "sourceInformation" -> pos = g.span();
                default -> throw g.unknown();
            }
        }
        // an id left out is the element, as the grammar defaults it; the engine's printer prints no id for either
        // (GenerationGrammarComposerExtension)
        String e = g.need(element, "generationElement");
        return new Protocol.PGenerationNode(e, id == null ? e : id, pos);
    }

    private static Protocol.PPointer fileGenerationPtr(Fields p) {
        boolean type = false;
        String path = null;
        SourceInfo pos = null;
        for (String k; (k = p.next()) != null; ) {
            switch (k) {
                case "type" -> {
                    p.constant("FILE_GENERATION");
                    type = true;
                }
                case "path" -> path = p.str();
                case "sourceInformation" -> pos = p.span();
                default -> throw p.unknown();
            }
        }
        p.need(type, "type");
        return new Protocol.PPointer("FILE_GENERATION", p.need(path, "path"), pos);
    }

    static Protocol.Element fileGeneration(Fields w) {
        String pkg = null;
        String name = null;
        String type = null;
        SourceInfo typePos = null;
        String outputPath = null;
        List<String> scope = null;
        List<Protocol.PConfigProperty> properties = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "type" -> type = w.str();
                case "typeSourceInformation" -> typePos = w.span();
                case "generationOutputPath" -> outputPath = w.str();
                case "scopeElements" -> scope = w.strings();
                case "configurationProperties" -> properties = w.objects("configuration property",
                        TailReader::configProperty);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new Protocol.PFileGeneration(w.need(pkg, "package"), w.need(name, "name"), w.need(type, "type"),
                typePos, outputPath, w.need(scope, "scopeElements"), w.need(properties, "configurationProperties"),
                pos);
    }

    private static Protocol.PConfigProperty configProperty(Fields p) {
        String name = null;
        Protocol.PConfigValue value = null;
        SourceInfo pos = null;
        for (String k; (k = p.next()) != null; ) {
            switch (k) {
                case "name" -> name = p.str();
                case "value" -> value = configValue(p.value());
                case "sourceInformation" -> pos = p.span();
                default -> throw p.unknown();
            }
        }
        return new Protocol.PConfigProperty(p.need(name, "name"), p.need(value, "value"), pos);
    }

    /**
     * A config value as the engine's {@code ConfigurationProperty.ValueDeserializer} reads it, the cursor at it: an
     * integer, a boolean, a list of strings, a map of strings, and anything else as its text -- a string, and also a
     * decimal (its token as written). A {@code null} never reaches that deserializer: the value is Java null. A list
     * or map holding anything but strings the engine refuses.
     */
    private static Protocol.PConfigValue configValue(JsonCursor c) {
        switch (c.kind()) {
            case JsonCursor.STRING -> {
                return new Protocol.PConfigValue.PCString(c.string());
            }
            case JsonCursor.NULL -> {
                c.nul();
                return new Protocol.PConfigValue.PCNull();
            }
            case JsonCursor.NUMBER -> {
                Json.Num n = c.number();
                if (n.isInteger()) {
                    return new Protocol.PConfigValue.PCInteger(n.longValue());
                }
                // the token as written: the engine's getText (the parser keeps every number's token)
                return new Protocol.PConfigValue.PCString(n.token() != null ? n.token()
                        : Double.toString(n.doubleValue()));
            }
            case JsonCursor.TRUE, JsonCursor.FALSE -> {
                return new Protocol.PConfigValue.PCBoolean(c.bool());
            }
            case JsonCursor.ARRAY -> {
                List<String> out = new ArrayList<>();
                c.enterArray();
                while (c.nextItem()) {
                    if (c.kind() != JsonCursor.STRING) {
                        int at = c.offset();
                        throw Fields.refuseAt("a configuration list item that is not a string: " + Fields.abbreviate(c),
                                c, at);
                    }
                    out.add(c.string());
                }
                return new Protocol.PConfigValue.PCStrings(out);
            }
            default -> {
                LinkedHashMap<String, String> out = new LinkedHashMap<>();
                c.enterObject();
                for (String k; (k = c.nextKey()) != null; ) {
                    if (c.kind() != JsonCursor.STRING) {
                        throw Fields.refuseAt("a configuration map value that is not a string: " + k, c, c.offset());
                    }
                    out.put(k, c.string());
                }
                return new Protocol.PConfigValue.PCMap(out);
            }
        }
    }

    // ---------------------------------------------------------------------
    // Stores
    // ---------------------------------------------------------------------

    static Protocol.Element deephavenStore(Fields w) {
        boolean included = false;
        String pkg = null;
        String name = null;
        List<Protocol.PDeephavenDatabase.PDeephavenTable> tables = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "includedStores" -> {
                    w.emptyArray();
                    included = true;
                }
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "tables" -> tables = w.objects("Deephaven table", TailReader::deephavenTable);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        w.need(included, "includedStores");
        return new Protocol.PDeephavenDatabase(w.need(pkg, "package"), w.need(name, "name"), w.need(tables, "tables"),
                pos);
    }

    private static Protocol.PDeephavenDatabase.PDeephavenTable deephavenTable(Fields t) {
        String name = null;
        List<Protocol.PDeephavenColumn> columns = null;
        for (String k; (k = t.next()) != null; ) {
            switch (k) {
                case "name" -> name = t.str();
                case "columns" -> columns = t.objects("Deephaven column", TailReader::deephavenColumn);
                default -> throw t.unknown();
            }
        }
        return new Protocol.PDeephavenDatabase.PDeephavenTable(t.need(name, "name"), t.need(columns, "columns"));
    }

    /** A Deephaven column type: its kind, and precision and scale (both or neither). */
    private record DeephavenType(String kind, @com.legend.base.Nullable Integer precision,
            @com.legend.base.Nullable Integer scale) {
    }

    /** A column's type: its {@code _type} (written twice) is the kind; precision and scale come together. */
    private static Protocol.PDeephavenColumn deephavenColumn(Fields c) {
        c.type("column");
        DeephavenType type = null;
        String name = null;
        for (String k; (k = c.next()) != null; ) {
            switch (k) {
                case "type" -> type = c.obj(TailReader::deephavenType);
                case "name" -> name = c.str();
                default -> throw c.unknown();
            }
        }
        DeephavenType t = c.need(type, "type");
        return new Protocol.PDeephavenColumn(c.need(name, "name"), t.kind(), t.precision(), t.scale());
    }

    private static DeephavenType deephavenType(Fields t) {
        String kind = t.type();
        if (kind == null) {
            throw t.refuseHere("a Deephaven column type without its _type");
        }
        Integer precision = null;
        Integer scale = null;
        for (String k; (k = t.next()) != null; ) {
            switch (k) {
                case "precision" -> precision = t.integer();
                case "scale" -> scale = t.integer();
                default -> throw t.unknown();
            }
        }
        if ((precision == null) != (scale == null)) {
            throw Fields.refuse("a Deephaven column with one of precision/scale (the wire writes both or neither)");
        }
        return new DeephavenType(kind, precision, scale);
    }

    static Protocol.Element elasticsearchStore(Fields w) {
        boolean included = false;
        String pkg = null;
        String name = null;
        List<Protocol.PElasticsearch7Cluster.PEsIndex> indices = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "includedStores" -> {
                    w.emptyArray();
                    included = true;
                }
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "indices" -> indices = w.objects("Elasticsearch index", TailReader::esIndex);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        w.need(included, "includedStores");
        return new Protocol.PElasticsearch7Cluster(w.need(pkg, "package"), w.need(name, "name"),
                w.need(indices, "indices"), pos);
    }

    private static Protocol.PElasticsearch7Cluster.PEsIndex esIndex(Fields i) {
        String name = null;
        List<Protocol.PElasticsearch7Cluster.PEsProperty> properties = null;
        for (String k; (k = i.next()) != null; ) {
            switch (k) {
                case "indexName" -> name = i.str();
                case "properties" -> properties = i.objects("Elasticsearch index property",
                        TailReader::esIndexProperty);
                default -> throw i.unknown();
            }
        }
        return new Protocol.PElasticsearch7Cluster.PEsIndex(i.need(name, "indexName"),
                i.need(properties, "properties"));
    }

    /** A property and its name: the name ({@code propertyName}) written after it is read first ({@link Fields#hold}). */
    private static Protocol.PElasticsearch7Cluster.PEsProperty esIndexProperty(Fields p) {
        String name = null;
        long held = Fields.NONE;
        for (String k; (k = p.next()) != null; ) {
            switch (k) {
                case "propertyName" -> name = p.str();
                case "property" -> held = p.hold();
                default -> throw p.unknown();
            }
        }
        String n = p.need(name, "propertyName");
        if (held == Fields.NONE) {
            throw p.refuseHere(p.where() + " has no 'property'");
        }
        return p.at(held, "property", c -> esProperty(n, c));
    }

    /**
     * {@code {"<wireKey>":{"_pure_protocol_type":..,"fields"?:{..},"properties"?:{..},"type":..}}}, the cursor at it:
     * the one key is the property's wire key; the child maps are keyed by property name (written sorted).
     */
    private static Protocol.PElasticsearch7Cluster.PEsProperty esProperty(String name, JsonCursor c) {
        return Fields.open(c, "Elasticsearch property " + name).read(holder -> {
            String wireKey = holder.next();
            if (wireKey == null) {
                throw holder.refuseHere("an Elasticsearch property holder with 0 keys");
            }
            Protocol.PElasticsearch7Cluster.PEsProperty out = holder.obj(body -> esBody(name, wireKey, body));
            if (holder.next() != null) {
                throw holder.refuseHere("an Elasticsearch property holder with more than one key");
            }
            return out;
        });
    }

    private static Protocol.PElasticsearch7Cluster.PEsProperty esBody(String name, String wireKey, Fields body) {
        String protocolType = null;
        List<Protocol.PElasticsearch7Cluster.PEsProperty> fields = null;
        List<Protocol.PElasticsearch7Cluster.PEsProperty> children = null;
        String type = null;
        for (String k; (k = body.next()) != null; ) {
            switch (k) {
                case "_pure_protocol_type" -> protocolType = body.str();
                case "fields" -> fields = body.obj(TailReader::esChildren);
                case "properties" -> children = body.obj(TailReader::esChildren);
                case "type" -> type = body.str();
                default -> throw body.unknown();
            }
        }
        return new Protocol.PElasticsearch7Cluster.PEsProperty(name, wireKey,
                body.need(protocolType, "_pure_protocol_type"), body.need(type, "type"), fields, children);
    }

    private static List<Protocol.PElasticsearch7Cluster.PEsProperty> esChildren(Fields m) {
        Map<String, Protocol.PElasticsearch7Cluster.PEsProperty> out = new LinkedHashMap<>();
        for (String child; (child = m.next()) != null; ) {
            out.put(child, esProperty(child, m.value()));
        }
        return new ArrayList<>(out.values());
    }

    static Protocol.Element mongoDatabase(Fields w) {
        boolean included = false;
        boolean views = false;
        String pkg = null;
        String name = null;
        List<Protocol.PMongoDatabase.PMongoCollection> collections = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "includedStores" -> {
                    w.emptyArray();
                    included = true;
                }
                case "views" -> {
                    w.emptyArray();
                    views = true;
                }
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "collections" -> collections = w.objects("MongoDB collection", TailReader::mongoCollection);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        w.need(included, "includedStores");
        w.need(views, "views");
        return new Protocol.PMongoDatabase(w.need(pkg, "package"), w.need(name, "name"),
                w.need(collections, "collections"), pos);
    }

    /** A collection's validator: its action, level and schema. */
    private record Validator(String action, String level, Protocol.PBsonSchema schema) {
    }

    private static Protocol.PMongoDatabase.PMongoCollection mongoCollection(Fields c) {
        Validator validator = null;
        String name = null;
        for (String k; (k = c.next()) != null; ) {
            switch (k) {
                case "validator" -> validator = c.obj(TailReader::validator);
                case "name" -> name = c.str();
                default -> throw c.unknown();
            }
        }
        Validator v = c.need(validator, "validator");
        return new Protocol.PMongoDatabase.PMongoCollection(c.need(name, "name"), v.level(), v.action(), v.schema());
    }

    private static Validator validator(Fields v) {
        String action = null;
        String level = null;
        Protocol.PBsonSchema schema = null;
        for (String k; (k = v.next()) != null; ) {
            switch (k) {
                case "validationAction" -> action = v.str();
                case "validationLevel" -> level = v.str();
                case "validatorExpression" -> schema = v.obj(TailReader::validatorExpression);
                default -> throw v.unknown();
            }
        }
        return new Validator(v.need(action, "validationAction"), v.need(level, "validationLevel"),
                v.need(schema, "validatorExpression"));
    }

    private static Protocol.PBsonSchema validatorExpression(Fields e) {
        e.type("jsonSchemaExpression");
        Protocol.PBsonSchema schema = null;
        for (String k; (k = e.next()) != null; ) {
            if (k.equals("schemaExpression")) {
                schema = bson(e.value());
            } else {
                throw e.unknown();
            }
        }
        return e.need(schema, "schemaExpression");
    }

    /** The fields every BSON schema node writes empty ({@code _enum} .. {@code oneOf}), and an array's two
     *  constants, each a bit of what was seen. */
    private static final int ENUM = 1;
    private static final int ALL_OF = 2;
    private static final int ANY_OF = 4;
    private static final int ONE_OF = 8;
    private static final int ADDITIONAL_ITEMS = 16;
    private static final int UNIQUE_ITEMS = 32;

    /** A BSON schema node, the cursor at it: object kinds carry properties/required/title; arrays carry their
     *  defaults. */
    private static Protocol.PBsonSchema bson(JsonCursor c) {
        Fields s = Fields.open(c, "BSON schema");
        String type = s.type();
        if (type == null) {
            throw s.refuseHere("a BSON schema node without its _type");
        }
        boolean object = "schema".equals(type) || "objectType".equals(type);
        boolean array = "arrayType".equals(type);
        return s.read(x -> {
            int seen = 0;
            Boolean additional = null;
            List<Map.Entry<String, Protocol.PBsonSchema>> properties = null;
            List<String> required = null;
            String title = null;
            String description = null;
            Long minLength = null;
            Long maxLength = null;
            List<Protocol.PBsonSchema> items = null;
            for (String k; (k = x.next()) != null; ) {
                switch (k) {
                    case "_enum" -> seen |= empty(x, ENUM);
                    case "allOf" -> seen |= empty(x, ALL_OF);
                    case "anyOf" -> seen |= empty(x, ANY_OF);
                    case "oneOf" -> seen |= empty(x, ONE_OF);
                    case "additionalItemsAllowed" -> seen |= constantFalse(x, array, ADDITIONAL_ITEMS);
                    case "uniqueItems" -> seen |= constantFalse(x, array, UNIQUE_ITEMS);
                    case "additionalPropertiesAllowed" -> {
                        if (!object) {
                            throw x.unknown();
                        }
                        additional = x.bool();
                    }
                    case "properties" -> {
                        if (!object) {
                            throw x.unknown();
                        }
                        properties = x.objects("BSON property", TailReader::bsonProperty);
                    }
                    case "required" -> {
                        if (!object) {
                            throw x.unknown();
                        }
                        required = x.strings();
                    }
                    case "title" -> {
                        if (!object) {
                            throw x.unknown();
                        }
                        title = x.str();
                    }
                    case "description" -> description = x.str();
                    case "minLength" -> minLength = x.lng();
                    case "maxLength" -> maxLength = x.lng();
                    case "items" -> {
                        // read here, not through Fields.list and a method reference: two stack frames fewer a level
                        // of nesting (PR #322's second audit, S1)
                        JsonCursor a = x.array();
                        items = new ArrayList<>(4);
                        while (a.nextItem()) {
                            items.add(bson(a));
                        }
                    }
                    default -> throw x.unknown();
                }
            }
            x.need((seen & ENUM) != 0, "_enum");
            x.need((seen & ALL_OF) != 0, "allOf");
            x.need((seen & ANY_OF) != 0, "anyOf");
            x.need((seen & ONE_OF) != 0, "oneOf");
            if (array) {
                x.need((seen & ADDITIONAL_ITEMS) != 0, "additionalItemsAllowed");
                x.need((seen & UNIQUE_ITEMS) != 0, "uniqueItems");
            }
            boolean additionalAllowed = false;
            List<Map.Entry<String, Protocol.PBsonSchema>> props = new ArrayList<>();
            List<String> req = List.of();
            if (object) {
                additionalAllowed = x.need(additional, "additionalPropertiesAllowed");
                props = x.need(properties, "properties");
                req = x.need(required, "required");
            }
            return new Protocol.PBsonSchema(type, additionalAllowed, props, req, title, description, minLength,
                    maxLength, items);
        });
    }

    private static int empty(Fields x, int bit) {
        x.emptyArray();
        return bit;
    }

    private static int constantFalse(Fields x, boolean array, int bit) {
        if (!array) {
            throw x.unknown();
        }
        x.constant(false);
        return bit;
    }

    private static Map.Entry<String, Protocol.PBsonSchema> bsonProperty(Fields e) {
        String key = null;
        Protocol.PBsonSchema value = null;
        for (String k; (k = e.next()) != null; ) {
            switch (k) {
                case "key" -> key = e.str();
                case "value" -> value = bson(e.value());
                default -> throw e.unknown();
            }
        }
        return Map.entry(e.need(key, "key"), e.need(value, "value"));
    }

    static Protocol.Element schemaSet(Fields w) {
        String pkg = null;
        String name = null;
        String format = null;
        List<Protocol.PSchema> schemas = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "format" -> format = w.str();
                case "schemas" -> schemas = w.objects("schema", TailReader::schema);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new Protocol.PSchemaSet(w.need(pkg, "package"), w.need(name, "name"), w.need(format, "format"),
                w.need(schemas, "schemas"), pos);
    }

    private static Protocol.PSchema schema(Fields s) {
        String id = null;
        String location = null;
        String content = null;
        SourceInfo contentPos = null;
        SourceInfo pos = null;
        for (String k; (k = s.next()) != null; ) {
            switch (k) {
                case "id" -> id = s.str();
                case "location" -> location = s.str();
                case "content" -> content = s.str();
                case "contentSourceInformation" -> contentPos = s.span();
                case "sourceInformation" -> pos = s.span();
                default -> throw s.unknown();
            }
        }
        return new Protocol.PSchema(id, location, s.need(content, "content"), contentPos, pos);
    }

    /** A binding's model unit: the elements it includes and excludes. */
    private record ModelUnit(List<String> includes, List<String> excludes) {
    }

    static Protocol.Element binding(Fields w) {
        ModelUnit unit = null;
        String pkg = null;
        String name = null;
        String schemaSet = null;
        String schemaId = null;
        String contentType = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "modelUnit" -> unit = w.obj(TailReader::modelUnit);
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "schemaSet" -> schemaSet = w.str();
                case "schemaId" -> schemaId = w.str();
                case "contentType" -> contentType = w.str();
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        ModelUnit u = w.need(unit, "modelUnit");
        return new Protocol.PBinding(w.need(pkg, "package"), w.need(name, "name"), schemaSet, schemaId,
                w.need(contentType, "contentType"), u.includes(), u.excludes(), pos);
    }

    private static ModelUnit modelUnit(Fields unit) {
        List<String> excludes = null;
        List<String> includes = null;
        for (String k; (k = unit.next()) != null; ) {
            switch (k) {
                case "packageableElementExcludes" -> excludes = unit.strings();
                case "packageableElementIncludes" -> includes = unit.strings();
                default -> throw unit.unknown();
            }
        }
        return new ModelUnit(unit.need(includes, "packageableElementIncludes"),
                unit.need(excludes, "packageableElementExcludes"));
    }

    // ---------------------------------------------------------------------
    // ###ServiceStore
    // ---------------------------------------------------------------------

    static Protocol.Element serviceStore(Fields w) {
        boolean included = false;
        String pkg = null;
        String name = null;
        String description = null;
        List<Protocol.PServiceStoreElement> elements = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "includedStores" -> {
                    w.emptyArray();
                    included = true;
                }
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                // a description: the engine's parser writes none; lite's dialect does (S89), into the engine's own
                // field
                case "description" -> description = w.str();
                case "elements" -> elements = w.list(TailReader::serviceStoreElement);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        w.need(included, "includedStores");
        return new Protocol.PServiceStoreDefinition(w.need(pkg, "package"), w.need(name, "name"), description,
                w.need(elements, "elements"), pos);
    }

    private static Protocol.PServiceStoreElement serviceStoreElement(JsonCursor c) {
        Fields e = Fields.open(c, "service store element");
        String type = e.type();
        if ("serviceGroup".equals(type)) {
            return e.read(TailReader::serviceGroup);
        }
        if (!"service".equals(type)) {
            throw e.refuseHere("no reader rule for service store element _type '" + type + "'");
        }
        return e.read(TailReader::service);
    }

    private static Protocol.PServiceStoreElement serviceGroup(Fields e) {
        String id = null;
        String path = null;
        List<Protocol.PServiceStoreElement> elements = null;
        SourceInfo pos = null;
        for (String k; (k = e.next()) != null; ) {
            switch (k) {
                case "id" -> id = e.str();
                case "path" -> path = e.str();
                case "elements" -> elements = e.list(TailReader::serviceStoreElement);
                case "sourceInformation" -> pos = e.span();
                default -> throw e.unknown();
            }
        }
        return new Protocol.PSsServiceGroup(e.need(id, "id"), e.need(path, "path"), e.need(elements, "elements"), pos);
    }

    private static Protocol.PServiceStoreElement service(Fields e) {
        boolean security = false;
        Protocol.PSsTypeRef body = null;
        String id = null;
        String path = null;
        String method = null;
        List<Protocol.PSsParam> parameters = null;
        Protocol.PSsTypeRef response = null;
        SourceInfo pos = null;
        for (String k; (k = e.next()) != null; ) {
            switch (k) {
                case "security" -> {
                    e.emptyArray();
                    security = true;
                }
                case "requestBody" -> body = typeRef(e.value());
                case "id" -> id = e.str();
                case "path" -> path = e.str();
                case "method" -> method = e.str();
                case "parameters" -> parameters = e.objects("service store parameter", TailReader::ssParam);
                case "response" -> response = typeRef(e.value());
                case "sourceInformation" -> pos = e.span();
                default -> throw e.unknown();
            }
        }
        e.need(security, "security");
        return new Protocol.PSsService(e.need(id, "id"), e.need(path, "path"), body, e.need(method, "method"),
                parameters, e.need(response, "response"), List.of(), pos);
    }

    /** A parameter's serialization format: explode and style, each with its span. */
    private record Format(@com.legend.base.Nullable Boolean explode, @com.legend.base.Nullable SourceInfo explodeSpan,
            @com.legend.base.Nullable String style, @com.legend.base.Nullable SourceInfo styleSpan) {
    }

    private static Protocol.PSsParam ssParam(Fields p) {
        Format format = null;
        String name = null;
        Protocol.PSsTypeRef type = null;
        Boolean allowReserved = null;
        Boolean required = null;
        String location = null;
        String enumeration = null;
        SourceInfo pos = null;
        for (String k; (k = p.next()) != null; ) {
            switch (k) {
                case "serializationFormat" -> format = p.obj(TailReader::format);
                case "name" -> name = p.str();
                case "type" -> type = typeRef(p.value());
                case "allowReserved" -> allowReserved = p.bool();
                case "required" -> required = p.bool();
                case "location" -> location = p.str();
                case "enumeration" -> enumeration = p.str();
                case "sourceInformation" -> pos = p.span();
                default -> throw p.unknown();
            }
        }
        Format f = p.need(format, "serializationFormat");
        return new Protocol.PSsParam(p.need(name, "name"), p.need(type, "type"), allowReserved, required,
                p.need(location, "location"), f.style(), f.styleSpan(), f.explode(), f.explodeSpan(), enumeration, pos);
    }

    private static Format format(Fields f) {
        Boolean explode = null;
        SourceInfo explodeSpan = null;
        String style = null;
        SourceInfo styleSpan = null;
        for (String k; (k = f.next()) != null; ) {
            switch (k) {
                case "explode" -> explode = f.bool();
                case "explodeSourceInformation" -> explodeSpan = f.span();
                case "style" -> style = f.str();
                case "styleSourceInformation" -> styleSpan = f.span();
                default -> throw f.unknown();
            }
        }
        return new Format(explode, explodeSpan, style, styleSpan);
    }

    /**
     * A type reference, the cursor at it: {@code complex} (a class through a binding), or a primitive whose wire
     * {@code _type} is its name in lower case (read back with the grammar's initial capital).
     */
    private static Protocol.PSsTypeRef typeRef(JsonCursor c) {
        Fields t = Fields.open(c, "service store type");
        String type = t.type();
        if (type == null || type.isEmpty()) {
            throw t.refuseHere("a service store type without its _type");
        }
        boolean complex = "complex".equals(type);
        return t.read(x -> {
            String cls = null;
            String binding = null;
            Boolean list = null;
            SourceInfo pos = null;
            for (String k; (k = x.next()) != null; ) {
                if (k.equals("list")) {
                    list = x.bool();
                } else if (k.equals("sourceInformation")) {
                    pos = x.span();
                } else if (complex && k.equals("type")) {
                    cls = x.str();
                } else if (complex && k.equals("binding")) {
                    binding = x.str();
                } else {
                    throw x.unknown();
                }
            }
            boolean l = x.need(list, "list");
            if (complex) {
                return new Protocol.PSsTypeRef(null, x.need(cls, "type"), x.need(binding, "binding"), l, pos);
            }
            String primitive = Character.toUpperCase(type.charAt(0)) + type.substring(1);
            return new Protocol.PSsTypeRef(primitive, null, null, l, pos);
        });
    }

    // ---------------------------------------------------------------------
    // ###Diagram
    // ---------------------------------------------------------------------

    static Protocol.Element diagram(Fields w) {
        String pkg = null;
        String name = null;
        List<Protocol.PClassView> classViews = null;
        List<Protocol.PPropertyView> propertyViews = null;
        List<Protocol.PGeneralizationView> generalizationViews = null;
        SourceInfo pos = null;
        for (String k; (k = w.next()) != null; ) {
            switch (k) {
                case "package" -> pkg = w.str();
                case "name" -> name = w.str();
                case "classViews" -> classViews = w.objects("class view", TailReader::classView);
                case "propertyViews" -> propertyViews = w.objects("property view", TailReader::propertyView);
                case "generalizationViews" -> generalizationViews = w.objects("generalization view",
                        TailReader::generalizationView);
                case "sourceInformation" -> pos = w.span();
                default -> throw w.unknown();
            }
        }
        return new Protocol.PDiagram(w.need(pkg, "package"), w.need(name, "name"), w.need(classViews, "classViews"),
                w.need(propertyViews, "propertyViews"), w.need(generalizationViews, "generalizationViews"), pos);
    }

    /** Two numbers of a diagram: a position's x and y, a rectangle's width and height, a point. */
    private record Pair(double a, double b) {
    }

    private static Pair pair(Fields p, String a, String b) {
        Double first = null;
        Double second = null;
        for (String k; (k = p.next()) != null; ) {
            if (k.equals(a)) {
                first = p.dbl();
            } else if (k.equals(b)) {
                second = p.dbl();
            } else {
                throw p.unknown();
            }
        }
        return new Pair(p.need(first, a), p.need(second, b));
    }

    private static Protocol.PClassView classView(Fields v) {
        Pair position = null;
        Pair rectangle = null;
        String id = null;
        String cls = null;
        SourceInfo classPos = null;
        Boolean hideProperties = null;
        Boolean hideStereotypes = null;
        Boolean hideTaggedValues = null;
        SourceInfo pos = null;
        for (String k; (k = v.next()) != null; ) {
            switch (k) {
                case "position" -> position = v.obj(p -> pair(p, "x", "y"));
                case "rectangle" -> rectangle = v.obj(r -> pair(r, "width", "height"));
                case "id" -> id = v.str();
                case "class" -> cls = v.str();
                case "classSourceInformation" -> classPos = v.span();
                case "hideProperties" -> hideProperties = v.bool();
                case "hideStereotypes" -> hideStereotypes = v.bool();
                case "hideTaggedValues" -> hideTaggedValues = v.bool();
                case "sourceInformation" -> pos = v.span();
                default -> throw v.unknown();
            }
        }
        Pair xy = v.need(position, "position");
        Pair size = v.need(rectangle, "rectangle");
        return new Protocol.PClassView(v.need(id, "id"), v.need(cls, "class"), classPos, hideProperties,
                hideStereotypes, hideTaggedValues, xy.a(), xy.b(), size.a(), size.b(), pos);
    }

    /** A property view's property: its class, name and span. */
    private record ViewProperty(String cls, String property, @com.legend.base.Nullable SourceInfo span) {
    }

    private static Protocol.PPropertyView propertyView(Fields v) {
        ViewProperty property = null;
        String source = null;
        SourceInfo sourcePos = null;
        String target = null;
        SourceInfo targetPos = null;
        List<Protocol.PDiagramPoint> points = null;
        SourceInfo pos = null;
        for (String k; (k = v.next()) != null; ) {
            switch (k) {
                case "property" -> property = v.obj(TailReader::viewProperty);
                case "sourceView" -> source = v.str();
                case "sourceViewSourceInformation" -> sourcePos = v.span();
                case "targetView" -> target = v.str();
                case "targetViewSourceInformation" -> targetPos = v.span();
                case "line" -> points = v.obj(TailReader::points);
                case "sourceInformation" -> pos = v.span();
                default -> throw v.unknown();
            }
        }
        ViewProperty p = v.need(property, "property");
        return new Protocol.PPropertyView(p.cls(), p.property(), p.span(), v.need(source, "sourceView"), sourcePos,
                v.need(target, "targetView"), targetPos, v.need(points, "line"), pos);
    }

    private static ViewProperty viewProperty(Fields p) {
        String cls = null;
        String property = null;
        SourceInfo pos = null;
        for (String k; (k = p.next()) != null; ) {
            switch (k) {
                case "class" -> cls = p.str();
                case "property" -> property = p.str();
                case "sourceInformation" -> pos = p.span();
                default -> throw p.unknown();
            }
        }
        return new ViewProperty(p.need(cls, "class"), p.need(property, "property"), pos);
    }

    private static Protocol.PGeneralizationView generalizationView(Fields v) {
        String source = null;
        SourceInfo sourcePos = null;
        String target = null;
        SourceInfo targetPos = null;
        List<Protocol.PDiagramPoint> points = null;
        SourceInfo pos = null;
        for (String k; (k = v.next()) != null; ) {
            switch (k) {
                case "sourceView" -> source = v.str();
                case "sourceViewSourceInformation" -> sourcePos = v.span();
                case "targetView" -> target = v.str();
                case "targetViewSourceInformation" -> targetPos = v.span();
                case "line" -> points = v.obj(TailReader::points);
                case "sourceInformation" -> pos = v.span();
                default -> throw v.unknown();
            }
        }
        return new Protocol.PGeneralizationView(v.need(source, "sourceView"), sourcePos, v.need(target, "targetView"),
                targetPos, v.need(points, "line"), pos);
    }

    private static List<Protocol.PDiagramPoint> points(Fields line) {
        List<Protocol.PDiagramPoint> points = null;
        for (String k; (k = line.next()) != null; ) {
            if (k.equals("points")) {
                points = line.objects("point", p -> {
                    Pair xy = pair(p, "x", "y");
                    return new Protocol.PDiagramPoint(xy.a(), xy.b());
                });
            } else {
                throw line.unknown();
            }
        }
        return line.need(points, "points");
    }
}
