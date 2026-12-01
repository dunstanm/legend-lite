# Pricing on legend-lite: architecture and tenets

A relational pricing library: the model and the arithmetic are Pure (`projects/pricing`), legend-lite compiles them to SQL, the database computes every value, and a thin Python layer (`python/pricing`) rolls trades into rows and runs the queries.

Start with the [design tenets](DESIGN_TENETS.md). These pages describe the code in this commit and nothing later; each grows as the stack does.

| Page | What it covers |
| --- | --- |
| [DESIGN_TENETS.md](DESIGN_TENETS.md) | The rules the code holds to, and what checks each one |
| [architecture/model_and_store.md](architecture/model_and_store.md) | Tables, keys, model bindings, curve interpolation, the valuation query |
| [architecture/discount_factors.md](architecture/discount_factors.md) | The one discount-factor lookup: refusals as data, keyed by market |
| [architecture/error_handling.md](architecture/error_handling.md) | Named refusals |
| [architecture/dates_and_schedules.md](architecture/dates_and_schedules.md) | Calendars, day counts, schedules |
| [architecture/naming.md](architecture/naming.md) | One string name for every market-data value and model parameter |
| [architecture/instruments_and_rolling.md](architecture/instruments_and_rolling.md) | Specs, how a trade is rolled into rows, how a query is run |
| [architecture/engines_and_risk.md](architecture/engines_and_risk.md) | Named parameters and the one sensitivity engine |
| [architecture/calibration.md](architecture/calibration.md) | The one calibration engine: parameter maps, residuals priced by the database |
| [architecture/performance.md](architecture/performance.md) | How long a fit and a book's risk take on DuckDB and ClickHouse |
| [architecture/curves.md](architecture/curves.md) | Curve layers, left-only interpolation, bumps |
| [architecture/volatility.md](architecture/volatility.md) | Vol clocks, surfaces, swaptions |
| [architecture/differentiation.md](architecture/differentiation.md) | Derivatives the compiler derives from the pricing code (not ruled) |
| [testing.md](testing.md) | What runs where |
| [EXPERIMENTS_AND_ROADMAP.md](EXPERIMENTS_AND_ROADMAP.md) | The slice stack and the prototypes left out of it |

The project's exports and behaviour notes are in [`projects/pricing/MANIFEST.md`](../../../projects/pricing/MANIFEST.md).
