// THE TRADING DESK'S MODEL (demo/deephaven/market/market.pure; the user, 2026-10-27: "screens as model"): every source
// the desk's screens read is a function of the desk's own model, and each is planned here on its data space's context
// (environments.pure: docs/ONE_CONNECTION_DESK_2026_10_28.md D2) by the product's planner -- no server: the model
// compiles, each function's body types against the columns it declares, and each plan is DuckDB's SQL. Running the
// plans is the desk's own lane's (in the tab, //datacube:verify_live_desk_test). The same sources planned on a
// Deephaven server's context join this test when the desk's data space has one
// (docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md, phase 3: DataCube on Deephaven).

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { runfileFromEnv } from '../../tools/js/runfiles.mts';
import { DESK_MODEL, IN_TAB } from '../demo/deephaven/market/model.ts';
import * as screens from '../demo/deephaven/market/screens.ts';
import { runtimeConnections } from '../src/runtime-connections.ts';
import { plannerFor } from './catalog-builder.ts';

const corpus = readFileSync(runfileFromEnv('TRADING_MODEL'), 'utf8');
const desk = readFileSync(runfileFromEnv('MARKET_PURE'), 'utf8');
const environments = readFileSync(runfileFromEnv('ENVIRONMENTS_PURE'), 'utf8');
const model = DESK_MODEL(corpus, desk, environments);
/** The model on its data space's context: the tab's DuckDB. */
const inTab = plannerFor(model, IN_TAB.runtime);

/** The module's texts, by the name each is exported under. */
const texts: readonly (readonly [string, string])[] = Object.entries(screens as Readonly<Record<string, unknown>>)
  .flatMap(([name, value]) => (typeof value === 'string' ? [[name, value] as const] : []));

/** Every source the screens name: a call of one of the desk's model's functions. */
const sources = texts.filter(([, text]) => text.startsWith('market::screens::'));

describe('the trading desk\'s model', () => {
  it('its context runs on the tab\'s DuckDB, as its environments name it, read from its elements', async () => {
    // the model's elements as DataCube reads them (lite's own grammarToJson)
    const elements = await inTab.modelElements(model);
    assert.deepEqual(runtimeConnections(elements, IN_TAB.runtime), [
      { store: 'store::DB', connection: 'market::InTab', databaseType: 'DuckDB' },
      { store: 'market::World', connection: 'market::InTabStatus', databaseType: 'DuckDB' },
    ]);
  });

  it('every source a screen reads is a function of the desk\'s model, its arguments the only text the screens write', () => {
    assert.ok(sources.length >= 20, `the screens' sources: ${sources.map(([n]) => n).join(', ')}`);
    for (const [name, text] of sources) {
      assert.match(text, /^market::screens::\w+\((?:[\d.]+(?:, [\d.]+)*)?\)$/, `${name} is a call of a screen's function: ${text}`);
    }
    // and no query written here: no class read, no relation function applied
    for (const [name, text] of texts) assert.doesNotMatch(text, /\.all\(\)|->/, `${name} writes a query of its own: ${text}`);
  });

  for (const [name, text] of sources) {
    it(`${name}, ${text}, plans in the tab: DuckDB's SQL, its columns typed`, async () => {
      const here = await inTab.plan(await inTab.parse(`|${text}`));
      assert.match(here.sql, /^\s*(SELECT|WITH)\b/i, `${text} in the tab: ${here.sql.slice(0, 120)}`);
      assert.ok(here.columns.length > 0, `${text}: no column`);
      for (const c of here.columns) assert.ok(c.name !== '' && c.type !== '', `${text}: a column unnamed or untyped`);
    });
  }
});
