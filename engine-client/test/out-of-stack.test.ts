// A REQUEST DEEPER THAN THE TAB'S STACK (out-of-stack.ts; the one-pass reader's follow-ups, 2026-12-16): both modules'
// glue answers the browser's overflow as the server answers a StackOverflowError, where it escaped every export, and
// asks the same module the next request, answered as before the overflow.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';

import { ENGINE, answerEngine, loadEngineModule } from '../src/legend/engine-module.ts';
import { answer } from '../src/legend/planner-answer.ts';
import { unfold } from '../src/legend/wasm-grammar.ts';
import { LiteRefusal } from '../src/lite-error.ts';
import { OUT_OF_STACK, outOfStack } from '../src/out-of-stack.ts';
import { runfileDirUrl } from '../../tools/js/runfiles.mts';
import { loadPlannerModule, openInNode } from './planner.ts';

const MODEL = 'Class a::B { x: String[1]; }';

/** A lambda of `n` calls nested in one another: not(not(...(true))). */
function nested(n: number): unknown {
  let v: unknown = { _type: 'boolean', value: true };
  for (let i = 0; i < n; i++) v = { _type: 'func', function: 'not', parameters: [v] };
  return { _type: 'lambda', body: [v], parameters: [] };
}

// past the typer's depth on Node's stack (about 428 nested calls, measured 2026-12-16), and within the request's limit
// (4096 JSON levels, 2,046 nested calls), which the server types
const DEEP = 2000;

describe("a request deeper than the tab's stack", () => {
  it("is answered by the engine module's glue as the server answers a StackOverflowError, the module kept", async () => {
    const m = await loadEngineModule(ENGINE, runfileDirUrl('WASM_ENGINE_PLANNER'), openInNode);
    const ask = (lambda: unknown) => answerEngine(m, { kind: 'pureV1', path: '/api/pure/v1/compilation/lambdaReturnType',
      query: '', body: JSON.stringify({ model: { _type: 'text', code: MODEL }, lambda }) });
    const shallow = ask(nested(3));
    assert.equal(shallow, 'OK\n200\napplication/json\n{"returnType":"Boolean"}');
    assert.equal(ask(nested(DEEP)),
      `OK\n500\napplication/json\n{"code":-1,"message":${JSON.stringify(OUT_OF_STACK)},"status":"error"}`);
    assert.equal(ask(nested(3)), shallow);
  });

  it("is answered by the planner module's glue as lite's refusal of a StackOverflowError, the module kept", async () => {
    const m = await loadPlannerModule();
    const ask = (query: unknown) => answer(m, { kind: 'queryType', request: JSON.stringify({ model: MODEL, query }) });
    const shallow = ask(nested(3));
    assert.ok(shallow.startsWith('OK\n'), shallow);
    const deep = ask(nested(DEEP));
    assert.equal(deep, `ERR\n{"kind":"internal","message":${JSON.stringify(OUT_OF_STACK)}}`);
    assert.throws(() => unfold(deep), (e: unknown) => e instanceof LiteRefusal && e.kind === 'internal'
      && e.message === OUT_OF_STACK);
    assert.equal(ask(nested(3)), shallow);
  });

  it("is told from the browser's overflow alone, never another error", () => {
    assert.ok(outOfStack(new RangeError('Maximum call stack size exceeded')));
    assert.ok(outOfStack(new RangeError('Maximum call stack size exceeded.')));
    const spiderMonkey = new Error('too much recursion');
    spiderMonkey.name = 'InternalError';
    assert.ok(outOfStack(spiderMonkey));
    assert.ok(!outOfStack(new RangeError('Invalid array length')));
    assert.ok(!outOfStack(new Error('Maximum call stack size exceeded')));
    assert.ok(!outOfStack('Maximum call stack size exceeded'));
  });
});
