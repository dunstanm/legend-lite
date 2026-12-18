// A DEEPHAVEN TEST'S SERVER (startDeephaven): the pinned Deephaven Community server (tools/deephaven: test input only,
// fetched by Bazel) started through its fixture (//testing EmbeddedDeephaven), for a browser test's driver. On the
// Deephaven branch (claude/deephaven-3-browser) this file also serves the risk demo's pages; on `main` it holds the
// starter alone (phase 2, unit 5 of docs/designs/2026-12-18-deephaven-landing-phase-2.md), and the pages come with the
// phases that land them.

import { spawn } from 'node:child_process';
import { tmpdir } from 'node:os';
import { runfileFromEnv } from '../../../tools/js/runfiles.mts';

/** Starts the Deephaven the fixture `fixture` names (with `args` and `env` beside the process's own), running
 *  the application whose runfiles path the variable `app` holds (the fixture's --app argument; none without it; the
 *  user, 2026-12-10: the fixture's settings its arguments): `next()` is the fixture's next JSON line (its address and
 *  key first, then a restart's word); `restart()` restarts the server; `stop()` stops it. */
export function startDeephaven({ quiet = false, fixture = 'DEEPHAVEN_FIXTURE', app, args = [], env: extra = {} } = {}) {
  // `bazel run` gives no TEST_TMPDIR: the server's data goes under the system's temporary directory
  const env = { ...process.env, TEST_TMPDIR: process.env.TEST_TMPDIR ?? tmpdir(), ...extra };
  const all = app === undefined ? args : [`--app=${runfileFromEnv(app)}`, ...args];
  const server = spawn(runfileFromEnv(fixture), all, { stdio: ['pipe', 'pipe', 'pipe'], env });
  server.stderr.on('data', (b) => {
    for (const line of String(b).split('\n')) {
      if (line && !(quiet && / INFO | DEBUG /.test(line))) process.stderr.write(`[deephaven] ${line}\n`);
    }
  });
  let said = '';
  const lines = [];
  server.stdout.on('data', (b) => {
    said += String(b);
    const all = said.split('\n');
    said = all.pop() ?? '';
    for (const l of all) if (l.startsWith('{')) lines.push(JSON.parse(l));
  });
  const next = async (what) => {
    for (let i = 0; i < 1800 && lines.length === 0; i++) {
      if (server.exitCode !== null) throw new Error(`the Deephaven fixture exited (${server.exitCode}) ${what}`);
      await new Promise((r) => setTimeout(r, 100));
    }
    if (lines.length === 0) throw new Error(`the fixture said nothing ${what}`);
    return lines.shift();
  };
  return {
    next,
    /** The fixture's process: the server runs in it or under it (a benchmark reads their CPU). */
    pid: server.pid,
    restart: () => server.stdin.write('restart\n'),
    stop: async () => {
      server.stdin.end();
      await new Promise((r) => setTimeout(r, 2000));
      if (server.exitCode === null) server.kill('SIGKILL');
    },
  };
}
