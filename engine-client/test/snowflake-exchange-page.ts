// A PAGE OF A COMPANY'S, FOR A TEST (docs/designs/2026-12-24-server-auth-delegation.md, "Snowflake"): a command planned by
// lite's server and sent to Snowflake by the page's own door (src/doors/snowflake.ts), signed in with the token the
// company's service gives for the Kerberos ticket the browser sends it by itself.

import { commandOnSnowflake, type SnowflakeToken } from '../src/doors/snowflake.ts';
import { WasmGrammar } from '../src/legend/wasm-grammar.ts';
import type { DeploymentCommand } from '../src/requests.ts';

/** Where a page finds each: lite's server, the token service, and what stands in for Snowflake, where it does. */
interface Addresses { readonly lite: string; readonly exchange: string; readonly standIn?: string }

async function command(at: Addresses, model: string, deployment: string, asked: DeploymentCommand): Promise<object> {
  const planner = new WasmGrammar({
    async ask(request) {
      if (request.kind !== 'deploymentPlan') throw new Error(`this page asks for no ${request.kind}`);
      const answer = await fetch(`${at.lite}/api/lite/v1/deployment/plan`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: request.request });
      return `${answer.ok ? 'OK' : 'ERR'}\n${await answer.text()}`;
    },
  });
  let token: Promise<SnowflakeToken> | undefined;
  const signIn = async (): Promise<SnowflakeToken> => {
    const answer = await fetch(at.exchange, { method: 'POST', credentials: 'include' });
    if (!answer.ok) throw new Error(`the token service answered ${answer.status}: ${await answer.text()}`);
    return await answer.json() as SnowflakeToken;
  };
  const { standIn } = at;
  const { columns, rows, next } = await commandOnSnowflake({
    signIn: () => token ??= signIn(),
    ...(standIn === undefined ? {} : { fetch: (input, init) => fetch(String(input).replace(/^https:\/\/[^/]+/, standIn), init) }),
  }, planner, model, deployment, asked);
  return { columns: columns.map((c) => c.name), rows, next };
}

Object.assign(globalThis, { command });
