# Pricing tenets (proposed 2026-12-24, not ruled)

They sit under `AGENTS.md` and the three signed pricing pages (`2026-12-20-pricing-v1-linear-rates.md`,
`2026-12-21-pricing-and-risk-architecture.md`, `2026-12-22-pricing-data-model.md`). Where one only restates a signed
page for pricing work, the last column says so. Each has a question a reviewer can ask of a change.

| # | Tenet | The question | From |
|---|---|---|---|
| P1 | **One road, in Pure.** Every price, risk number and fitted point is a Pure function in `projects/`, planned to SQL. A caller in any other language only asks for it. | Does any value in this change come from code outside a Pure function in `projects/`? | the architecture page |
| P2 | **The database computes, loops included.** A fit's rounds are planned: a bounded `recurse`, or a number of statements fixed when the plan is made. Nothing decides to go round again while it runs. | After the plan is made, does any code choose a number, or how many times to loop? | new, for the fit |
| P3 | **Each fact has one home, with its history.** Terms belong to a contract by version; a trade is a quantity of a contract; a model is bound by `MODEL_ID`; fixings are rows with when they reached us. | If this row changed tomorrow, would yesterday's valuation still give yesterday's answer? | the data-model page |
| P4 | **Conventions are data from closed lists. Nothing defaults.** A value that can be stored and not priced is refused by name. | Does this formula make a choice that is not a column from a closed list? | the architecture page |
| P5 | **Refuse by name, once, where the input is read.** No zero, dropped row, default curve or duplicate key. The refusals can be listed as well as raised. | Can a bad row change a total without a named refusal? | version 1 |
| P6 | **Dates once, rates per scenario.** What depends on dates alone is computed once and shared by every market, scenario and round of a fit. | Does the part that changes with a scenario or a round do date arithmetic? | version 1 |
| P7 | **Risk is the exact derivative, chained by joins. Bumps are the check.** Risk to quotes is knot risk times the fit's Jacobian. | Is every sensitivity here checked against a bump or against QuantLib? | version 1; the Jacobian is new |
| P8 | **Risk is to factors that keep their name from day to day:** a pillar, a quote's tenor. | Would yesterday's 5Y and today's 5Y join as one factor? | new |
| P9 | **Pricers ask for observables.** A pricer asks for a discount factor or a forward, never how the curve is built. Each interpolation method states which knots a point moves with, and a test checks it. | Does a pricing formula name an interpolation method? | version 1 |
| P10 | **One fitter, fed by the pricing library's own expansion.** A quoted instrument is a contract in the payout tables, priced by the functions that price the book. The solver knows no instrument. A fit that does not converge writes no curve and says why. | Does the fitter describe an instrument with a formula of its own? | new |
| P11 | **Names at the edge, numbers in the joins.** One readable name per quote, fitted point and sensitivity for files and screens. Inside a query, keys are columns, or numbers given once by a numbering. A packed key states its range. | Does a large join compare a long composite string? Is a packed key's range written and refused beyond? | new; measured in `JOIN_KEYS.md` |
| P12 | **Proof from outside the code.** Expected answers are QuantLib's, frozen in the repository with their script, and identities: a quoted swap reprices to zero, trades sum to the book. | Would this test still pass if the code and its expected value were wrong in the same way? | version 1 |
| P13 | **Lean and measured.** SQL size per database is pinned and only goes down. Each pull request records a fixed book's time. | Did a size pin rise? Is the time recorded? | version 1 |
| P14 | **Say where it runs.** Each function states the databases it was run on, and "not run" for the rest. Where a database cannot run it, it is refused by name. | For each database not listed, is this refused by name? | version 1; refusal at planning is a wish |
