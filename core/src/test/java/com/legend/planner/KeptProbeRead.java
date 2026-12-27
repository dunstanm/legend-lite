package com.legend.planner;
import com.legend.*;
import com.legend.sql.*;
/** Scratch probe, never committed: a query's own plan and statement, by the planner's one road. */
public final class KeptProbeRead {
    public record R(SqlQuery statement, String database, boolean relation) { }
    public static R read(TypedQuery q, String runtime) {
        PlanMaker.Read r = PlanMaker.read(q, runtime, java.util.Set.of(), false, java.util.function.UnaryOperator.identity());
        boolean rel = r.plan().root() instanceof com.legend.executionplan.ExecutionPlan.TdsResult t
                && t.shape() == com.legend.executionplan.ExecutionPlan.TdsResult.Shape.RELATION;
        String db = r.plan().answers() && r.plan().sendsTheAnswer() ? r.plan().answerSql().target().database().type().name() : "constant";
        return new R(r.statement(), db, rel);
    }
    /** Why a materialized view refuses these rows, or null: its own three rules, as HistoryPlanner asks them. */
    public static String matview(SqlQuery rows) {
        try {
            HistoryPlanner.keptAgain("v", rows, "x");
            for (var c : rows.outputs()) HistoryPlanner.keptAs("v", c.name(), c.type());
            return null;
        } catch (RuntimeException e) { return String.valueOf(e.getMessage()); }
    }
}
