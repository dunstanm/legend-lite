// A REQUEST DEEPER THAN THE TAB'S STACK (the one-pass reader's follow-ups, 2026-12-16; the user's word on the follow-up,
// the same day: "Great let's do it"). A browser's stack cannot be raised, and a module that runs out of it is stopped by
// the browser's own error -- V8's and JavaScriptCore's a RangeError ("Maximum call stack size exceeded"), SpiderMonkey's
// an InternalError ("too much recursion") -- which no Java code in the module sees, so it escaped the module's every
// export, the folded answer each promises (planner.Folded) with it. The modules' glue (planner-answer.ts, the planner's;
// engine-module.ts, legend-engine's routes) answers it instead as the server answers a StackOverflowError, in the
// server's words for one (its type, then why), and asks the same module the next request: an overflow leaves it whole
// (measured 2026-12-16 in Node: 23 overflows in a row, then each probe answered as a fresh module answers it).

/** Whether `e` is the browser's error for a call that ran out of stack. */
export function outOfStack(e: unknown): boolean {
  return (e instanceof RangeError && /call stack/i.test(e.message))
    || (e instanceof Error && e.name === 'InternalError' && /recursion/i.test(e.message));
}

/** The words an overflow is answered in: a StackOverflowError's, as the server writes one, and what it means here. */
export const OUT_OF_STACK = "StackOverflowError: the request nests deeper than this browser's stack allows; a server answers it";
