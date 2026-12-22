# market-data

Layer 1. Depends on **core-calendar**. Package root `market_data::`, prefixes `MD_` / `Md_` / `md`. Raw,
model-independent market observables: rate indices and their fixings. Fitted and interpolated curves, knots, and
curve-model bindings live in `market-model` (`MM_`).

| element | kind | note |
| --- | --- | --- |
| market_data::MdRateIndex | class | a rate index's conventions; `fixingCalendar`, `fixings` |
| market_data::MdFixing | class | a fixing with the time it was published; a correction is a later row |
| market_data::MdRateIndexKind | enum | TERM, OVERNIGHT |
| market_data::MdPeriodUnit | enum | WEEK, MONTH |
| market_data::MdDayCount | enum | ACT_360, ACT_365F, THIRTY_360, THIRTY_E_360, ACT_ACT_ISDA |
| market_data::MdBusinessDayConvention | enum | FOLLOWING, MODIFIED_FOLLOWING, PRECEDING, MODIFIED_PRECEDING, UNADJUSTED |
| market_data::Store | store | MD_RATE_INDEX, MD_FIXING; includes core_calendar::Store |
| market_data::Mapping | mapping | sets `mdRateIndex`, `mdFixing`; includes core_calendar::Mapping |

Joins: `Md_FixingIndex`, `Md_IndexCalendar`.

## Conventions

- **Each enumeration's value is stored as its own name** (`'ACT_360'`).
- **Rate indices** are named `<CCY>-<BENCHMARK>` (`USD-SOFR`, `EUR-EURIBOR-3M`).
- **An overnight index** has no tenor: both its tenor columns are null.
- **A joint fixing calendar** (pricing's `PR_JOINT_CALENDAR`) has no `fixingCalendar`, since core-calendar holds single
  ones.
- **Proposed snapshot key convention** (for phase 2+ market snapshots; see
  `docs/designs/2026-12-21-pricing-and-risk-architecture.md`): `MD~<TYPE>~<ASSET>~<CLASS>[~<INDEX>...][@<QUOTE>]`
  (e.g. `MD~IR~EUR~OIS~5Y`, `MD~FX~USDJPY~SPOT`, `MD~EQ~BRK.B~SPOT`, `MD~IR~EUR~OIS~5Y@bid`; default double value when
  no `@` suffix is given). `~` is used because it never appears in tickers, indices, or dates and needs no URL
  escaping.
