// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.TypedQuery;
import com.legend.base.Nullable;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.AccessPointReads;
import com.legend.compiler.spec.AccessPointReads.Deployed;
import com.legend.compiler.spec.DatedReads;
import com.legend.compiler.spec.OrderView;
import com.legend.compiler.spec.typed.TypedAccessPointRead;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.database.Databases;
import com.legend.error.ErrorKind;
import com.legend.error.LakehouseFeature;
import com.legend.error.NotImplementedException;
import com.legend.executionplan.ExecutionPlan;
import com.legend.executionplan.Operand;
import com.legend.lowering.EqSame;
import com.legend.lowering.KeptOrder;
import com.legend.model.ConnectionDefinition;
import com.legend.model.DataProductDefinition;
import com.legend.model.DeploymentDefinition;
import com.legend.planner.HistoryPlanner.InSteps;
import com.legend.protocol.Protocol;
import com.legend.protocol.spec.DataProductAccessor;
import com.legend.sql.DialectCapability;
import com.legend.sql.OutputCol;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.SqlUnion;
import com.legend.sql.dialect.BatchLanding;
import com.legend.sql.dialect.DeployedViews;
import com.legend.sql.dialect.RaiseSite;
import com.legend.sql.dialect.RenderedStatement;
import com.legend.sql.dialect.SqlDialect;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * THE PLAN THAT DEPLOYS A DEPLOYMENT on its history target: first the tables that its loads and refreshes land in ({@link
 * DeployedTables}), then its access points, each as a view, or as a function where it takes parameters
 * (docs/designs/2026-12-23-access-points-as-views.md): every access point of every data product the deployment deploys, in
 * a schema named for its product. A view's text is the statement that computes the access point on the deployment's own
 * tables. A read of the access point ({@code #P{product.accessPoint}#}) on the deployment is then a read of the view
 * ({@link #asDeployed}): a reader needs a right on it alone. The plan answers a row
 * for each access point, for each view or function of an earlier deploy that the model no longer makes, and for each table
 * in its schemas that none of its ingests has. SQL and data only: {@code exec.ProductRun#run} signs in and sends it.
 */
public final class AccessPointPlanner {

    private AccessPointPlanner() {
    }

    /** The plan that deploys {@code deployment}. Refused by name where it has no history target, or where one of its access
     *  points cannot be a view on a database that lite deploys views on; on any other each is left out, and said to be. */
    public static ExecutionPlan deploy(ModelContext ctx, String deployment) {
        try (var planning = com.legend.base.RunScope.plans("a deploy")) {
            return planned(ctx, deployment);
        }
    }

    /** {@code read} as {@code deployment} deploys it: its view, or its function called with the read's values. Null where
     *  it is worked out from the tables behind it: on a runtime that is no deployment, or that has live tables; of a
     *  product the deployment does not deploy; on a database that reads what is behind a view with its reader's rights;
     *  and in what the deployment itself lands and makes, its views and functions among that. Whether it was deployed
     *  only the database knows, which refuses one that was not. */
    static @Nullable TypedSpec asDeployed(ModelContext ctx, TypedAccessPointRead read, String deployment) {
        DeploymentDefinition on = ctx.findDeployment(deployment).orElse(null);
        if (on == null || ctx.isOnHistoryOf(deployment) || on.deployment().live() != null
                || on.deployment().history() == null || !on.deployment().deploys().contains(read.product())) {
            return null;
        }
        SqlDialect dialect = Databases.dialect(DeploymentPlanner.history(ctx, deployment).databaseType());
        DeployedViews views = dialect.deployedViews();
        if (views == null || !views.ownersRights()) {
            return null;
        }
        String path = read.product() + "." + read.accessPoint();
        Map<String, Deployed> known = ctx.derived(Known.class, c -> new Known()).deployed;
        Deployed deployed = known.get(deployment + " " + path);
        if (deployed == null) {
            deployed = deployed(ctx, deployment, dialect, read);
            known.put(deployment + " " + path, deployed);
        }
        return AccessPointReads.asDeployed(read, deployment, deployed);
    }

    /** What each access point read so far is deployed as, by its deployment and its path. */
    private static final class Known {
        private final Map<String, Deployed> deployed = new java.util.concurrent.ConcurrentHashMap<>();
    }

    private static Deployed deployed(ModelContext ctx, String deployment, SqlDialect dialect, TypedAccessPointRead read) {
        String path = read.product() + "." + read.accessPoint();
        ConnectionDefinition connection = DeploymentPlanner.history(ctx, deployment);
        Names names = new Names(java.util.Objects.requireNonNull(dialect.batchLanding()).longestName(),
                connection.databaseType().name());
        Protocol.PLakehouseAccessPoint point = ctx.findDataProduct(read.product()).orElseThrow().dataProduct()
                .accessPointGroups().stream().flatMap(g -> g.accessPoints().stream()).filter(ap -> ap.id().equals(
                        read.accessPoint())).findFirst().orElseThrow();
        ModelContext onHistory = ctx.onHistoryOf(deployment);
        SqlDdl text = written("the access point " + path, names.database, () -> text(onHistory, deployment, dialect, names,
                read.product(), names.schema(read.product()), point));
        TypedQuery its = read(onHistory, read.product(), point);
        List<String> named = text instanceof SqlDdl.CreateFunction function
                ? function.returns().stream().map(SqlDdl.Returned::name).toList() : ((SqlDdl.CreateView) text).columns();
        List<OutputCol> outputs = body(text).outputs();
        List<OutputCol> columns = new ArrayList<>();
        for (int i = 0; i < named.size(); i++) {
            columns.add(new OutputCol(named.get(i), outputs.get(i).type(), outputs.get(i).nullable(),
                    OutputCol.Origin.PHYSICAL));
        }
        DeployedViews.Made made = made(path, text);
        return new Deployed(made.schema(), made.name(), java.util.Objects.requireNonNull(dialect.deployedViews())
                .asksItsReader(body(text)), DatedReads.asKnownNow(onHistory, PlanMaker.inlined(its)),
                made.parameters() == null ? List.of() : made.parameters(), columns, order(its, body(text)).shown());
    }

    private static ExecutionPlan planned(ModelContext ctx, String deployment) {
        ConnectionDefinition connection = DeploymentPlanner.history(ctx, deployment);
        SqlDialect dialect = Databases.dialect(connection.databaseType());
        DeployedViews views = dialect.deployedViews();
        BatchLanding landing = java.util.Objects.requireNonNull(dialect.batchLanding());
        // the deployment's own tables are read where their history is, whatever live target it has beside it
        ModelContext onHistory = ctx.onHistoryOf(deployment);
        Names names = new Names(landing.longestName(), connection.databaseType().name());
        List<DeployedViews.Made> made = new ArrayList<>();
        List<DeployedViews.Unmade> unmade = new ArrayList<>();
        List<SqlDdl> texts = new ArrayList<>();
        List<String> schemas = new ArrayList<>();
        for (String name : new LinkedHashSet<>(ctx.findDeployment(deployment).orElseThrow().deployment().deploys())) {
            DataProductDefinition product = ctx.findDataProduct(name).orElse(null);
            if (product == null) {
                continue;
            }
            String schema = names.schema(name);
            schemas.add(schema);
            for (Protocol.PAccessPointGroup group : product.dataProduct().accessPointGroups()) {
                for (Protocol.PLakehouseAccessPoint point : group.accessPoints()) {
                    String path = name + "." + point.id();
                    String served = point.targetEnvironment();
                    if (served != null && !served.equals(connection.databaseType().name())) {
                        unmade.add(new DeployedViews.Unmade(path, null, "its target is " + served));
                        continue;
                    }
                    if (views == null) {
                        unmade.add(new DeployedViews.Unmade(path, null, "access points are not deployed as views on "
                                + names.database + " so far"));
                        continue;
                    }
                    texts.add(written("the access point " + path, names.database, () -> text(onHistory, deployment,
                            dialect, names, name, schema, point)));
                    made.add(made(path, texts.getLast()));
                }
            }
        }
        ExecutionPlan.Target target = Targets.of(new ExecutionPlan.Database.Declared(ConnectionPlans.ofHistory(ctx, deployment),
                null), dialect);
        DeployedTables tables = new DeployedTables(ctx, deployment, dialect, target);
        unmade.addAll(tables.leftOut());
        List<ExecutionPlan.Node> steps = new ArrayList<>(tables.steps());
        if (views == null) {
            steps.add(answering(PlanMaker.sql(leftOut(unmade), dialect, target)));
            return ExecutionPlan.writing(List.of(), new ExecutionPlan.Sequence(tables.first(), steps, List.of()));
        }
        String whole = "the deployment " + deployment;
        if (!made.isEmpty()) {
            for (String schema : new LinkedHashSet<>(made.stream().map(DeployedViews.Made::schema).toList())) {
                steps.add(sent("a schema's making", landing.whereMissing(new SqlDdl.CreateSchema(schema, false)), target));
            }
            deployed(views, whole, names.database, made, texts, dialect, target, steps);
        }
        steps.add(answering(PlanMaker.sql(new RenderedStatement(written(whole, names.database, () -> views.answer(made, unmade,
                schemas, tables.all())), List.of()), dialect, target)));
        return ExecutionPlan.writing(List.of(), new ExecutionPlan.Sequence(tables.first(), steps, List.of()));
    }

    /** Adds to {@code steps} what puts each of {@code texts}, {@code made}, in its schema, which is there by then. */
    private static void deployed(DeployedViews views, String whole, String database, List<DeployedViews.Made> made,
            List<SqlDdl> texts, SqlDialect dialect, ExecutionPlan.Target target, List<ExecutionPlan.Node> steps) {
        for (RenderedStatement refused : written(whole, database, () -> views.othersRefused(made))) {
            steps.add(new ExecutionPlan.Check(PlanMaker.sql(refused, dialect, target)));
        }
        List<DeployedViews.Made> asking = new ArrayList<>();
        for (int i = 0; i < made.size(); i++) {
            if (views.asksItsReader(body(texts.get(i)))) {
                asking.add(made.get(i));
            }
        }
        for (RenderedStatement told : written(whole, database, () -> views.readerTold(asking))) {
            steps.add(new ExecutionPlan.Check(PlanMaker.sql(told, dialect, target)));
        }
        for (int i = 0; i < made.size(); i++) {
            SqlDdl text = texts.get(i);
            DeployedViews.Made its = made.get(i);
            written("the access point " + its.path(), database, () -> making(views, text, its)).forEach(statement ->
                    steps.add(sent("a view's making", statement, target)));
        }
        written(whole, database, () -> views.tidying(made)).forEach(statement -> steps.add(sent("a view's dropping",
                statement, target)));
    }

    private static ExecutionPlan.Node answering(ExecutionPlan.Sql answer) {
        return new ExecutionPlan.TdsResult(ExecutionPlan.TdsResult.Shape.RELATION, DeployedViews.ANSWER.stream().map(c ->
                new ExecutionPlan.Column(c, "String", new ExecutionPlan.Multiplicity(0, 1), "VARCHAR", null, null, null))
                .toList(), answer);
    }

    /** The answer where nothing but tables is deployed: a row for each of {@code unmade}, in their order. */
    private static SqlQuery leftOut(List<DeployedViews.Unmade> unmade) {
        List<SqlQuery> rows = new ArrayList<>();
        for (DeployedViews.Unmade u : unmade) {
            rows.add(leftOut(rows.size(), u, null));
        }
        if (rows.isEmpty()) {
            rows.add(leftOut(0, new DeployedViews.Unmade("", null, ""), new SqlExpr.BoolLit(false)));
        }
        SqlSource all = new SqlSource.Subselect(rows.size() == 1 ? rows.getFirst() : SqlUnion.ofBranches(rows, true), "r",
                null);
        return InSteps.select(all, null, DeployedViews.ANSWER.stream().map(c -> InSteps.value(c, SqlType.Scalar.VARCHAR,
                InSteps.inner("r", c))).toList()).withOrderBy(List.of(SqlSelect.SortKey.asc(InSteps.inner("r", "ord"))));
    }

    private static SqlQuery leftOut(int order, DeployedViews.Unmade u, @Nullable SqlExpr where) {
        List<String> answer = DeployedViews.ANSWER;
        return InSteps.select(new SqlSource.Dual(), where, List.of(InSteps.value("ord", SqlType.Scalar.BIGINT,
                new SqlExpr.IntLit(order)), said(answer.get(0), u.path()), said(answer.get(1), u.name()),
                said(answer.get(2), u.kind())));
    }

    private static SqlSelect.Projection said(String column, @Nullable String text) {
        SqlType type = SqlType.Scalar.VARCHAR;
        return InSteps.value(column, type, text == null ? new SqlExpr.NullLit() : new SqlExpr.StringLit(text));
    }

    /** What {@code work} writes. What its dialect cannot write in a text any session reads is refused in the dialect's
     *  words, naming {@code what}. */
    private static <T> T written(String what, String database, java.util.function.Supplier<T> work) {
        try {
            return work.get();
        } catch (DialectCapability refused) {
            throw new NotImplementedException(LakehouseFeature.VIEWS_AND_FUNCTIONS,
                    what + " is not deployed on " + database + ": " + refused.getMessage());
        }
    }

    private static ExecutionPlan.Node sent(String what, String statement, ExecutionPlan.Target target) {
        return new ExecutionPlan.Effect(PlanMaker.text(what, statement, target), null);
    }

    /** The statements that make {@code text}, {@code made}. */
    private static List<String> making(DeployedViews views, SqlDdl text, DeployedViews.Made made) {
        return text instanceof SqlDdl.CreateFunction function ? views.making(function, made)
                : views.making((SqlDdl.CreateView) text, made);
    }

    private static SqlQuery body(SqlDdl text) {
        return text instanceof SqlDdl.CreateFunction function ? function.body() : ((SqlDdl.CreateView) text).body();
    }

    private static DeployedViews.Made made(String path, SqlDdl text) {
        return text instanceof SqlDdl.CreateFunction f ? new DeployedViews.Made(path, f.schema(), f.name(),
                f.parameters().stream().map(SqlDdl.Parameter::type).toList())
                : new DeployedViews.Made(path, ((SqlDdl.CreateView) text).schema(), ((SqlDdl.CreateView) text).name(), null);
    }

    /** The order of the rows that {@code read} asks for, of {@code body}, the statement it is deployed as. */
    private static KeptOrder order(TypedQuery read, SqlQuery body) {
        List<TypedSpec> function = PlanMaker.inlined(read);
        return KeptOrder.of(body, OrderView.of(function.getLast(), function) == OrderView.SORTED);
    }

    private static TypedQuery read(ModelContext ctx, String product, Protocol.PLakehouseAccessPoint point) {
        return Compiler.queryResolved(ctx, DataProductAccessor.withItsOwnParameters(product, point.id(), point.func()
                .parameters()));
    }

    /** {@code point} of {@code product} as the view or the function it is deployed as: its body the statement lite's own
     *  read of it plans on the deployment, its columns that read's. */
    private static SqlDdl text(ModelContext ctx, String deployment, SqlDialect dialect, Names names, String product,
            String schema, Protocol.PLakehouseAccessPoint point) {
        String path = product + "." + point.id();
        TypedQuery read = read(ctx, product, point);
        PlanMaker.Read planned = PlanMaker.readOfAFunction(read, deployment);
        SqlQuery body = asTheirParametersTake(ctx, planned.statement(), read.parameters());
        if (body == null || !(planned.plan().root() instanceof ExecutionPlan.TdsResult rows)) {
            throw new NotImplementedException(LakehouseFeature.VIEWS_AND_FUNCTIONS,
                    "the access point " + path + " is not read by one statement on "
                    + names.database + ", so it is not deployed as a view so far");
        }
        DeployedViews views = dialect.deployedViews();
        KeptOrder order = order(read, body);
        if (views != null && views.ownersRights() && order.hidden() != null) {
            throw new NotImplementedException(LakehouseFeature.VIEWS_AND_FUNCTIONS, "the access point " + path
                    + " is not deployed on " + names.database + ": it is sorted by " + order.hidden() + (order.lost()
                    ? " before its rows are made distinct or grouped" : ", which it does not show") + ", and a view keeps no"
                    + " order, so nobody could ask for its rows in that one. " + (order.lost() ? "Sort it after that by what it"
                    + " shows" : "Show it, sort after the select by what it shows") + ", or take the sort away");
        }
        List<OutputCol> outputs = body.outputs();
        if (outputs.size() != rows.columns().size()) {
            throw new IllegalStateException("the access point " + path + " answers " + rows.columns().size()
                    + " columns, and its statement " + outputs.size());
        }
        List<SqlDdl.Returned> columns = new ArrayList<>();
        for (int i = 0; i < outputs.size(); i++) {
            columns.add(new SqlDdl.Returned(rows.columns().get(i).name(), outputs.get(i).type()));
        }
        names.distinct("the access point " + path + " has two columns", columns.stream().map(SqlDdl.Returned::name).toList());
        List<SqlDdl.Parameter> parameters = read.parameters().stream().map(p -> new SqlDdl.Parameter(p.name(),
                argument(path, p), refusesNone(p))).toList();
        names.distinct("the access point " + path + " has two parameters", parameters.stream().map(SqlDdl.Parameter::name)
                .toList());
        List<SqlDdl.Worded> raises = new ArrayList<>(dialect.ofAFunction().renderStatement(body).sites().stream().map(site -> new SqlDdl.Worded(
                site.kind(), site.operands(), words(path, site))).toList());
        parameters.stream().filter(SqlDdl.Parameter::refusesNone).forEach(p -> raises.add(p.refusedIn(
                ErrorKind.PARAMETER_OF_TOO_FEW.sentence(List.of(p.name())))));
        String name = names.object(schema, point.id(), path);
        String comment = DeployedViews.comment(point.description(), path);
        return parameters.isEmpty()
                ? new SqlDdl.CreateView(schema, name, columns.stream().map(SqlDdl.Returned::name).toList(), comment, body,
                        raises)
                : new SqlDdl.CreateFunction(schema, name, parameters, columns, comment, body, raises);
    }

    /** {@code body} where each read of a parameter refuses what lite's own read refuses as it is given, and a function's
     *  reader can give all the same: for an enumeration's value, or a list of them, a text that is none of them, for a list
     *  of at least so many values one of fewer. */
    private static @Nullable SqlQuery asTheirParametersTake(ModelContext ctx, @Nullable SqlQuery body,
            List<QueryParameters.Declared> parameters) {
        Map<String, SqlExpr> checked = new LinkedHashMap<>();
        Map<String, List<SqlExpr.Case.When>> refused = new LinkedHashMap<>();
        for (QueryParameters.Declared p : parameters) {
            boolean many = p.multiplicity() instanceof Multiplicity.Bounded b && b.upper() == null;
            List<SqlExpr.Case.When> its = new ArrayList<>();
            if (p.type() instanceof Type.EnumType) {
                List<String> values = p.declaration(ctx).enumValues();
                SqlExpr other = refusal(RaiseKind.PARAMETER_NOT_OF_ENUMERATION, p.name(), p.pureType(), String.join(", ", values));
                if (many) {
                    List<SqlExpr> held = new ArrayList<>(List.of(p.slot()));
                    values.forEach(value -> held.add(new SqlExpr.StringLit(value)));
                    its.add(new SqlExpr.Case.When(new SqlExpr.Call(SqlFn.LIST_HOLDS_OTHER, held), other));
                } else {
                    SqlExpr isOne = values.stream().map(value -> EqSame.ofThePlansOwn(p.slot(), new SqlExpr.StringLit(value)))
                            .reduce((a, b) -> SqlExpr.Call.of(SqlFn.OR, a, b)).orElseThrow();
                    checked.put(p.name(), new SqlExpr.Case(List.of(new SqlExpr.Case.When(isOne, p.slot())), other,
                            SqlExpr.Reason.RAISE));
                }
            }
            if (many && p.multiplicity() instanceof Multiplicity.Bounded b && b.lower() > 0) {
                its.add(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.LESS, SqlExpr.Call.of(SqlFn.COALESCE, SqlExpr.Call.of(
                        SqlFn.LIST_LENGTH, p.slot()), new SqlExpr.IntLit(0)), new SqlExpr.IntLit(b.lower())),
                        refusal(RaiseKind.PARAMETER_OF_TOO_FEW, p.name(), Integer.toString(b.lower()))));
            }
            if (!its.isEmpty()) {
                refused.put(p.name(), its);
            }
        }
        return body == null || checked.isEmpty() && refused.isEmpty() ? body : new SqlRewriter() {
            @Override
            protected SqlExpr expr(SqlExpr e) {
                if (e instanceof SqlExpr.PlanParam p) {
                    return checked.getOrDefault(p.name(), e);
                }
                // a list is refused by what reads it, which takes it as it is
                return e.children().stream().map(c -> c instanceof SqlExpr.PlanParam p ? refused.get(p.name()) : null)
                        .filter(java.util.Objects::nonNull).findFirst()
                        .<SqlExpr>map(its -> new SqlExpr.Case(its, e, SqlExpr.Reason.RAISE)).orElse(e);
            }
        }.rewrite(body);
    }

    /** Whether no value given for {@code p} is refused, as lite's own read refuses it: where it takes one; an
     *  enumeration's is refused with every other text that is none of its values ({@link #asTheirParametersTake}). */
    private static boolean refusesNone(QueryParameters.Declared p) {
        return p.type() instanceof Type.Primitive && p.multiplicity() instanceof Multiplicity.Bounded b && b.lower() == 1
                && Integer.valueOf(1).equals(b.upper());
    }

    private static SqlExpr refusal(RaiseKind kind, String... facts) {
        return SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(kind, java.util.Arrays.stream(facts).<SqlExpr>map(
                SqlExpr.StringLit::new).toList()));
    }

    /** The type of a function's argument for the parameter {@code p}: one value or none, or a list, of a type every
     *  database lite deploys on takes as such an argument. */
    private static SqlType argument(String path, QueryParameters.Declared p) {
        boolean one = p.multiplicity() instanceof Multiplicity.Bounded b && Integer.valueOf(1).equals(b.upper());
        boolean many = p.multiplicity() instanceof Multiplicity.Bounded b && b.upper() == null;
        SqlType type = p.type() instanceof Type.EnumType && (one || many)
                ? one ? SqlType.Scalar.VARCHAR : new SqlType.Array(SqlType.Scalar.VARCHAR)
                : !(p.type() instanceof Type.Primitive primitive) || !one && !many ? null : one ? TAKEN.get(primitive)
                : LISTED.contains(primitive) ? new SqlType.Array(java.util.Objects.requireNonNull(TAKEN.get(primitive))) : null;
        if (type == null) {
            throw new NotImplementedException(LakehouseFeature.VIEWS_AND_FUNCTIONS,
                    "the access point " + path + " takes " + p.name() + ": " + p.pureType()
                    + p.multiplicity().text() + ", and a function's parameter is one value or none of a String,"
                    + " an Integer, a Float, a Decimal, a Number, a Boolean, a StrictDate, a DateTime, a Date or an enumeration, or a list of String,"
                    + " Integer, StrictDate or an enumeration");
        }
        return type;
    }

    private static final Map<Type.Primitive, SqlType> TAKEN = Map.of(Type.Primitive.STRING, SqlType.Scalar.VARCHAR,
            Type.Primitive.INTEGER, SqlType.Scalar.BIGINT, Type.Primitive.FLOAT, SqlType.Scalar.DOUBLE,
            Type.Primitive.DECIMAL, new SqlType.Decimal(38, 18), Type.Primitive.NUMBER, new SqlType.Decimal(38, 18),
            Type.Primitive.BOOLEAN, SqlType.Scalar.BOOLEAN, Type.Primitive.STRICT_DATE, SqlType.Scalar.DATE,
            Type.Primitive.DATE_TIME, SqlType.Scalar.TIMESTAMP, Type.Primitive.DATE, SqlType.Scalar.TIMESTAMP);

    private static final Set<Type.Primitive> LISTED = Set.of(Type.Primitive.STRING, Type.Primitive.INTEGER,
            Type.Primitive.STRICT_DATE);

    /** The words {@code site} raises with in a view's text, whose reader has no plan to read a site's number in: its
     *  kind's sentence over the words the program wrote. A value only a run's writer prints is refused by name. */
    private static String words(String path, RaiseSite site) {
        ErrorKind kind = ErrorKind.valueOf(site.kind().name());
        List<Operand> operands = site.operands().stream().map(Operand::of).toList();
        ErrorKind.Form form = kind.form(operands.size(), i -> operands.get(i) instanceof Operand.Text t
                && t.value().isEmpty());
        List<String> values = new ArrayList<>();
        for (int i = 0; i < operands.size(); i++) {
            Operand operand = operands.get(i);
            boolean asWritten = form.slot(i) == ErrorKind.Slot.TEXT;
            if (operand instanceof Operand.Computed) {
                values.add(ErrorKind.COMPUTED);
            } else if (asWritten && operand instanceof Operand.Text text) {
                values.add(text.value());
            } else if (asWritten && operand instanceof Operand.Int whole) {
                values.add(Long.toString(whole.value()));
            } else if (asWritten && operand instanceof Operand.Bool truth) {
                values.add(Boolean.toString(truth.value()));
            } else {
                throw new NotImplementedException(LakehouseFeature.VIEWS_AND_FUNCTIONS,
                        "the access point " + path + " can raise " + kind + " over a value"
                        + " written in its function, which a view's text does not say so far");
            }
        }
        return kind.sentence(values);
    }

    /** The names a deploy makes on one database: each within what the database keeps of a name, and no two the same to
     *  a database that reads a bare name in any case. */
    private static final class Names {
        private final int longest;
        private final String database;
        private final Map<String, String> schemas = new LinkedHashMap<>();
        private final Map<String, String> objects = new LinkedHashMap<>();

        Names(int longest, String database) {
            this.longest = longest;
            this.database = database;
        }

        /** The schema of {@code product}: its path, {@code __} for each {@code ::}. */
        String schema(String product) {
            String schema = kept(product.replace("::", "__"), "the data product " + product + "'s schema");
            String other = schemas.putIfAbsent(schema.toLowerCase(Locale.ROOT), product);
            if (other != null) {
                throw new IllegalArgumentException("the data products " + other + " and " + product + " would be deployed"
                        + " in one schema, " + schema + ": a schema holds one product alone");
            }
            return schema;
        }

        /** The name of the access point {@code path}, {@code id}, in {@code schema}. */
        String object(String schema, String id, String path) {
            String other = objects.putIfAbsent((schema + "." + id).toLowerCase(Locale.ROOT), path);
            if (other != null) {
                throw new IllegalArgumentException("the access points " + other + " and " + path + " would be deployed"
                        + " under one name, " + schema + "." + id + ": a database reads a name in any case");
            }
            return kept(id, "the access point " + path + "'s name");
        }

        void distinct(String what, List<String> names) {
            Map<String, String> seen = new LinkedHashMap<>();
            for (String name : names) {
                String other = seen.putIfAbsent(kept(name, what + " named").toLowerCase(Locale.ROOT), name);
                if (other != null) {
                    throw new IllegalArgumentException(what + " that are one name to a database, " + other + " and "
                            + name);
                }
            }
        }

        private String kept(String name, String what) {
            if (name.getBytes(StandardCharsets.UTF_8).length > longest) {
                throw new IllegalArgumentException(what + ", " + name + ", is longer than " + database + " keeps of a name ("
                        + longest + " bytes)");
            }
            return name;
        }
    }
}
