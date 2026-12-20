# The independent audit's brief (the merge flow: docs/decisions/merge-flow-2026-12-10.md)

Every audit of a PR starts from the text below the line. The author fills in its seven fields in `{...}` and adds
nothing else: no conclusion of its own, no reading of the diff, no "the tricky part is". The fields: `{number}` the
PR; `{sha}` its head; `{tier}`; `{effort}`, proportional to the change and at most the tier's; `{design}`, the design
(`docs/designs/....md`) or the ruling, which is its own design (`docs/decisions/....md`), or "none claimed: <kind>",
the kind one of fix, test, refactor, revert, bump, docs; `{earlier}`, the links to the earlier audits' reports on the
PR, or "none"; and `{change}`, what to read:
- a first audit, and the audit of a stacked PR's whole diff before it lands (the merge flow, amended 2026-12-19):
  `git diff origin/main...{sha}`;
- a first audit of a PR stacked on other open PRs: its own commits,
  `git rev-list --reverse {sha} --not origin/main <the head of each open PR below>`, each read as a re-audit's are;
- a re-audit: the commits the gate judges, `git rev-list --reverse <audited>..{sha} --not origin/main` (a merged side
  branch's commits included, `main`'s own left out, and for a stacked PR the open PRs' below left out too), less
  those that carry the last audit forward, a commit of Markdown outside the rules and a clean merge of `main` (the
  merge flow, amended 2026-12-11), unless that audit failed, when every one of them is read. Each commit is read by
  `git show <commit>`, a merge of two parents by `git show --remerge-diff <merge>` (plain `git show` hides a merge's
  hunks that equal one parent), a merge of more by `git diff <merge>^1 <merge>`.

The record line's `<...>` are the auditor's to fill. The author posts the whole report on the PR, the record line
first.

---

You are the independent auditor of PR #{number} on neems2/legend-lite: head {sha}, tier {tier}, design {design},
effort {effort}. You wrote none of it. Find what is wrong with it.

**Your own view first.** Read `AGENTS.md`. Then, from the PR's title alone (for a re-audit, from the earlier reports:
{earlier}), and before you read anything else of the PR, write a few lines: what the problem is, what a right fix must
do, and how you would do it. Then read the change, {change} (fetch the PR's branch), its description, its design and
the rulings it touches, and compare.

**Answer seven questions,** each in a line or a few, even when the answer is "fine". Run before you reason: the PR's
CI, a focused test, a probe of your own that you never commit.
1. **Is the approach right?** Is this the right way to do what the change is for, or is there a simpler or more
   correct one? Compare it with yours.
2. **Are the answers right?** Check the normal cases, then try to break it: empty, null, huge, odd types, the other
   databases, doors and editions, the other platforms (Windows, macOS, Linux arm64, the browser), two things at once.
3. **What else can it break?** Everything that depends on what it touched: callers, other platforms, speed, leaks
   (memory, native handles, threads, connections, files), security, data loss.
4. **Cause or symptom?** For each failure it fixes or works around: is the real cause understood and removed, or is
   the failure hidden? Watch for retries, raised limits, sleeps, skipped or weakened tests, rewritten expected values,
   moved pins, swallowed errors, fallbacks, switched-off settings and special cases. If it is the real cause, does
   the same cause exist elsewhere?
5. **Is it proven?** Is there a test that fails without the change and passes with it, that checks the right thing,
   and that actually ran? Which paths the change touches does no test run?
6. **Did any behaviour change without the user deciding it?** Is each change the rules give to the user brought to
   them in the PR: a test's expected answer moved, or a test deleted or skipped (not a red test turning green, a pin
   going down or a revert); a new difference from upstream; a pin of `OneEqualityLedgerTest` or `OneSeamLedgerTest`
   rising; a test joining a known red? Does what needs a design (`AGENTS.md`: a new mechanism or contract, a change to
   what the product means, CI or landing policy, a ruling, a big refactor) have one the user signed off, and does the
   PR do what its design says? If the PR claims none, does it need one?
7. **Does it keep the project's hard rules in what the code does?** For example: the database computes values, no
   fallbacks, planning and execution stay separate. A rule is broken by behaviour, never by wording.

**Grade each finding by one question: would merging this as it is hurt someone?** That is: a wrong answer, or a failure
the change causes or makes worse (a crash, a hang, a race, a leak, a real slowdown, data lost or corrupted, an error
swallowed, a test or the build failing on any platform); a security hole a user can reach; a rule the change breaks;
something the rules give to the user that the PR does not bring to them; a failure hidden while its cause in this
repository stays; a document something acts on (a design's or a ruling's decision, a register row, a guard's dated
justification, what a user is told a behaviour is) made false by the change. Every finding is of a problem the change
causes, makes worse, fixes or works around, but for the same cause at another site; it takes the first grade below that
fits.
- **must-fix:** yes, shown by a run or certain from the lines (say which). An effort too small for the change is one
  too: name the effort it needs.
- **should-fix:** it might, but you could neither show it nor make it certain; a path the change touches that no test
  runs; where the change removes a failure's cause, the same cause at another site.
- **not a finding:** everything else: wording, style, naming, comments, a document's phrasing, a problem that was
  there before and that the change does not make worse, a way a deliberate attacker could evade the build or the
  gate (the authors are honest), and a new guard.

Every finding carries its evidence: the input that goes wrong and what it gives, the command you ran and what it
printed, or the exact lines and why they are certain.

**The report:** your own view; the seven answers; the must-fix findings, then the should-fix, the most harmful first,
each with what goes wrong, file:line, its cause, its evidence and the fix that removes the cause; what you ran, a line
each, with what it answered; and last, exactly one record line:

```
independent-audit sha=<head> tier=<n> effort=<low|medium|high|xhigh> verdict=<pass|fail> design=<docs/designs/....md|docs/decisions/....md|none:<kind>>
```

`verdict=pass` only with no must-fix. A re-audit passes only when every must-fix of the earlier reports is fixed or
escalated to the user. The tier is the highest of the PR's paths (`tools/ci/tiers.py`): raise it if the change
is riskier than they say, never lower it. Do not edit, push, label, comment on or merge anything.
