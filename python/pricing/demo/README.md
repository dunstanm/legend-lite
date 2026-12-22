# Demo notebooks

One notebook per slice of the stack. Each opens with that slice's commit description, then runs what the slice
adds, and ends with a scale or speed table. They are saved with their outputs, so they can be read without running.

| Notebook | Slice |
| --- | --- |
| `2a_rates_core.ipynb` | 2a |
| `2b_naming_schedules_rolling.ipynb` | 2b |
| `2c_parameter_risk.ipynb` | 2c |
| `2d_fixings_ois.ipynb` | 2d |
| `2e_calibration.ipynb` | 2e |
| `2f_xccy.ipynb` | 2f |
| `2g_curve_layers_splines.ipynb` | 2g |
| `3a_swaptions.ipynb` | 3a |
| `3b_sabr.ipynb` | 3b |
| `4a_book_session_risk.ipynb` | 4a |
| `4b_multi_curve.ipynb` | 4b |
| `5a_differentiation.ipynb` | 5a |
| `5b_derived_risk_and_fit.ipynb` | 5b |

Since 2026-12-22 every notebook is run against the full set (the top of the stack), not its own slice: the outputs
you see were produced by one tree, with the `MD~`/`MM~` names, the `MD_`/`MM_` tables and FX today. Timings are from one
run on a laptop with DuckDB in process, and are indicative only.

To run one again you need what `//python:pricing_test` has: the native compiler library (`//native:compiler`,
`LEGEND_LITE_LIBRARY`), and the Pure project files (`PRICING_PROJECT_FILES`, `CORE_CALENDAR_PROJECT_FILES`). There is
no Bazel target for the notebooks yet, and nothing checks that they still run after a later change.
