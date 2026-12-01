# Calendars, day counts and schedules

Dates are fixed when a trade is rolled and stored as contract facts, so no calendar logic runs in the pricing query.

## Calendars

Holiday data is the `core-calendar` project's tables, read through `ll.Frames` and held as `TableCalendar`s;
`JointCalendar` combines centres. A calendar knows the years it covers and refuses a date in a gap year.
*Limitation:* if the caller passes explicit coverage years, every year in the range counts as covered.

`tools/holiday_rules.py` generates calendar tables from rules for tests. Runtime code does not import it.

## Day counts

`ACT/365F`, `ACT/360`, `30/360`, `30/360_US`, `30E/360`, `30E/360_ISDA`, `ACT/ACT_ISDA`.

Defaults depend on currency and instrument: a term-index swap's fixed leg uses the interest-rate-swap convention
(USD `30/360`, EUR `30E/360`), an overnight-index swap uses `ACT/360`; GBP, JPY, AUD and CAD use `ACT/365F`.

## Schedules

Periods are generated backward or forward from the anchor, with optional front and back stubs, end-of-month handling,
business-day conventions, fixing lags and payment lags. An unregistered rate index or currency is refused rather than
given a default convention.

IMM dates (`imm_date`, `imm_quarter_end`, `next_imm_dates`) support futures.

## Expiry cuts and variance time

Option expiries are UTC timestamps resolved from named market cuts (`NY_1000`, `LON_1100`, `ECB_1415`, `TOK_1500`,
`SYD_1000` and others) with daylight saving, so an expiry's UTC date can differ from its local date. A currency with no
registered cut is refused.

## As-of time and valuation date

A scenario is valued at an as-of time; schedules, accruals and discount factors work in dates. One rule for the
whole run ties the two (`dates/asof.py`): a zone and a cut, 17:00 New York unless set. A scenario given only a date
is valued at that date's cut; given a time too, the time's local date in the run's zone must be that date
(`AS_OF_MISMATCH` otherwise).
