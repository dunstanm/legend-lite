// A DATA QUALITY RULE CHECKED FROM A PAGE (docs/designs/2026-12-24-data-quality-rules.md): how many rows break each of its
// validations, and as many of those rows as are asked for. A rule is a query as any other, so whatever runs the page's
// queries runs it (runs.ts).

import type { RuleSource } from '../planner-sources.ts';
import type { RuleAsked } from '../requests.ts';
import type { LiteRuns } from './runs.ts';

/** What breaks a rule: `columns`, those of the rows, and each validation as the rule writes them: its name, how many rows
 *  break it, and those shown, none where none was asked for. A row names the validation it breaks (`DQ_RULE_NAME`) and has an
 *  id that is the same whenever the rule is checked (`DQ_LOGICAL_DEFECT_ID`). */
export interface RuleBreaks {
  readonly columns: readonly { readonly name: string; readonly type: string }[];
  readonly rules: readonly { readonly rule: string; readonly breaks: number; readonly rows: readonly (readonly unknown[])[] }[];
}

/** The rule `asked` of `model`, its query written by `rules` and run by `runs`. */
export async function checkRule(runs: Pick<LiteRuns, 'queryRun'>, rules: RuleSource, model: string, asked: RuleAsked,
  signal?: AbortSignal): Promise<RuleBreaks> {
  const { query, runtime, rules: named } = await rules.ruleQuery(model, asked);
  const { columns, rows } = await runs.queryRun(model, query, runtime, {}, signal);
  const rule = columns.findIndex((c) => c.name === 'DQ_RULE_NAME');
  const count = columns.findIndex((c) => c.name === 'DEFECT_COUNT');
  const uncounted = <T>(row: readonly T[]): T[] => row.filter((_, i) => i !== count);
  return {
    columns: uncounted(columns),
    rules: named.map((name) => {
      const its = rows.filter((r) => r[rule] === name);
      return { rule: name, breaks: Number(its[0]?.[count] ?? 0), rows: asked.rows ? its.map(uncounted) : [] };
    }),
  };
}
