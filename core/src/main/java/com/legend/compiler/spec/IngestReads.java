// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.builtin.Pure;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.StoreCompiler;
import com.legend.compiler.element.TypedTable;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.FreeVars;
import com.legend.compiler.spec.typed.TypedAccessPointRead;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedExtend;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedFuncCol;
import com.legend.compiler.spec.typed.TypedGetAll;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSelect;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedTableReference;
import com.legend.compiler.spec.typed.TypedUserCall;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.LakehouseFeature;
import com.legend.error.NotImplementedException;
import com.legend.error.TypeInferenceException;
import com.legend.model.DatabaseDefinition;
import com.legend.model.IngestDefinition;
import com.legend.model.NativeFunctionDefinition;
import com.legend.protocol.IngestWords;
import com.legend.protocol.Protocol;
import com.legend.protocol.PureComposer;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.IngestAccessor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * An ingest's dataset read as a relation, {@code #I{ingest.DATASET}#}; the current rows of a relation that keeps
 * versions, {@code ->latest()}; the record of a dataset's batches, {@code #I{ingest.DATASET|metadata}#}; and a
 * dataset's rows as they were at a batch, {@code ->forVectorJSON(...)} (docs/designs/2026-12-22-lakehouse-end-to-end.md,
 * steps 1 and 2; register: ingest-accessor, lakehouse-latest, lakehouse-for-vector-json). None is typed by rules of its
 * own: the read is a read of the table the ingest makes, so it answers what {@code #>{ingest.DATASET}#} does, every
 * version the database keeps with the columns its write mode adds; the others are filters on the columns a batch
 * writes.
 */
final class IngestReads {

    private IngestReads() {
    }

    /** {@code read} as the read of its dataset's table that it is typed from, in the schema the ingest's dataset group
     *  names; an ingest or a dataset the model does not have, and what lite does not read of a dataset yet, refused by
     *  name. */
    static AppliedFunction table(ModelContext model, IngestAccessor read) {
        String written = PureComposer.valueSpecification(read, PureComposer.Style.STANDARD);
        IngestDefinition ingest = model.findIngest(read.ingest()).orElseThrow(() -> new TypeInferenceException(
                written + " reads the ingest " + read.ingest() + ", which the model does not declare"));
        List<String> datasets = ingest.ingest().datasets().stream().map(d -> d.name()).toList();
        if (!datasets.contains(read.dataset())) {
            throw new TypeInferenceException("the ingest " + read.ingest() + " has no dataset '" + read.dataset()
                    + "': its datasets are " + datasets);
        }
        IngestAccessor.Qualifier of = read.qualifier();
        if (of == IngestAccessor.Qualifier.INCOMING || of == IngestAccessor.Qualifier.INCOMING_MILESTONED) {
            throw new NotImplementedException(LakehouseFeature.MATERIALIZED_VIEWS, written
                    + " reads the batches an incremental materialized view has not read yet, and a refresh lands no"
                    + " incremental view yet: the dataset's rows are read without '|" + of.word() + "'");
        }
        String group = ingest.ingest().datasetGroup();
        return Calls.tableReference(read.ingest(), group == null ? read.dataset() : group + "." + read.dataset(),
                read.pos());
    }

    /** What {@code read} reads of its dataset, {@code rows} the read of the dataset's table: the rows, or the record of
     *  its batches. */
    static TypedSpec of(ModelContext model, IngestAccessor read, TypedSpec rows) {
        // legend-studio types a dataset's milestoned rows as its rows, and lite keeps one table a dataset
        return read.qualifier() == IngestAccessor.Qualifier.METADATA ? batchRecords(model,
                model.findIngest(read.ingest()).orElseThrow(), read.dataset(), (TypedTableReference) rows) : rows;
    }

    /** The rows of the record of batches that are of {@code rows}' dataset: every column of the record, none of them
     *  sure to hold a value, as legend-studio types them. */
    private static TypedSpec batchRecords(ModelContext model, IngestDefinition ingest, String dataset,
            TypedTableReference rows) {
        DatabaseDefinition.TableDefinition record = IngestDefinition.BATCH_RECORDS;
        TypedTable typed = StoreCompiler.table(new DatabaseDefinition.TableDefinition(record.name(), record.columns()
                .stream().map(c -> new DatabaseDefinition.ColumnDefinition(c.name(), c.dataType(), false, false))
                .toList()));
        String group = ingest.ingest().datasetGroup();
        TypedTableReference table = new TypedTableReference(rows.store(), group == null ? record.name()
                : group + "." + record.name(), new ExprType(new Type.GenericType(PlatformTypes.RELATION_STORE_ACCESSOR,
                        List.of(typed.rows())), rows.info().multiplicity()), true, null, typed.quotedColumns(), false,
                typed.storedTypes(), false, rows.quotedSchema(), List.of(), rows.connectedStore(), rows.table());
        TypedVariable r = new TypedVariable("r", ExprType.one(typed.rows()));
        return filter(table, typed.rows(), new TypedNativeCall(CallNodes.platformFunction(model,
                Pure.AND__BOOLEAN_1__BOOLEAN_1), List.of(recorded(model, r, IngestDefinition.RECORDED_INGEST,
                        ingest.qualifiedName()), recorded(model, r, IngestDefinition.RECORDED_DATASET, dataset)),
                ExprType.one(Type.Primitive.BOOLEAN), null));
    }

    /** Whether the batch record {@code r} says that its table holds {@code value}'s rows: {@code
     *  $r.additional_metadata->get(member)->to(@String) == value}. */
    private static TypedSpec recorded(ModelContext model, TypedVariable r, String member, String value) {
        ExprType text = ExprType.one(Type.Primitive.STRING);
        ExprType document = new ExprType(new Type.ClassType(PlatformTypes.VARIANT), Multiplicity.Bounded.ZERO_ONE);
        TypedSpec said = new TypedNativeCall(CallNodes.platformFunction(model, Pure.GET__VARIANT_0_1__STRING_1),
                List.of(new TypedPropertyAccess(r, "additional_metadata", document), new TypedCString(member, text)),
                document, null);
        TypedSpec name = new TypedCast(said, text.type(), new ExprType(text.type(), Multiplicity.Bounded.ZERO_ONE),
                com.legend.model.FunctionId.of(Pure.TO__VARIANT_0_1__T_0_1));
        return new TypedNativeCall(CallNodes.platformFunction(model, Pure.EQUAL__ANY_MANY__ANY_MANY),
                List.of(name, new TypedCString(value, text)), ExprType.one(Type.Primitive.BOOLEAN), null);
    }

    /** {@code relation}'s rows of which {@code keeps} holds, {@code keeps} written over the row {@code r}. */
    private static TypedFilter filter(TypedSpec relation, Type.RelationType row, TypedSpec keeps) {
        ExprType yes = ExprType.one(Type.Primitive.BOOLEAN);
        return new TypedFilter(relation, new TypedLambda(List.of("r"), List.of(keeps), ExprType.one(
                new Type.FunctionType(List.of(new Type.Param(row, Multiplicity.Bounded.ONE)),
                        new Type.Param(yes.type(), yes.multiplicity())))),
                ExprType.one(Type.relation(row)), TypedFilter.Stamp.NONE);
    }

    /** {@code relation->latest()}: the filter {@code LAKE_OUT_ID == 999999999}. A relation whose columns are not known,
     *  or that has no such column, or one that is no Integer, is refused by name. */
    static TypedSpec latest(Typer t, AppliedFunction af, Env env) {
        Application a = t.checkGeneric(af, env);
        TypedSpec relation = a.args().get(0);
        String keeps = "latest() keeps the rows whose " + IngestWords.LAKE_OUT_ID + " is " + IngestWords.OPEN_BATCH_ID
                + ": ";
        Type.RelationType row = Type.relationSchema(relation.info().type());
        if (row == null) {
            throw new TypeInferenceException(keeps + "the columns of a " + relation.info().type().typeName()
                    + " are not known");
        }
        ExprType integer = ExprType.one(Type.Primitive.INTEGER);
        ExprType yes = ExprType.one(Type.Primitive.BOOLEAN);
        TypedSpec closedBy;
        try {
            closedBy = t.rowColumn(new TypedVariable("r", ExprType.one(row)), row, IngestWords.LAKE_OUT_ID);
            t.fits(IngestWords.LAKE_OUT_ID, new ExprType(integer.type(), Multiplicity.Bounded.ZERO_ONE),
                    closedBy.info());
        } catch (TypeInferenceException e) {
            throw new TypeInferenceException(keeps + e.getMessage(), e);
        }
        TypedSpec open = new TypedNativeCall(CallNodes.platformFunction(t.model(), Pure.EQUAL__ANY_MANY__ANY_MANY),
                List.of(closedBy, new TypedCInteger(IngestWords.OPEN_BATCH_ID, integer)), yes, af.pos());
        return new TypedFilter(relation, new TypedLambda(List.of("r"), List.of(open), ExprType.one(
                new Type.FunctionType(List.of(new Type.Param(row, Multiplicity.Bounded.ONE)),
                        new Type.Param(yes.type(), yes.multiplicity())))),
                a.out(), TypedFilter.Stamp.NONE);
    }

    // ---- as of a batch

    /** {@code relation->forVectorJSON('{"pkg__Ingest": {"batchId": 102}}')}: the relation with each dataset it reads
     *  as it was at the batch the vector gives its ingest. The vector is read where it is written. */
    static TypedSpec forVector(Typer t, AppliedFunction af, Env env) {
        Application a = t.checkGeneric(af, env);
        if (!(a.args().get(1) instanceof TypedCString written)) {
            throw new NotImplementedException(LakehouseFeature.READING_THE_PAST, "forVectorJSON reads the batches where"
                    + " they are written, a string in the query: a vector that is worked out, or held in a variable, is"
                    + " not read yet");
        }
        Map<String, Long> batches = vector(written.value());
        ModelContext model = t.model();
        return asOf(model, a.args().get(0), ingest -> {
            String key = ingest.replace("::", "__");
            Long batch = batches.get(key);
            if (batch == null) {
                throw new TypeInferenceException("forVectorJSON's vector names no batch of the ingest " + ingest
                        + ", which its relation reads: it names " + batches.keySet() + ", and " + ingest + " is written \""
                        + key + "\"");
            }
            return new TypedCInteger(batch, ExprType.one(Type.Primitive.INTEGER));
        });
    }

    /** The batch a vector gives each ingest, by the ingest's name as the vector writes it. */
    private static Map<String, Long> vector(String written) {
        String shape = "forVectorJSON's vector is a JSON object that gives each ingest its batch, {\"pkg__Ingest\":"
                + " {\"batchId\": 102}}: ";
        if (!TdsChecker.isValidJson(written)) {
            throw new TypeInferenceException(shape + "'" + written + "' is not JSON");
        }
        if (!(com.legend.sql.Json.parse(written) instanceof Map<?, ?> ingests)) {
            throw new TypeInferenceException(shape + "'" + written + "' is no object");
        }
        Map<String, Long> batches = new LinkedHashMap<>();
        for (Map.Entry<?, ?> ingest : ingests.entrySet()) {
            if (!(ingest.getValue() instanceof Map<?, ?> at) || at.size() != 1
                    || !(at.get("batchId") instanceof Long batch)) {
                throw new TypeInferenceException(shape + "what it gives \"" + ingest.getKey() + "\" is not {\"batchId\":"
                        + " a whole number}");
            }
            if (batch < 1 || batch >= IngestWords.OPEN_BATCH_ID) {
                throw new TypeInferenceException("forVectorJSON's vector gives \"" + ingest.getKey() + "\" the batch "
                        + batch + ": an ingest's batches are numbered from 1, and " + IngestWords.OPEN_BATCH_ID
                        + " marks a row no batch has closed");
            }
            batches.put(String.valueOf(ingest.getKey()), batch);
        }
        return batches;
    }

    /** The batch to read an ingest's datasets at, by the ingest's full name: one Integer, a number written in the query
     *  or a value its plan holds; an ingest it has none for is its to refuse. */
    @FunctionalInterface
    interface BatchOf {
        TypedSpec of(String ingest);
    }

    /**
     * THE RULE THAT READS A TABLE AS OF A BATCH: {@code relation} with each dataset's table it reads replaced by the
     * rows that were current at {@code batch} of its ingest, {@code LAKE_IN_ID <= batch} and {@code LAKE_OUT_ID >=
     * batch}, on a milestoned table and an appended one alike. An appended dataset's read shows neither column, so its
     * table is read here as a history target keeps it, the two after its own, and its own are then selected. A
     * milestoned dataset's read shows both, each as it stood at the batch: every row current then was open, so its
     * {@code LAKE_OUT_ID} reads {@code 999999999} whatever batch has closed it since, and {@code latest()} over the
     * read keeps every row of it.
     *
     * <p>Only a read written in {@code relation} is reached. What could bring rows, or a value worked out of rows, from
     * elsewhere is refused by name: a function of the model, a data product's access point, a class, a table no ingest
     * makes, a read that is of history already, and every variable made outside {@code relation}, whatever it holds.
     */
    static TypedSpec asOf(ModelContext model, TypedSpec relation, BatchOf batch) {
        Set<String> outside = FreeVars.of(relation);
        if (!outside.isEmpty()) {
            throw unreached("$" + outside.iterator().next() + " was made outside it, and what it holds was not read as of"
                    + " the batch");
        }
        return reached(model, relation, batch);
    }

    /** The refusal of {@code what}, which a read as of a batch does not see into. */
    private static NotImplementedException unreached(String what) {
        return new NotImplementedException(LakehouseFeature.READING_THE_PAST, "forVectorJSON reads each dataset as it"
                + " was at a batch where the read is written in its relation, #I{ingest.DATASET}#: " + what
                + ": apply forVectorJSON to the dataset's read itself, and write the rest after it");
    }

    private static TypedSpec reached(ModelContext model, TypedSpec n, BatchOf batch) {
        return switch (n) {
            case TypedTableReference table -> asOf(model, table, batch);
            case TypedUserCall call -> throw unreached("what the function " + call.callee().qualifiedName()
                    + " reads is not reached");
            case TypedAccessPointRead point -> throw unreached("what the access point " + point.product() + "."
                    + point.accessPoint() + " reads is not reached");
            case TypedGetAll all -> throw unreached("the class " + all.classFqn()
                    + " is read through its mapping, which is not reached");
            default -> n.mapChildren(child -> reached(model, child, batch));
        };
    }

    /** {@code table}, a dataset's, as of {@code batch} of its ingest. */
    private static TypedSpec asOf(ModelContext model, TypedTableReference table, BatchOf batch) {
        String name = "the table " + table.table() + " of " + table.store();
        if (table.historyOf() != null) {
            throw new TypeInferenceException("forVectorJSON's relation reads " + name + ", which is a dataset's history"
                    + " already: a read is as of one batch, and the record of a dataset's batches is not read as of one");
        }
        // the store that has the name, a materialized view found where a table of its ingest would be
        IngestDefinition ingest = model.findDatasetOwner(table.store(), table.table()).flatMap(model::findIngest)
                .orElse(null);
        Protocol.PIngestDataset declared = ingest == null ? null : ingest.dataset(table.table()).orElse(null);
        Type.RelationType row = Type.relationSchema(table.info().type());
        if (ingest == null || declared == null || row == null || table.call()) {
            throw new TypeInferenceException("forVectorJSON's relation reads " + name + ", which no ingest makes: it has"
                    + " no batches to be read as of");
        }
        String dataset = declared.name();
        TypedSpec at = batch.of(ingest.qualifiedName());
        if ("batch_milestoned".equals(ingest.writeModeOf(declared))) {
            return open(filter(table.readingHistoryOf(table.table()), row, current(model, row, at)), row);
        }
        // an appended table as a history target keeps it: no key, since a later batch may bring one again
        List<Type.Column> kept = new ArrayList<>(row.columns());
        Map<String, com.legend.sql.SqlDdl.ColumnType> stored = new LinkedHashMap<>(table.storedTypes());
        for (String column : IngestWords.BATCHES) {
            if (row.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(column))) {
                throw new TypeInferenceException("forVectorJSON's relation reads the dataset " + dataset + " of "
                        + ingest.qualifiedName() + ", which declares the column " + column + ": its history adds one"
                        + " of that name");
            }
            kept.add(new Type.Column(column, Type.Primitive.INTEGER, Multiplicity.Bounded.ONE));
            stored.put(column, new com.legend.sql.SqlDdl.ColumnType.Plain(com.legend.sql.SqlDdl.ColumnType.Kind.BIGINT));
        }
        Type.RelationType keptRow = new Type.RelationType(kept);
        TypedTableReference history = new TypedTableReference(table.store(), table.table(), new ExprType(
                new Type.GenericType(PlatformTypes.RELATION_STORE_ACCESSOR, List.of(keptRow)),
                table.info().multiplicity()), table.accessor(), table.frame(), table.quotedColumns(), false, stored,
                table.quotedTable(), table.quotedSchema(), List.of(), table.connectedStore(), table.table());
        return new TypedSelect(filter(history, keptRow, current(model, keptRow, at)),
                row.columns().stream().map(Type.Column::name).toList(), ExprType.one(Type.relation(row)));
    }

    /** {@code current}, a milestoned table's rows that were current at a batch, each shown open, as it then was: the
     *  column a later batch closes a row by, the table's last, is the open batch's number in its place. */
    private static TypedSpec open(TypedFilter current, Type.RelationType row) {
        List<Type.Column> columns = row.columns();
        Type.Column closedBy = columns.get(columns.size() - 1);
        ExprType integer = ExprType.one(Type.Primitive.INTEGER);
        if (!closedBy.name().equals(IngestWords.LAKE_OUT_ID) || !closedBy.type().equals(integer.type())
                || !closedBy.multiplicity().equals(integer.multiplicity())) {
            throw new IllegalStateException("a milestoned table's last column is " + IngestWords.LAKE_OUT_ID
                    + ", one Integer: " + columns);
        }
        Type.RelationType others = new Type.RelationType(columns.subList(0, columns.size() - 1));
        TypedLambda stillOpen = new TypedLambda(List.of("r"), List.of(new TypedCInteger(IngestWords.OPEN_BATCH_ID,
                integer)), ExprType.one(new Type.FunctionType(List.of(new Type.Param(others, Multiplicity.Bounded.ONE)),
                        new Type.Param(integer.type(), integer.multiplicity()))));
        return new TypedExtend(new TypedSelect(current, others.columns().stream().map(Type.Column::name).toList(),
                ExprType.one(Type.relation(others))), List.of(new TypedFuncCol(IngestWords.LAKE_OUT_ID, stillOpen)),
                ExprType.one(Type.relation(row)));
    }

    /** Whether the row {@code r} was current at {@code batch}: it had come in, and no batch before had closed it. */
    private static TypedSpec current(ModelContext model, Type.RelationType row, TypedSpec batch) {
        ExprType yes = ExprType.one(Type.Primitive.BOOLEAN);
        TypedVariable r = new TypedVariable("r", ExprType.one(row));
        TypedSpec cameIn = compared(model, Pure.LESS_THAN_EQUAL__NUMBER_1__NUMBER_1, r, IngestWords.LAKE_IN_ID, batch);
        TypedSpec notClosed = compared(model, Pure.GREATER_THAN_EQUAL__NUMBER_1__NUMBER_1, r, IngestWords.LAKE_OUT_ID,
                batch);
        return new TypedNativeCall(CallNodes.platformFunction(model, Pure.AND__BOOLEAN_1__BOOLEAN_1),
                List.of(cameIn, notClosed), yes, null);
    }

    private static TypedSpec compared(ModelContext model, NativeFunctionDefinition by, TypedVariable r, String column,
            TypedSpec batch) {
        return new TypedNativeCall(CallNodes.platformFunction(model, by), List.of(new TypedPropertyAccess(r, column,
                ExprType.one(Type.Primitive.INTEGER)), batch), ExprType.one(Type.Primitive.BOOLEAN), null);
    }
}
