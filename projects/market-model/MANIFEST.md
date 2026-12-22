# market-model

Layer 2. Depends on **market-data**. Package root `market_model::`, prefixes `MM_` / `Mm_` / `mm`. Fitted and
interpolated market objects and the curve-model bindings a valuation reads. Model-independent observables (rate
indices and fixings) live in `market-data` (`MD_`).

| element | kind | note |
| --- | --- | --- |
| market_model::MmCurve | class | a curve in one model: currency, what its knots hold, interpolation, extrapolation; `knots` |
| market_model::MmCurveKnot | class | a knot of a curve in a market: (model, market, curve, layer, pillar) to date and value; `curve` |
| market_model::MmDiscountBinding | class | (model, currency, CSA) to the discount curve; `discountCurve` |
| market_model::MmIndexBinding | class | (model, rate index) to the projection curve; `projCurve`, `index` |
| market_model::MmKnotValueKind | enum | ZERO_RATE, DISCOUNT_FACTOR |
| market_model::MmInterpMethod | enum | LOG_LINEAR_DF, LINEAR_ZERO, LINEAR_DF |
| market_model::MmExtrapMethod | enum | FLAT_ZERO, FLAT_FORWARD |
| market_model::Store | store | MM_CURVE, MM_CURVE_KNOT, MM_DISCOUNT_BINDING, MM_INDEX_BINDING; includes market_data::Store |
| market_model::Mapping | mapping | sets `mmCurve`, `mmCurveKnot`, `mmDiscountBinding`, `mmIndexBinding`; includes market_data::Mapping |

Joins: `Mm_KnotCurve`, `Mm_DiscountCurve`, `Mm_ProjectionCurve`, `Mm_BindingIndex`.

## Conventions

- **Each enumeration's value is stored as its own name** (`'LOG_LINEAR_DF'`).
- **Curves:** `<CCY>_OIS` discounts under own-currency collateral, `<CCY>_DISC_<CSA>` under another's, and
  `<CCY>_<TENOR>` projects.
- **`CSA`** is a simplified collateral regime code (`USD-OIS`, `USD-GOV`, `EUR-OIS`, etc.) matching
  `COL_CSA_APPROX.CSA_APPROX` and `TC_TRADE.SIDE_LETTER_CSA`.
- **A zero rate** is continuously compounded, on ACT/365F time from the valuation date.
- **`PILLAR`** is the knot's stable name (`5Y`); `KNOT_DATE` is where it falls in this market. **`LAYER_ID`** is
  `BASE`: other layers are reserved.
- **Proposed parameter key convention** (for phase 2+ calibration and risk; see
  `docs/designs/2026-12-21-pricing-and-risk-architecture.md`): `MM~<TYPE>~<ASSET>~<CLASS>[~<INDEX>...]` (e.g.
  `MM~IR~EUR~OIS_ZERO~5Y`, `MM~IR_VOL~EUR~SABR_ALPHA~1Y~10Y`). `MM` objects carry fitted/interpolated structure and
  are normally left floating in risk calculations rather than frozen as independent inputs.
