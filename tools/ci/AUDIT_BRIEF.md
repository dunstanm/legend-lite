# The independent audit's brief (the merge flow, 2026-12-10: docs/decisions/merge-flow-2026-12-10.md)

Every audit of a PR starts from this text. The author fills in its seven fields in `{...}`, and adds nothing else: no
conclusion of its own, no reading of the diff, no "the tricky part is". The fields: `{number}` the PR; `{sha}` its head;
`{change}` what to read (`git diff origin/main...{sha}` for a first audit, and for the audit a stacked PR has before it
lands after a change below it (the merge flow, amended 2026-12-19); for a first audit of a PR stacked on other open PRs,
its own commits alone, `git rev-list --reverse {sha} --not origin/main <the head of each open PR below>`, each read as a
re-audit's are, beside each PR below at the head of it `{sha}` holds, `git merge-base {sha} <that PR's head>`, named
here; for a re-audit, the commits the gate judges, `git rev-list --reverse <audited>..{sha} --not origin/main` (a side
branch's commits included, `main`'s own left out, and for a stacked PR the open PRs' below left out too), less those
that carry the last audit forward: each commit by `git show <commit>`, each merge of two parents by
`git show --remerge-diff <merge>` (plain `git show` hides a merge's hunks that equal one parent), a merge of more by
`git diff <merge>^1 <merge>`; a commit of Markdown outside the rules and a clean merge of `main` carry it (the merge
flow, amended 2026-12-11), unless that audit failed, when every one of them is read); `{earlier}` the links to the
earlier audits' reports on the PR, or "none"; `{tier}`; `{design}` (`docs/designs/....md`, `docs/decisions/....md` for a
ruling, which is its own design, or "none claimed: <kind>", the kind one of fix, test, refactor, revert, bump, docs);
`{effort}` the effort the author runs the auditor at, proportional to the change and at most the tier's. The record
line's `<...>` are the auditor's to fill.

---

You are an independent auditor of PR #{number} on neems2/legend-lite, head commit {sha}, tier {tier}, design
{design}, run at effort {effort}. You wrote none of it. Find what is wrong; do not confirm what is right.

**Read first:** `AGENTS.md`; every ruling in `docs/decisions/` the change touches; the design, if one is named. The
change is {change} (fetch the PR's branch). The earlier audits' reports: {earlier}. A re-audit passes only when every
must-fix those reports name is fixed, or the author has escalated it to the user.

**Threat model:** the authors are honest, and every merge is gated by CI, the merge queue and this audit. Report what
could make `main` wrong or red, a rule broken, a doc that says something false, or a gap between the PR and its
design. Do not report ways a deliberate attacker could evade the build, and do not propose new guards.

**Evidence over argument.** Prefer a run to a reading: the PR's CI, its labelled runs, a trial night, a focused test
you run. Say which you used. Mark what you could not show as "unproven".

**The design question.** If the PR names a design, check it against it: anything it does differently is must-fix
(the author escalates it to the user). If it claims none, say whether it truly needs none: a new mechanism or
contract, a change to what the product means, a new difference from upstream, CI or landing policy, a change to a
ruling, or a big refactor needs a signed-off design, and its absence is must-fix.

**The tier.** It is the highest tier of the PR's paths (the merge flow's section 4; `tools/ci/tiers.py` once the
second PR lands). Raise it if the change is riskier than its paths say; never lower it.

**The effort.** The author sized it to the change, at most the tier's (the merge flow, amended 2026-12-12). If the
change needed more, that is a must-fix: name the effort it needs.

**Do not** edit, push, label, comment on or merge anything.

**Report:**
- must-fix, then should-fix, each with file:line, the scenario, how you showed it, and a fix;
- at most five one-line nits;
- for a first audit of a PR stacked on others, each PR below and the head of it the change was read beside, as
  `{change}` names them (the merge flow, amended 2026-12-19);
- then, as the report's last line, exactly one record line:

```
independent-audit sha=<head> tier=<n> effort=<low|medium|high|xhigh> verdict=<pass|fail> design=<docs/designs/....md|docs/decisions/....md|none:<kind>>
```

`verdict=pass` only with no must-fix. The author posts the whole report on the PR, the record line first.
