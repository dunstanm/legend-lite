// WHAT A QUERY OF A TABLE THAT NOTHING HAS LANDED IN SAYS, whichever database lacks it: the first load or refresh of a
// deployment makes its tables, so the database's own "no such table" is told by the dataset's name.

/** The table a history records its batches in (HistoryPlanner.METADATA), which `|metadata` reads: made by the first of them. */
const RECORD = 'batch_metadata';

/** That `table`, which the database says it lacks, holds nothing yet, where `deployment` is what lands it (`lands`, its
 *  datasets and views); undefined where it does not. No `table`: it lacks the schema they are made in. */
export function nothingLanded(table: string | undefined, deployment: string, lands: readonly { readonly of: string; readonly name: string }[]): string | undefined {
  const lacks = table === undefined || table.toLowerCase() === RECORD ? [deployment]
    : lands.filter((t) => t.name.toLowerCase() === table.toLowerCase()).map((t) => `${t.of}.${t.name}`);
  return lacks.length === 0 ? undefined : `${lacks.join(' or ')} holds nothing yet: no load or refresh of ${deployment} has landed in it.`;
}
