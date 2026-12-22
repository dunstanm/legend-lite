"""THE QUANTLIB ORACLE'S SNAP: frozen QuantLib answers for coupled multi-curve fits, schedules/day counts/calendars,
and overnight compounded coupons.

CI never runs QuantLib. A person runs this script locally against the pinned QuantLib and Python versions in
pins.env, and commits cases/*.json, answers.jsonl.gz, and ledger.tsv.

Three case families:
  - multicurve: curve sets with a dependency cycle (ql.MultiCurve), written as instrument equations in
    x_j = -ln D(knot_j) and checked to EQUATION_TOLERANCE (1e-11) on unit notional.
  - schedule: backward/forward generation, short and long stubs, end-of-month across leap-year February, joint
    calendars, all five business-day conventions, payment lags, fixing offsets, and all six phase-1 day counts.
  - overnight: compounded SOFR coupons (plain, lookback, lookback with observation shift where accrual days !=
    observation days, 30/360 coupon day count over ACT/360 SOFR, lockout, payment lag, and seasoned partial fixings),
    cross-checked against an independent daily-compounding calculation to OVERNIGHT_TOLERANCE (1e-12).

Usage (a person runs this, never CI):
    python -I snap.py <this directory> --write
    python -I snap.py <this directory> --check
"""

import argparse
import gzip
import hashlib
import json
import math
import os
import sys

import QuantLib as ql

EQUATION_TOLERANCE = 1e-11  # |equation| at QuantLib's knots, on unit notional
ACCURACY = 1e-12  # QuantLib's bootstrap accuracy
OVERNIGHT_TOLERANCE = 1e-12  # relative error vs independent daily compounding
DRIFT_TOLERANCE = 1e-14  # absolute for |x| <= 1, relative for larger values, in --check

DAY_COUNTS = [
    "ACT/360",
    "ACT/365F",
    "30/360",
    "30E/360",
    "30E/360_ISDA",
    "ACT/ACT_ISDA",
]

BDC_MAP = {
    "UNADJUSTED": ql.Unadjusted,
    "FOLLOWING": ql.Following,
    "MODIFIED_FOLLOWING": ql.ModifiedFollowing,
    "PRECEDING": ql.Preceding,
    "MODIFIED_PRECEDING": ql.ModifiedPreceding,
}


def parse_date(iso):
    y, m, d = (int(x) for x in iso.split("-"))
    return ql.Date(d, m, y)


def make_calendar(spec):
    if isinstance(spec, str):
        if spec == "TARGET":
            return ql.TARGET()
        if spec == "US_FED":
            return ql.UnitedStates(ql.UnitedStates.FederalReserve)
        if spec == "US_SOFR":
            return ql.UnitedStates(ql.UnitedStates.SOFR)
        raise ValueError(f"unknown calendar {spec!r}")
    cals = [make_calendar(s) for s in spec]
    if len(cals) == 1:
        return cals[0]
    cal = ql.JointCalendar(cals[0], cals[1])
    for extra in cals[2:]:
        cal = ql.JointCalendar(cal, extra)
    return cal


def make_day_count(name, termination_date=None):
    if name == "ACT/360":
        return ql.Actual360()
    if name == "ACT/365F":
        return ql.Actual365Fixed()
    if name == "30/360":
        return ql.Thirty360(ql.Thirty360.BondBasis)
    if name == "30E/360":
        return ql.Thirty360(ql.Thirty360.EurobondBasis)
    if name == "30E/360_ISDA":
        if termination_date is None:
            raise ValueError("30E/360_ISDA requires termination_date")
        return ql.Thirty360(ql.Thirty360.ISDA, termination_date)
    if name == "ACT/ACT_ISDA":
        return ql.ActualActual(ql.ActualActual.ISDA)
    raise ValueError(f"unknown day count {name!r}")


def holidays_in_range(cal, start_date, end_date):
    out = []
    d = start_date
    while d <= end_date:
        if not cal.isWeekend(d.weekday()) and cal.isHoliday(d):
            out.append(d.ISO())
        d = d + 1
    return out


def pins(here):
    out = {}
    with open(os.path.join(here, "pins.env"), encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#"):
                k, v = line.split("=", 1)
                out[k] = v
    if ql.__version__ != out["QUANTLIB_VERSION"]:
        sys.exit(f"VERSION: QuantLib {ql.__version__} is installed, pins.env holds {out['QUANTLIB_VERSION']}")
    minor = f"{sys.version_info.major}.{sys.version_info.minor}"
    if minor != out["PYTHON_MINOR"]:
        sys.exit(f"VERSION: Python {minor} is running, pins.env holds {out['PYTHON_MINOR']}")
    return out


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def json_digest(obj):
    return sha256_bytes(json.dumps(obj, sort_keys=True, separators=(",", ":")).encode())


# ---------------------------------------------------------------------------------------------------------------
# Family 1: multicurve
# ---------------------------------------------------------------------------------------------------------------
class Terms:
    """The equations of one case, gathered instrument by instrument."""

    def __init__(self, today, day_count, knot_times):
        self.today, self.dc = today, day_count
        self.times = knot_times  # per curve: [0, t_1, ...]
        self.offset, n = [], 0
        for ts in knot_times:
            self.offset.append(n)
            n += len(ts) - 1
        self.unknowns = n
        self.rows, self.k0, self.k1 = [], [], []

    def x(self, curve, date, sign=1.0):
        """-ln D_curve(date) as {unknown: weight}, times sign. Unknown 0 is the reference date (x = 0)."""
        ts = self.times[curve]
        t = self.dc.yearFraction(self.today, date)
        if not -1e-12 <= t <= ts[-1] + 1e-12:
            raise ValueError(f"curve {curve} is read at {date.ISO()}, past its last knot")
        k = 1
        while k < len(ts) - 1 and ts[k] < t:
            k += 1
        w1 = (t - ts[k - 1]) / (ts[k] - ts[k - 1])
        out = {}
        for kk, w in ((k - 1, 1.0 - w1), (k, w1)):
            if kk > 0 and w != 0.0:
                out[self.offset[curve] + kk] = sign * w
        return out

    @staticmethod
    def add(*parts):
        out = {}
        for p in parts:
            for j, w in p.items():
                out[j] = out.get(j, 0.0) + w
        return {j: w for j, w in out.items() if w != 0.0}

    def begin(self):
        self.k0.append(0.0)
        self.k1.append(0.0)
        return len(self.k0) - 1

    def term(self, i, c0, c1, weights):
        if not weights:  # exp(0): a constant
            self.k0[i] += c0
            self.k1[i] += c1
        else:
            self.rows.append((i, c0, c1, sorted(weights.items())))

    def residuals(self, quotes, x):
        f = [a + b * q for a, b, q in zip(self.k0, self.k1, quotes)]
        for i, c0, c1, w in self.rows:
            f[i] += (c0 + c1 * quotes[i]) * math.exp(sum(a * x[j] for j, a in w))
        return f


def knots_of(curves):
    return [0.0] + [-math.log(d) for c in curves for _, d in c.nodes()[1:]]


def tenor_basis(quotes, want_terms):
    cal = ql.TARGET()
    today = cal.adjust(ql.Date(23, 10, 2025))
    ql.Settings.instance().evaluationDate = today
    dc = ql.Actual360()
    spot = cal.advance(today, 2, ql.Days)
    disc = ql.YieldTermStructureHandle(ql.FlatForward(spot, 0.02, ql.Actual360()))
    h3, h6 = ql.RelinkableYieldTermStructureHandle(), ql.RelinkableYieldTermStructureHandle()
    e3, e6 = ql.Euribor3M(h3), ql.Euribor6M(h6)
    Q = lambda v: ql.QuoteHandle(ql.SimpleQuote(v))
    hs3, hs6, inst = [], [], []
    it = iter(quotes)
    for i in range(1, 10):
        q = next(it)
        hs3.append(
            ql.FraRateHelper(
                Q(q),
                i,
                i + 3,
                e3.fixingDays(),
                e3.fixingCalendar(),
                e3.businessDayConvention(),
                e3.endOfMonth(),
                e3.dayCounter(),
                ql.Pillar.LastRelevantDate,
            )
        )
        inst.append(("FRA", i))
    for i in range(2, 11):
        hs3.append(
            ql.IborIborBasisSwapRateHelper(
                Q(next(it)),
                ql.Period(i, ql.Years),
                e3.fixingDays(),
                e3.fixingCalendar(),
                e3.businessDayConvention(),
                e3.endOfMonth(),
                e3,
                e6,
                disc,
                True,
            )
        )
        inst.append(("BASIS", 12 * i))
    for i in range(1, 4):
        hs6.append(
            ql.IborIborBasisSwapRateHelper(
                Q(next(it)),
                ql.Period(6 * i, ql.Months),
                e3.fixingDays(),
                e3.fixingCalendar(),
                e3.businessDayConvention(),
                e3.endOfMonth(),
                e3,
                e6,
                disc,
                False,
            )
        )
        inst.append(("BASIS", 6 * i))
    for i in range(2, 11):
        hs6.append(
            ql.SwapRateHelper(
                Q(next(it)),
                ql.Period(i, ql.Years),
                e6.fixingCalendar(),
                ql.Annual,
                ql.Following,
                ql.Thirty360(ql.Thirty360.BondBasis),
                e6,
                ql.QuoteHandle(),
                ql.Period(0, ql.Days),
                disc,
            )
        )
        inst.append(("SWAP", 12 * i))
    c3 = ql.GlobalPiecewiseLogLinearDiscount(today, hs3, dc, ql.GlobalBootstrap(ACCURACY))
    c6 = ql.GlobalPiecewiseLogLinearDiscount(today, hs6, dc, ql.GlobalBootstrap(ACCURACY))
    mc = ql.MultiCurve(ACCURACY)
    keep = (mc, mc.addBootstrappedCurve(h3, c3), mc.addBootstrappedCurve(h6, c6))
    x = knots_of([c3, c6])
    if not want_terms:
        return x, None, keep
    T = Terms(today, dc, [[dc.yearFraction(today, d) for d, _ in c.nodes()] for c in (c3, c6)])

    def forward(curve, idx, fixing):  # (D(value)/D(maturity) - 1)/tau, the index's own dates
        v = idx.valueDate(fixing)
        m = idx.maturityDate(v)
        return T.add(T.x(curve, m), T.x(curve, v, -1.0)), idx.dayCounter().yearFraction(v, m)

    def float_leg(i, curve, idx, leg, sign, spread):
        for cf in leg:
            cp = ql.as_floating_rate_coupon(cf)
            w, tau = forward(curve, idx, cp.fixingDate())
            g = sign * cp.accrualPeriod() * disc.discount(cp.date())
            T.term(i, g / tau, 0.0, w)
            T.term(i, -g / tau, g if spread else 0.0, {})

    def ibor_leg(idx, months, tenor):
        mat = cal.advance(spot, ql.Period(months, ql.Months), idx.businessDayConvention())
        s = ql.MakeSchedule(
            spot,
            mat,
            ql.Period(tenor, ql.Months),
            calendar=idx.fixingCalendar(),
            convention=idx.businessDayConvention(),
            endOfMonth=idx.endOfMonth(),
            forwards=True,
        )
        return ql.IborLeg([1.0], s, idx)

    for kind, m in inst:
        i = T.begin()
        if kind == "FRA":
            start = cal.advance(spot, m, ql.Months, e3.businessDayConvention(), e3.endOfMonth())
            mat = e3.maturityDate(start)
            T.term(i, 1.0, 0.0, T.add(T.x(0, mat), T.x(0, start, -1.0)))
            T.term(i, -1.0, -e3.dayCounter().yearFraction(start, mat), {})
        elif kind == "BASIS":
            float_leg(i, 0, e3, ibor_leg(e3, m, 3), +1.0, True)
            float_leg(i, 1, e6, ibor_leg(e6, m, 6), -1.0, False)
        else:
            sw = ql.MakeVanillaSwap(
                ql.Period(m, ql.Months),
                e6,
                0.0,
                ql.Period(0, ql.Days),
                settlementDays=e6.fixingDays(),
                fixedLegDayCount=ql.Thirty360(ql.Thirty360.BondBasis),
                fixedLegTenor=ql.Period(1, ql.Years),
                fixedLegConvention=ql.Following,
                fixedLegTerminationDateConvention=ql.Following,
            )
            float_leg(i, 1, e6, sw.floatingLeg(), +1.0, False)
            for cf in sw.fixedLeg():
                cp = ql.as_coupon(cf)
                T.term(i, 0.0, -cp.accrualPeriod() * disc.discount(cp.date()), {})
    return x, T, keep


def tenor_basis_scenarios():
    flat = [0.03] * 9 + [0.002] * 9 + [0.002] * 3 + [0.03] * 9  # QuantLib's test
    steep = (
        [0.021 + 0.0008 * i for i in range(9)]
        + [0.0012 + 0.0001 * i for i in range(9)]
        + [0.0009, 0.0010, 0.0011]
        + [0.026 + 0.0011 * i for i in range(9)]
    )
    inverted = (
        [0.041 - 0.0009 * i for i in range(9)]
        + [0.0005] * 9
        + [0.0004, 0.0005, 0.0005]
        + [0.036 - 0.0006 * i for i in range(9)]
    )
    return [("QUANTLIB_TEST", flat), ("STEEP_WIDE_BASIS", steep), ("INVERTED_TIGHT_BASIS", inverted)]


XCCY_TENORS = [6, 12, 24, 36, 48, 60, 84, 120]  # months: the EUR discount curve's basis swaps
OIS_TENORS = [3, 6, 12, 24, 36, 48, 60, 84, 120]  # months: the ESTR curve's swaps


def xccy_usd_csa(quotes, want_terms):
    cal = ql.JointCalendar(ql.TARGET(), ql.UnitedStates(ql.UnitedStates.SOFR))
    today = cal.adjust(ql.Date(23, 10, 2025))
    ql.Settings.instance().evaluationDate = today
    dc = ql.Actual360()
    usd = ql.YieldTermStructureHandle(ql.FlatForward(today, 0.040, ql.Actual360()))
    sofr = ql.Sofr(usd)
    Q = lambda v: ql.QuoteHandle(ql.SimpleQuote(v))
    qd, qe = quotes[: len(XCCY_TENORS)], quotes[len(XCCY_TENORS) :]
    hd, he = ql.RelinkableYieldTermStructureHandle(), ql.RelinkableYieldTermStructureHandle()
    hs_e = [ql.OISRateHelper(2, ql.Period(m, ql.Months), Q(q), ql.Estr(), hd) for m, q in zip(OIS_TENORS, qe)]
    hs_d = [
        ql.MtMCrossCurrencyBasisSwapRateHelper(
            Q(q), ql.Period(m, ql.Months), 2, cal, ql.ModifiedFollowing, False, ql.Estr(he), sofr, usd, False, True,
            False, ql.Quarterly,
        )
        for m, q in zip(XCCY_TENORS, qd)
    ]
    ce = ql.GlobalPiecewiseLogLinearDiscount(today, hs_e, dc, ql.GlobalBootstrap(ACCURACY))
    cd = ql.GlobalPiecewiseLogLinearDiscount(today, hs_d, dc, ql.GlobalBootstrap(ACCURACY))
    mc = ql.MultiCurve(ACCURACY)
    keep = (mc, mc.addBootstrappedCurve(he, ce), mc.addBootstrappedCurve(hd, cd), cd, ce, hd, he)
    estr = ql.Estr(he)
    x = knots_of([cd, ce])
    if not want_terms:
        return x, None, keep
    T = Terms(today, dc, [[dc.yearFraction(today, d) for d, _ in c.nodes()] for c in (cd, ce)])
    D, E = 0, 1  # curve numbers: EUR discount under USD collateral, ESTR
    spot = cal.advance(today, 2, ql.Days, ql.ModifiedFollowing)

    def overnight(i, leg, sign, spread):
        for cf in leg:
            cp = ql.as_floating_rate_coupon(cf)
            pay = T.x(D, cp.date(), -1.0)
            T.term(i, sign, 0.0, T.add(T.x(E, cp.accrualEndDate()), T.x(E, cp.accrualStartDate(), -1.0), pay))
            T.term(i, -sign, sign * cp.accrualPeriod() if spread else 0.0, pay)

    for m in XCCY_TENORS:  # MtM cross-currency basis swap: the USD resetting leg resets to par (PV = 0)
        i = T.begin()
        s = ql.MakeSchedule(
            spot,
            spot + ql.Period(m, ql.Months),
            ql.Period(3, ql.Months),
            calendar=cal,
            convention=ql.ModifiedFollowing,
            endOfMonth=False,
            backwards=True,
        )
        overnight(i, ql.OvernightLeg([1.0], s, estr), +1.0, True)
        T.term(i, -1.0, 0.0, T.x(D, s[0], -1.0))
        T.term(i, +1.0, 0.0, T.x(D, s[len(s) - 1], -1.0))
    for m in OIS_TENORS:  # ESTR OIS discounted on the EUR curve under USD collateral
        i = T.begin()
        sw = ql.MakeOIS(
            ql.Period(m, ql.Months), estr, 0.0, ql.Period(0, ql.Days), settlementDays=2, discountingTermStructure=hd
        )
        overnight(i, sw.overnightLeg(), +1.0, False)
        for cf in sw.fixedLeg():
            cp = ql.as_coupon(cf)
            T.term(i, 0.0, -cp.accrualPeriod(), T.x(D, cp.date(), -1.0))
    return x, T, keep


def xccy_scenarios():
    n, m = len(XCCY_TENORS), len(OIS_TENORS)
    base = [-0.0008 - 0.00012 * i for i in range(n)] + [0.0195 + 0.0007 * i for i in range(m)]
    wide = [-0.0030 - 0.00030 * i for i in range(n)] + [0.0150 + 0.0016 * i for i in range(m)]
    inverted = [0.0004 + 0.00005 * i for i in range(n)] + [0.0340 - 0.0010 * i for i in range(m)]
    return [("BASE", base), ("WIDE_BASIS_STEEP", wide), ("POSITIVE_BASIS_INVERTED", inverted)]


MULTICURVE_CASES = [
    (
        "multicurve_tenor_basis",
        tenor_basis,
        tenor_basis_scenarios,
        ["EUR_3M", "EUR_6M"],
        "QuantLib test-suite/piecewiseyieldcurve.cpp, testMultiCurveTwoPiecewiseYieldCurves",
    ),
    (
        "multicurve_xccy_usd_csa",
        xccy_usd_csa,
        xccy_scenarios,
        ["EUR_DISC_USD_CSA", "EUR_ESTR"],
        "ESTR OIS collateralised in USD with FX-resetting (MtM) ESTR-against-SOFR basis swaps; solved by ql.MultiCurve",
    ),
]


# ---------------------------------------------------------------------------------------------------------------
# Family 2: schedule (calendars, conventions, stubs, EOM, payment lag, fixing offset, all six phase-1 day counts)
# ---------------------------------------------------------------------------------------------------------------
def build_schedule_scenario(params):
    cal = make_calendar(params["calendar"])
    eff = parse_date(params["effective_date"])
    term = parse_date(params["termination_date"])
    tenor = ql.Period(params["frequency"])
    bdc = BDC_MAP[params["convention"]]
    term_bdc = BDC_MAP[params.get("termination_convention", params["convention"])]
    rule = ql.DateGeneration.Backward if params["rule"] == "BACKWARD" else ql.DateGeneration.Forward
    eom = bool(params["end_of_month"])
    first_date = parse_date(params["first_date"]) if params.get("first_date") else ql.Date()
    next_to_last = parse_date(params["next_to_last_date"]) if params.get("next_to_last_date") else ql.Date()
    sched = ql.Schedule(eff, term, tenor, cal, bdc, term_bdc, rule, eom, first_date, next_to_last)
    dates = list(sched)
    pay_lag = int(params["payment_lag_days"])
    fix_off = int(params["fixing_offset_days"])
    adj_term = dates[-1]
    dcs = {dc_name: make_day_count(dc_name, adj_term) for dc_name in DAY_COUNTS}
    periods = []
    for idx in range(len(dates) - 1):
        start, end = dates[idx], dates[idx + 1]
        pay_date = cal.advance(end, pay_lag, ql.Days, ql.Following)
        fix_date = cal.advance(start, fix_off, ql.Days, ql.Preceding)
        year_fractions = {dc_name: dcs[dc_name].yearFraction(start, end) for dc_name in DAY_COUNTS}
        periods.append(
            dict(
                index=idx,
                accrual_start=start.ISO(),
                accrual_end=end.ISO(),
                calendar_days=end - start,
                payment_date=pay_date.ISO(),
                fixing_date=fix_date.ISO(),
                year_fractions=year_fractions,
            )
        )
    return dict(dates=[d.ISO() for d in dates], periods=periods)


def schedule_cases():
    specs = [
        (
            "schedule_backward_short_front",
            "Backward schedule with short front stub on TARGET",
            dict(
                calendar="TARGET",
                effective_date="2026-01-15",
                termination_date="2027-06-30",
                frequency="6M",
                rule="BACKWARD",
                convention="MODIFIED_FOLLOWING",
                end_of_month=False,
                payment_lag_days=2,
                fixing_offset_days=-2,
            ),
            [("BASE", {})],
        ),
        (
            "schedule_backward_long_front",
            "Backward schedule with long front stub (explicit first_date) on TARGET",
            dict(
                calendar="TARGET",
                effective_date="2026-01-15",
                termination_date="2027-06-30",
                frequency="6M",
                rule="BACKWARD",
                first_date="2026-12-30",
                convention="MODIFIED_FOLLOWING",
                end_of_month=False,
                payment_lag_days=2,
                fixing_offset_days=-2,
            ),
            [("BASE", {})],
        ),
        (
            "schedule_forward_short_back",
            "Forward schedule with short back stub on US FederalReserve",
            dict(
                calendar="US_FED",
                effective_date="2026-01-15",
                termination_date="2027-04-30",
                frequency="6M",
                rule="FORWARD",
                convention="MODIFIED_FOLLOWING",
                end_of_month=False,
                payment_lag_days=2,
                fixing_offset_days=-2,
            ),
            [("BASE", {})],
        ),
        (
            "schedule_forward_long_back",
            "Forward schedule with long back stub (explicit next_to_last_date) on US FederalReserve",
            dict(
                calendar="US_FED",
                effective_date="2026-01-15",
                termination_date="2027-04-30",
                frequency="6M",
                rule="FORWARD",
                next_to_last_date="2026-07-15",
                convention="MODIFIED_FOLLOWING",
                end_of_month=False,
                payment_lag_days=2,
                fixing_offset_days=-2,
            ),
            [("BASE", {})],
        ),
        (
            "schedule_eom_leap_feb",
            "End-of-month rule across leap-year February (2024-02-29 to 2025-05-30) exercising 30E/360_ISDA",
            dict(
                calendar="TARGET",
                effective_date="2024-02-29",
                termination_date="2025-05-30",
                frequency="3M",
                rule="BACKWARD",
                convention="MODIFIED_FOLLOWING",
                payment_lag_days=2,
                fixing_offset_days=-2,
            ),
            [
                ("EOM_TRUE", {"end_of_month": True}),
                ("EOM_FALSE", {"end_of_month": False}),
                ("TERM_FEB_28", {"end_of_month": True, "termination_date": "2025-02-28"}),
            ],
        ),
        (
            "schedule_joint_cal_conventions",
            "Joint calendar TARGET + US FederalReserve exercising all five business-day conventions",
            dict(
                calendar=["TARGET", "US_FED"],
                effective_date="2026-05-31",
                termination_date="2026-11-01",
                frequency="3M",
                rule="BACKWARD",
                first_date="2026-09-07",
                end_of_month=False,
                payment_lag_days=2,
                fixing_offset_days=-2,
            ),
            [
                ("UNADJUSTED", {"convention": "UNADJUSTED"}),
                ("FOLLOWING", {"convention": "FOLLOWING"}),
                ("MODIFIED_FOLLOWING", {"convention": "MODIFIED_FOLLOWING"}),
                ("PRECEDING", {"convention": "PRECEDING"}),
                ("MODIFIED_PRECEDING", {"convention": "MODIFIED_PRECEDING"}),
            ],
        ),
    ]
    out = []
    for name, source, base, scenarios in specs:
        cal = make_calendar(base["calendar"])
        eff = parse_date(base["effective_date"])
        term = parse_date(base["termination_date"])
        hols = holidays_in_range(cal, eff - 30, term + 30)
        case_obj = dict(
            kind="schedule",
            case=name,
            source=source,
            day_counts=DAY_COUNTS,
            base=base,
            holidays=hols,
            scenarios=[dict(name=s, overrides=ov) for s, ov in scenarios],
        )
        answers = []
        for s, ov in scenarios:
            params = dict(base)
            params.update(ov)
            payload = build_schedule_scenario(params)
            answers.append((s, payload, 0.0))
        # Structural checks that ensure each case actually tests what its name promises
        if name == "schedule_backward_long_front":
            assert answers[0][1]["periods"][0]["calendar_days"] > 300, "long front stub must exceed 300 days"
        if name == "schedule_forward_long_back":
            assert answers[0][1]["periods"][-1]["calendar_days"] > 250, "long back stub must exceed 250 days"
        if name == "schedule_eom_leap_feb":
            by_name = {s: payload for s, payload, _ in answers}
            assert by_name["EOM_TRUE"]["dates"] != by_name["EOM_FALSE"]["dates"], (
                "EOM_TRUE and EOM_FALSE must produce distinct dates"
            )
            for sc_name in ("EOM_TRUE", "EOM_FALSE"):
                diffs = [
                    abs(p["year_fractions"]["30E/360_ISDA"] - p["year_fractions"]["30E/360"])
                    for p in by_name[sc_name]["periods"]
                ]
                assert max(diffs) > 1e-6, (
                    f"{sc_name}: 30E/360_ISDA must differ from 30E/360 on a non-termination Feb end"
                )
            pair = ("2024-11-29", "2025-02-28")
            p_non_term = next(
                p for p in by_name["EOM_TRUE"]["periods"] if (p["accrual_start"], p["accrual_end"]) == pair
            )
            p_term = next(
                p for p in by_name["TERM_FEB_28"]["periods"] if (p["accrual_start"], p["accrual_end"]) == pair
            )
            assert abs(p_non_term["year_fractions"]["30E/360_ISDA"] - p_non_term["year_fractions"]["30E/360"]) > 1e-6, (
                "EOM_TRUE: 30E/360_ISDA must differ from 30E/360 on non-termination 2025-02-28"
            )
            assert abs(p_term["year_fractions"]["30E/360_ISDA"] - p_term["year_fractions"]["30E/360"]) <= 1e-12, (
                "TERM_FEB_28: 30E/360_ISDA must equal 30E/360 when 2025-02-28 is the termination date"
            )
            assert abs(
                p_non_term["year_fractions"]["30E/360_ISDA"] - p_term["year_fractions"]["30E/360_ISDA"]
            ) > 1e-6, "30E/360_ISDA must differ between non-termination and termination 2025-02-28 on identical dates"
        if name == "schedule_joint_cal_conventions":
            seen = {tuple(p["dates"]) for _, p, _ in answers}
            assert len(seen) == 5, f"expected 5 distinct schedules across conventions, got {len(seen)}"
        out.append((name, "schedule", case_obj, answers))
    return out


# ---------------------------------------------------------------------------------------------------------------
# Family 3: overnight (compounded SOFR coupons cross-checked against independent daily compounding)
# ---------------------------------------------------------------------------------------------------------------
OVERNIGHT_KNOTS = [
    ("2026-06-01", 1.000000000000),
    ("2026-07-01", 0.996838343198),
    ("2026-08-01", 0.993414991834),
    ("2026-09-01", 0.989882775640),
    ("2026-10-01", 0.986352910025),
    ("2026-11-01", 0.982567231018),
    ("2026-12-01", 0.978791445102),
]

OVERNIGHT_SEASONED_FIXINGS = [
    ("2026-07-13", 0.0385),
    ("2026-07-14", 0.0386),
    ("2026-07-15", 0.0387),
    ("2026-07-16", 0.0388),
    ("2026-07-17", 0.0390),
    ("2026-07-20", 0.0391),
    ("2026-07-21", 0.0392),
    ("2026-07-22", 0.0390),
    ("2026-07-23", 0.0389),
    ("2026-07-24", 0.0388),
    ("2026-07-27", 0.0393),
    ("2026-07-28", 0.0394),
    ("2026-07-29", 0.0395),
    ("2026-07-30", 0.0396),
    ("2026-07-31", 0.0397),
    ("2026-08-03", 0.0398),
    ("2026-08-04", 0.0399),
    ("2026-08-05", 0.0401),
    ("2026-08-06", 0.0402),
    ("2026-08-07", 0.0400),
]


def business_dates(cal, start_date, end_date):
    out = [start_date]
    d = cal.advance(start_date, 1, ql.Days)
    while d < end_date:
        out.append(d)
        d = cal.advance(d, 1, ql.Days)
    out.append(end_date)
    return out


def independent_overnight(cal, curve, eval_date, start_date, end_date, pay_date, notional, spread, coupon_dc,
                          lookback_days, lockout_days, apply_obs_shift, fixings_map):
    index_dc = ql.Actual360()
    a_dates = business_dates(cal, start_date, end_date)
    n = len(a_dates) - 1
    if apply_obs_shift:
        obs_dates = [cal.advance(d, -lookback_days, ql.Days) for d in a_dates]
        fix_dates = list(obs_dates[:-1])
        dts = [index_dc.yearFraction(obs_dates[k], obs_dates[k + 1]) for k in range(n)]
        obs_days = obs_dates[-1] - obs_dates[0]
    else:
        obs_dates = a_dates
        fix_dates = [cal.advance(d, -lookback_days, ql.Days) for d in a_dates[:-1]]
        dts = [index_dc.yearFraction(a_dates[k], a_dates[k + 1]) for k in range(n)]
        obs_days = end_date - start_date
    if lockout_days > 0:
        # QuantLib locks the last `lockout_days` fixing dates to the fixing `lockout_days` steps before the end
        lock_idx = n - 1 - lockout_days
        if lock_idx >= 0:
            lock_date = fix_dates[lock_idx]
            for k in range(lock_idx + 1, n):
                fix_dates[k] = lock_date
    compound = 1.0
    for f, dt in zip(fix_dates, dts):
        if f.ISO() in fixings_map:
            r = fixings_map[f.ISO()]
        else:
            if f < eval_date:
                raise ValueError(f"missing historical fixing for {f.ISO()} (< eval_date {eval_date.ISO()})")
            f_next = cal.advance(f, 1, ql.Days)
            tau_f = index_dc.yearFraction(f, f_next)
            r = (curve.discount(f) / curve.discount(f_next) - 1.0) / tau_f
        compound *= 1.0 + r * dt
    tau_c = sum(dts)
    tau = coupon_dc.yearFraction(start_date, end_date)
    rate_all_in = (compound - 1.0) / tau_c + spread
    amount = notional * ((compound - 1.0) * (tau / tau_c) + spread * tau)
    pv = amount * curve.discount(pay_date)
    return dict(
        rate=rate_all_in,
        amount=amount,
        pv=pv,
        tau=tau,
        tau_c=tau_c,
        accrual_days=end_date - start_date,
        obs_days=obs_days,
        compound_factor=compound,
    )


def overnight_cases():
    cal = make_calendar("US_SOFR")
    notional = 1_000_000.0
    spread = 0.0010
    scenarios = [
        dict(
            name="PLAIN",
            eval_date="2026-06-01",
            accrual_start="2026-07-15",
            accrual_end="2026-10-15",
            lookback_days=0,
            apply_observation_shift=False,
            lockout_days=0,
            payment_lag_days=0,
            coupon_day_count="ACT/360",
            fixings=[],
        ),
        dict(
            name="LOOKBACK_5B_NO_SHIFT",
            eval_date="2026-06-01",
            accrual_start="2026-07-15",
            accrual_end="2026-10-15",
            lookback_days=5,
            apply_observation_shift=False,
            lockout_days=0,
            payment_lag_days=0,
            coupon_day_count="ACT/360",
            fixings=[],
        ),
        dict(
            name="LOOKBACK_5B_OBS_SHIFT_DIFF_DAYS",
            eval_date="2026-06-01",
            accrual_start="2026-07-06",
            accrual_end="2026-10-05",
            lookback_days=5,
            apply_observation_shift=True,
            lockout_days=0,
            payment_lag_days=0,
            coupon_day_count="ACT/360",
            fixings=[],
        ),
        dict(
            name="COUPON_DC_30_360",
            eval_date="2026-06-01",
            accrual_start="2026-07-15",
            accrual_end="2026-10-15",
            lookback_days=0,
            apply_observation_shift=False,
            lockout_days=0,
            payment_lag_days=0,
            coupon_day_count="30/360",
            fixings=[],
        ),
        dict(
            name="LOCKOUT_3B",
            eval_date="2026-06-01",
            accrual_start="2026-07-15",
            accrual_end="2026-10-15",
            lookback_days=0,
            apply_observation_shift=False,
            lockout_days=3,
            payment_lag_days=0,
            coupon_day_count="ACT/360",
            fixings=[],
        ),
        dict(
            name="PAYMENT_LAG_2B",
            eval_date="2026-06-01",
            accrual_start="2026-07-15",
            accrual_end="2026-10-15",
            lookback_days=0,
            apply_observation_shift=False,
            lockout_days=0,
            payment_lag_days=2,
            coupon_day_count="ACT/360",
            fixings=[],
        ),
        dict(
            name="SEASONED_PARTIAL_FIXINGS",
            eval_date="2026-08-10",
            accrual_start="2026-07-15",
            accrual_end="2026-10-15",
            lookback_days=2,
            apply_observation_shift=False,
            lockout_days=0,
            payment_lag_days=2,
            coupon_day_count="ACT/360",
            fixings=[[d, r] for d, r in OVERNIGHT_SEASONED_FIXINGS],
        ),
    ]
    hols = holidays_in_range(cal, parse_date("2026-05-15"), parse_date("2026-12-15"))
    case_obj = dict(
        kind="overnight",
        case="overnight_compounded_coupons",
        source="QuantLib OvernightIndexedCoupon variants over a sloped SOFR discount curve",
        calendar="US_SOFR",
        index_day_count="ACT/360",
        notional=notional,
        spread=spread,
        curve_knots=[[d, df] for d, df in OVERNIGHT_KNOTS],
        holidays=hols,
        scenarios=scenarios,
    )
    answers = []
    for sc in scenarios:
        eval_date = parse_date(sc["eval_date"])
        ql.Settings.instance().evaluationDate = eval_date
        ql.IndexManager.instance().clearHistories()
        knots_from_eval = []
        base_curve_ref = ql.DiscountCurve(
            [parse_date(d) for d, _ in OVERNIGHT_KNOTS],
            [df for _, df in OVERNIGHT_KNOTS],
            ql.Actual360(),
            cal,
        )
        # Re-anchor curve to eval_date when seasoned so QuantLib discounts from eval_date cleanly
        eval_df = base_curve_ref.discount(eval_date)
        k_dates = [eval_date]
        k_dfs = [1.0]
        for d_iso, df in OVERNIGHT_KNOTS:
            d = parse_date(d_iso)
            if d > eval_date:
                k_dates.append(d)
                k_dfs.append(df / eval_df)
        crv = ql.DiscountCurve(k_dates, k_dfs, ql.Actual360(), cal)
        h = ql.YieldTermStructureHandle(crv)
        sofr = ql.Sofr(h)
        fix_map = {d: r for d, r in sc["fixings"]}
        for d_iso, r in sc["fixings"]:
            sofr.addFixing(parse_date(d_iso), r)
        start = parse_date(sc["accrual_start"])
        end = parse_date(sc["accrual_end"])
        pay = cal.advance(end, sc["payment_lag_days"], ql.Days, ql.Following)
        coupon_dc = make_day_count(sc["coupon_day_count"])
        cp = ql.OvernightIndexedCoupon(
            pay,
            notional,
            start,
            end,
            sofr,
            1.0,
            spread,
            ql.Date(),
            ql.Date(),
            coupon_dc,
            False,
            ql.RateAveraging.Compound,
            sc["lookback_days"],
            sc["lockout_days"],
            sc["apply_observation_shift"],
        )
        ind = independent_overnight(
            cal,
            crv,
            eval_date,
            start,
            end,
            pay,
            notional,
            spread,
            coupon_dc,
            sc["lookback_days"],
            sc["lockout_days"],
            sc["apply_observation_shift"],
            fix_map,
        )
        if sc["name"] == "LOOKBACK_5B_OBS_SHIFT_DIFF_DAYS":
            assert ind["accrual_days"] != ind["obs_days"], (
                f"expected accrual_days != obs_days for observation shift, got {ind['accrual_days']} vs {ind['obs_days']}"
            )
        ql_rate = cp.rate()
        ql_amount = cp.amount()
        ql_df_pay = crv.discount(pay)
        ql_pv = ql_amount * ql_df_pay
        ql_accrual_days = cp.accrualDays()
        ql_tau = cp.accrualPeriod()
        ql_tau_c = sum(cp.dt())
        expected_accrual_days = coupon_dc.dayCount(start, end)
        assert ql_accrual_days == expected_accrual_days, (
            f"{sc['name']}: QuantLib accrualDays {ql_accrual_days} != {expected_accrual_days}"
        )
        assert abs(ql_tau - ind["tau"]) <= OVERNIGHT_TOLERANCE, (
            f"{sc['name']}: QuantLib accrualPeriod {ql_tau} != {ind['tau']}"
        )
        assert abs(ql_tau_c - ind["tau_c"]) <= OVERNIGHT_TOLERANCE, (
            f"{sc['name']}: QuantLib sum(dt) {ql_tau_c} != {ind['tau_c']}"
        )
        rate_err = abs(ql_rate - ind["rate"])
        pv_rel_err = abs(ql_pv - ind["pv"]) / notional
        worst = max(rate_err, pv_rel_err)
        if worst > OVERNIGHT_TOLERANCE:
            sys.exit(
                f"OVERNIGHT_CHECK: {sc['name']}: ql_rate={ql_rate:.15f} ind_rate={ind['rate']:.15f} "
                f"ql_pv={ql_pv:.10f} ind_pv={ind['pv']:.10f} worst={worst:.2e} > {OVERNIGHT_TOLERANCE:.0e}"
            )
        # rate, amount, discount_factor_pay, accrual_days, tau, and tau_c come directly from QuantLib;
        # payment_date uses Calendar.advance; pv is amount * discount_factor_pay; obs_days and compound_factor
        # are derived by snap.py's independent daily-compounding cross-check.
        payload = dict(
            payment_date=pay.ISO(),
            rate=ql_rate,
            amount=ql_amount,
            discount_factor_pay=ql_df_pay,
            pv=ql_pv,
            accrual_days=ql_accrual_days,
            obs_days=ind["obs_days"],
            tau=ql_tau,
            tau_c=ql_tau_c,
            compound_factor=ind["compound_factor"],
        )
        answers.append((sc["name"], payload, worst))
    return [("overnight_compounded_coupons", "overnight", case_obj, answers)]


# ---------------------------------------------------------------------------------------------------------------
# Generation, I/O, and drift comparison
# ---------------------------------------------------------------------------------------------------------------
def build_all():
    ql.IborCoupon.createIndexedCoupons()  # a term coupon's forward is over the index's own dates
    all_cases = []
    for name, build, scenarios, curves, source in MULTICURVE_CASES:
        scen = scenarios()
        _, T, _ = build(scen[0][1], True)
        case_obj = dict(
            kind="multicurve",
            case=name,
            source=source,
            curves=curves,
            unknowns=T.unknowns,
            instruments=len(T.k0),
            knot_times=T.times,
            k0=T.k0,
            k1=T.k1,
            terms=[[i, c0, c1, [[j, w] for j, w in ws]] for i, c0, c1, ws in T.rows],
            scenarios=[dict(name=s, quotes=q) for s, q in scen],
        )
        answers = []
        for s, q in scen:
            x, _, _ = build(q, False)
            worst = max(abs(v) for v in T.residuals(q, x))
            if worst > EQUATION_TOLERANCE:
                sys.exit(f"EQUATIONS: {name} {s}: {worst:.2e} at QuantLib's knots, over {EQUATION_TOLERANCE:.0e}")
            answers.append((s, dict(x=x), worst))
        all_cases.append((name, "multicurve", case_obj, answers))
    all_cases.extend(schedule_cases())
    all_cases.extend(overnight_cases())
    return all_cases


def max_diff(a, b):
    if type(a) is bool or type(b) is bool:
        return 0.0 if a == b else float("inf")
    if isinstance(a, (int, float)) and isinstance(b, (int, float)):
        fa, fb = float(a), float(b)
        return abs(fa - fb) / max(1.0, abs(fa), abs(fb))
    if isinstance(a, str) and isinstance(b, str):
        return 0.0 if a == b else float("inf")
    if isinstance(a, list) and isinstance(b, list):
        if len(a) != len(b):
            return float("inf")
        return max((max_diff(u, v) for u, v in zip(a, b)), default=0.0)
    if isinstance(a, dict) and isinstance(b, dict):
        if set(a.keys()) != set(b.keys()):
            return float("inf")
        return max((max_diff(a[k], b[k]) for k in a), default=0.0)
    return 0.0 if a == b else float("inf")


def load_answers(path):
    out = {}
    if not os.path.exists(path):
        return out
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                a = json.loads(line)
                out[(a["case"], a["scenario"])] = a
    return out


def load_ledger(path):
    out = {}
    if not os.path.exists(path):
        return out
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#") or line.startswith("case\t"):
                continue
            parts = line.split("\t")
            out[(parts[0], parts[1])] = dict(
                kind=parts[2],
                quantlib=parts[3],
                verdict=parts[4],
                tol=parts[5],
                eq_residual=parts[6],
                digest=parts[7],
            )
    return out


def write_ledger(path, pins_map, rows):
    pin_desc = ";".join(f"{k}={v}" for k, v in sorted(pins_map.items()))
    lines = [
        "# THE QUANTLIB ORACLE'S LEDGER (tools/quantlib-oracle/README.md): one row per case and scenario with the",
        "# verdict the parity test must reach against QuantLib's committed answers (answers.jsonl.gz). Written by",
        "# snap.sh --write; never edited by hand.",
        f"# snapped under pins.env: {pin_desc}",
        "case\tscenario\tkind\tquantlib\tverdict\ttol\teq_residual\tdigest",
    ]
    for r in rows:
        lines.append(
            f"{r['case']}\t{r['scenario']}\t{r['kind']}\t{r['quantlib']}\tPASS\t{r['tol']:.0e}\t"
            f"{r['eq_residual']:.1e}\t{r['digest']}"
        )
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def tol_for_kind(kind):
    if kind == "multicurve":
        return ACCURACY
    if kind == "overnight":
        return OVERNIGHT_TOLERANCE
    return 0.0


def main(here, mode):
    p = pins(here)
    with open(os.path.abspath(__file__), "rb") as f:
        snap_digest = sha256_bytes(f.read())
    answers_path = os.path.join(here, "answers.jsonl.gz")
    ledger_path = os.path.join(here, "ledger.tsv")
    all_cases = build_all()

    if mode == "write":
        os.makedirs(os.path.join(here, "cases"), exist_ok=True)
        answers = []
        ledger_rows = []
        for name, kind, case_obj, scen_answers in all_cases:
            text = json.dumps(case_obj, sort_keys=True, separators=(",", ":"))
            case_digest = sha256_bytes(text.encode())
            with open(os.path.join(here, "cases", name + ".json"), "w", encoding="utf-8") as cf:
                cf.write(text + "\n")
            for s, payload, worst in scen_answers:
                row = dict(
                    kind=kind,
                    case=name,
                    scenario=s,
                    case_sha256=case_digest,
                    snap_sha256=snap_digest,
                    quantlib=p["QUANTLIB_VERSION"],
                    python=p["PYTHON_MINOR"],
                    **payload,
                )
                answers.append(row)
                ledger_rows.append(
                    dict(
                        case=name,
                        scenario=s,
                        kind=kind,
                        quantlib=p["QUANTLIB_VERSION"],
                        tol=tol_for_kind(kind),
                        eq_residual=worst,
                        digest=json_digest(payload),
                    )
                )
                print(f"WROTE {kind:10s} {name} {s}: check={worst:.1e}")
        with gzip.GzipFile(answers_path, "wb", mtime=0) as f:
            for a in answers:
                f.write((json.dumps(a, sort_keys=True, separators=(",", ":")) + "\n").encode())
        write_ledger(ledger_path, p, ledger_rows)
        print(f"WROTE {len(answers)} answers and ledger rows (snap_sha256={snap_digest[:12]})")
        return

    # --check mode
    committed_answers = load_answers(answers_path)
    committed_ledger = load_ledger(ledger_path)
    issues = []
    seen = set()
    for name, kind, case_obj, scen_answers in all_cases:
        text = json.dumps(case_obj, sort_keys=True, separators=(",", ":"))
        case_digest = sha256_bytes(text.encode())
        case_path = os.path.join(here, "cases", name + ".json")
        if not os.path.exists(case_path):
            issues.append(f"STALE: {name}: missing {case_path}")
        else:
            with open(case_path, encoding="utf-8") as cf:
                disk_digest = sha256_bytes(cf.read().strip().encode())
            if disk_digest != case_digest:
                issues.append(f"STALE: {name}: cases/{name}.json differs from rebuilt case")
        for s, payload, worst in scen_answers:
            seen.add((name, s))
            a = committed_answers.get((name, s))
            if a is None:
                issues.append(f"UNSNAPPED: {name} {s}: missing from answers.jsonl.gz")
                continue
            if a.get("quantlib") != p["QUANTLIB_VERSION"] or a.get("python") != p["PYTHON_MINOR"]:
                issues.append(
                    f"VERSION: {name} {s}: answer has QuantLib {a.get('quantlib')}/Python {a.get('python')}, "
                    f"pins.env has {p['QUANTLIB_VERSION']}/{p['PYTHON_MINOR']}"
                )
            if a.get("case_sha256") != case_digest:
                issues.append(f"STALE: {name} {s}: case_sha256 mismatch")
            if a.get("snap_sha256") != snap_digest:
                issues.append(
                    f"STALE: {name} {s}: snap_sha256 mismatch (answer={a.get('snap_sha256')}, current={snap_digest})"
                )
            if a.get("kind") != kind:
                issues.append(f"DRIFT: {name} {s}: kind mismatch ({a.get('kind')} != {kind})")
            meta_keys = {"kind", "case", "scenario", "case_sha256", "snap_sha256", "quantlib", "python"}
            committed_payload = {k: v for k, v in a.items() if k not in meta_keys}
            diff = max_diff(payload, committed_payload)
            if diff > DRIFT_TOLERANCE:
                issues.append(f"DRIFT: {name} {s}: max diff = {diff:.2e} over {DRIFT_TOLERANCE:.0e}")
            led = committed_ledger.get((name, s))
            if led is None:
                issues.append(f"UNSNAPPED: {name} {s}: missing from ledger.tsv")
            elif led["digest"] != json_digest(committed_payload):
                issues.append(f"DRIFT: {name} {s}: ledger.tsv digest mismatch")
            elif led["kind"] != kind:
                issues.append(f"DRIFT: {name} {s}: ledger.tsv kind {led['kind']} != {kind}")
            elif led["quantlib"] != p["QUANTLIB_VERSION"]:
                issues.append(f"VERSION: {name} {s}: ledger.tsv QuantLib {led['quantlib']} != {p['QUANTLIB_VERSION']}")
            print(f"CHECK {kind:10s} {name} {s}: diff={diff:.1e}, check={worst:.1e}")
    for key in sorted(set(committed_answers.keys()) - seen):
        issues.append(f"GONE: {key[0]} {key[1]}: present in answers.jsonl.gz but not in snap.py")
    for key in sorted(set(committed_ledger.keys()) - seen):
        issues.append(f"GONE: {key[0]} {key[1]}: present in ledger.tsv but not in snap.py")
    if issues:
        for msg in issues:
            print(msg, file=sys.stderr)
        sys.exit(1)
    print(f"CHECK OK: {len(seen)} scenarios match QuantLib {p['QUANTLIB_VERSION']} (snap_sha256={snap_digest[:12]})")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Snap or check the QuantLib oracle.")
    parser.add_argument("here", nargs="?", default=os.path.dirname(os.path.abspath(__file__)))
    grp = parser.add_mutually_exclusive_group(required=True)
    grp.add_argument("--write", action="store_true", help="Write cases, answers.jsonl.gz, and ledger.tsv.")
    grp.add_argument("--check", action="store_true", help="Re-run QuantLib and report VERSION/UNSNAPPED/STALE/DRIFT/GONE.")
    args = parser.parse_args()
    main(os.path.abspath(args.here), "write" if args.write else "check")
