"""THE QUANTLIB ORACLE'S SNAP: curve sets that form a dependency cycle, answered by QuantLib's own ql.MultiCurve.

Each case is a set of curves no sequential bootstrap can build, because each curve's instruments read another curve
of the set. QuantLib solves the set together (ql/termstructures/multicurve.hpp). This script builds each case with
QuantLib's rate helpers, snaps the knots QuantLib finds for every quote scenario, and writes the case as data a
database can price with no QuantLib:

    for each instrument i:   sum over its terms of (c0 + c1 * quote_i) * exp(sum_j w_j * x_j)  +  k0_i + k1_i * quote_i  =  0

where x_j = -ln(discount factor at knot j) and x_0 = 0 is the reference date. A discount factor between two knots is
log-linear, so -ln of it is a weighted sum of the two knots; a forward rate is a ratio of two discount factors, so a
coupon is one exponential of at most six knots. The script refuses a case whose equations are not zero at QuantLib's
knots (EQUATION_TOLERANCE): the data is checked against QuantLib before it is written.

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

EQUATION_TOLERANCE = 1e-11   # |equation| at QuantLib's knots, on unit notional
ACCURACY = 1e-12             # QuantLib's bootstrap accuracy
DRIFT_TOLERANCE = 1e-14      # |QuantLib's x - committed x| in --check


def pins(here):
    out = {}
    for line in open(os.path.join(here, "pins.env")):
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


class Terms:
    """The equations of one case, gathered instrument by instrument."""

    def __init__(self, today, day_count, knot_times):
        self.today, self.dc = today, day_count
        self.times = knot_times                      # per curve: [0, t_1, ...]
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
        if not weights:                              # exp(0): a constant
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


# ---------------------------------------------------------------------------------------------------------------
# Case 1: QuantLib's own unit test, test-suite/piecewiseyieldcurve.cpp testMultiCurveTwoPiecewiseYieldCurves.
# EURIBOR 3M from FRAs then 3M-against-6M basis swaps; EURIBOR 6M from basis swaps then swaps. A fixed discount curve.
# ---------------------------------------------------------------------------------------------------------------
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
        hs3.append(ql.FraRateHelper(Q(q), i, i + 3, e3.fixingDays(), e3.fixingCalendar(), e3.businessDayConvention(),
                                    e3.endOfMonth(), e3.dayCounter(), ql.Pillar.LastRelevantDate))
        inst.append(("FRA", i))
    for i in range(2, 11):
        hs3.append(ql.IborIborBasisSwapRateHelper(Q(next(it)), ql.Period(i, ql.Years), e3.fixingDays(),
                   e3.fixingCalendar(), e3.businessDayConvention(), e3.endOfMonth(), e3, e6, disc, True))
        inst.append(("BASIS", 12 * i))
    for i in range(1, 4):
        hs6.append(ql.IborIborBasisSwapRateHelper(Q(next(it)), ql.Period(6 * i, ql.Months), e3.fixingDays(),
                   e3.fixingCalendar(), e3.businessDayConvention(), e3.endOfMonth(), e3, e6, disc, False))
        inst.append(("BASIS", 6 * i))
    for i in range(2, 11):
        hs6.append(ql.SwapRateHelper(Q(next(it)), ql.Period(i, ql.Years), e6.fixingCalendar(), ql.Annual, ql.Following,
                   ql.Thirty360(ql.Thirty360.BondBasis), e6, ql.QuoteHandle(), ql.Period(0, ql.Days), disc))
        inst.append(("SWAP", 12 * i))
    c3 = ql.GlobalPiecewiseLogLinearDiscount(today, hs3, dc, ql.GlobalBootstrap(ACCURACY))
    c6 = ql.GlobalPiecewiseLogLinearDiscount(today, hs6, dc, ql.GlobalBootstrap(ACCURACY))
    mc = ql.MultiCurve(ACCURACY)
    keep = (mc, mc.addBootstrappedCurve(h3, c3), mc.addBootstrappedCurve(h6, c6))
    x = knots_of([c3, c6])
    if not want_terms:
        return x, None, keep
    T = Terms(today, dc, [[dc.yearFraction(today, d) for d, _ in c.nodes()] for c in (c3, c6)])

    def forward(curve, idx, fixing):                 # (D(value)/D(maturity) - 1)/tau, the index's own dates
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
        s = ql.MakeSchedule(spot, mat, ql.Period(tenor, ql.Months), calendar=idx.fixingCalendar(),
                            convention=idx.businessDayConvention(), endOfMonth=idx.endOfMonth(), forwards=True)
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
            sw = ql.MakeVanillaSwap(ql.Period(m, ql.Months), e6, 0.0, ql.Period(0, ql.Days),
                                    settlementDays=e6.fixingDays(),
                                    fixedLegDayCount=ql.Thirty360(ql.Thirty360.BondBasis),
                                    fixedLegTenor=ql.Period(1, ql.Years), fixedLegConvention=ql.Following,
                                    fixedLegTerminationDateConvention=ql.Following)
            float_leg(i, 1, e6, sw.floatingLeg(), +1.0, False)
            for cf in sw.fixedLeg():
                cp = ql.as_coupon(cf)
                T.term(i, 0.0, -cp.accrualPeriod() * disc.discount(cp.date()), {})
    return x, T, keep


def tenor_basis_scenarios():
    flat = [0.03] * 9 + [0.002] * 9 + [0.002] * 3 + [0.03] * 9          # QuantLib's test
    steep = ([0.021 + 0.0008 * i for i in range(9)] + [0.0012 + 0.0001 * i for i in range(9)]
             + [0.0009, 0.0010, 0.0011] + [0.026 + 0.0011 * i for i in range(9)])
    inverted = ([0.041 - 0.0009 * i for i in range(9)] + [0.0005] * 9 + [0.0004, 0.0005, 0.0005]
                + [0.036 - 0.0006 * i for i in range(9)])
    return [("QUANTLIB_TEST", flat), ("STEEP_WIDE_BASIS", steep), ("INVERTED_TIGHT_BASIS", inverted)]


# ---------------------------------------------------------------------------------------------------------------
# Case 2: EUR swaps collateralised in USD. The EUR discount curve under USD collateral comes from ESTR-against-SOFR
# cross-currency basis swaps, whose EUR leg is projected on the ESTR curve; the ESTR curve comes from ESTR OIS, which
# a USD-collateralised book discounts on that same EUR discount curve. Neither can be built first. USD is given.
# Built from QuantLib's ConstNotionalCrossCurrencyBasisSwapRateHelper and OISRateHelper inside ql.MultiCurve; QuantLib
# has no unit test of this cycle (its cross-currency tests give the index curves).
# ---------------------------------------------------------------------------------------------------------------
XCCY_TENORS = [6, 12, 24, 36, 48, 60, 84, 120]      # months: the EUR discount curve's basis swaps
OIS_TENORS = [3, 6, 12, 24, 36, 48, 60, 84, 120]    # months: the ESTR curve's swaps


def xccy_usd_csa(quotes, want_terms):
    cal = ql.JointCalendar(ql.TARGET(), ql.UnitedStates(ql.UnitedStates.SOFR))
    today = cal.adjust(ql.Date(23, 10, 2025))
    ql.Settings.instance().evaluationDate = today
    dc = ql.Actual360()
    usd = ql.YieldTermStructureHandle(ql.FlatForward(today, 0.040, ql.Actual360()))
    sofr = ql.Sofr(usd)
    Q = lambda v: ql.QuoteHandle(ql.SimpleQuote(v))
    qd, qe = quotes[:len(XCCY_TENORS)], quotes[len(XCCY_TENORS):]
    # The two curves by turns, each an ordinary QuantLib bootstrap given the other, with new helpers every turn,
    # until neither moves (README.md, "Why not ql.MultiCurve for this case").
    cd = ql.FlatForward(today, 0.02, dc)
    last, turns = None, 0
    while True:
        turns += 1
        hd = ql.YieldTermStructureHandle(cd)
        ce = ql.PiecewiseLogLinearDiscount(today, [ql.OISRateHelper(2, ql.Period(m, ql.Months), Q(q), ql.Estr(), hd)
                                                   for m, q in zip(OIS_TENORS, qe)], dc,
                                           ql.IterativeBootstrap(ACCURACY * 1e-3))
        he = ql.YieldTermStructureHandle(ce)
        cd = ql.PiecewiseLogLinearDiscount(today, [ql.ConstNotionalCrossCurrencyBasisSwapRateHelper(
            Q(q), ql.Period(m, ql.Months), 2, cal, ql.ModifiedFollowing, False, ql.Estr(he), sofr, usd, False, True,
            ql.Quarterly) for m, q in zip(XCCY_TENORS, qd)], dc, ql.IterativeBootstrap(ACCURACY * 1e-3))
        x = knots_of([cd, ce])
        if last is not None and max(abs(a - b) for a, b in zip(x, last)) < 1e-15:
            break
        if turns > 100:
            sys.exit("TURNS: the two curves did not settle in 100 turns")
        last = x
    estr = ql.Estr(he)
    keep = (cd, ce, hd, he, turns)
    x = knots_of([cd, ce])
    if not want_terms:
        return x, None, keep
    T = Terms(today, dc, [[dc.yearFraction(today, d) for d, _ in c.nodes()] for c in (cd, ce)])
    D, E = 0, 1                                      # curve numbers: EUR discount under USD collateral, ESTR
    spot = cal.advance(today, 2, ql.Days, ql.ModifiedFollowing)

    def overnight(i, leg, sign, spread):
        """A compounded overnight leg on unit notional: each coupon is (D_E(start)/D_E(end) - 1 + spread*tau) * D_D(pay)."""
        for cf in leg:
            cp = ql.as_floating_rate_coupon(cf)
            pay = T.x(D, cp.date(), -1.0)
            T.term(i, sign, 0.0, T.add(T.x(E, cp.accrualEndDate()), T.x(E, cp.accrualStartDate(), -1.0), pay))
            T.term(i, -sign, sign * cp.accrualPeriod() if spread else 0.0, pay)

    for m in XCCY_TENORS:                            # EUR leg with the basis = USD leg, both with notional exchanges
        i = T.begin()
        s = ql.MakeSchedule(spot, spot + ql.Period(m, ql.Months), ql.Period(3, ql.Months), calendar=cal,
                            convention=ql.ModifiedFollowing, endOfMonth=False, backwards=True)
        overnight(i, ql.OvernightLeg([1.0], s, estr), +1.0, True)
        T.term(i, -1.0, 0.0, T.x(D, s[0], -1.0))
        T.term(i, +1.0, 0.0, T.x(D, s[len(s) - 1], -1.0))
        usd_leg = ql.CashFlows.npv(ql.OvernightLeg([1.0], s, sofr), usd, True, today, today)
        T.term(i, -(usd_leg - usd.discount(s[0]) + usd.discount(s[len(s) - 1])), 0.0, {})
    for m in OIS_TENORS:                             # ESTR OIS discounted on the EUR curve under USD collateral
        i = T.begin()
        sw = ql.MakeOIS(ql.Period(m, ql.Months), estr, 0.0, ql.Period(0, ql.Days), settlementDays=2,
                        discountingTermStructure=hd)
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


CASES = [
    ("multicurve_tenor_basis", tenor_basis, tenor_basis_scenarios, ["EUR_3M", "EUR_6M"],
     "QuantLib test-suite/piecewiseyieldcurve.cpp, testMultiCurveTwoPiecewiseYieldCurves"),
    ("multicurve_xccy_usd_csa", xccy_usd_csa, xccy_scenarios, ["EUR_DISC_USD_CSA", "EUR_ESTR"],
     "ESTR OIS collateralised in USD with ESTR-against-SOFR basis swaps; QuantLib's helpers in ql.MultiCurve"),
]


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def x_digest(x):
    return sha256_bytes(json.dumps(x, separators=(",", ":")).encode())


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
            out[(parts[0], parts[1])] = {
                "quantlib": parts[2],
                "verdict": parts[3],
                "tol": parts[4],
                "eq_residual": parts[5],
                "digest": parts[6],
            }
    return out


def write_ledger(path, pins_map, rows):
    pin_desc = ";".join(f"{k}={v}" for k, v in sorted(pins_map.items()))
    lines = [
        "# THE QUANTLIB ORACLE'S LEDGER (tools/quantlib-oracle/README.md): one row per case and scenario with the",
        "# verdict the parity test must reach against QuantLib's committed answers (answers.jsonl.gz). Written by",
        "# snap.sh --write; never edited by hand.",
        f"# snapped under pins.env: {pin_desc}",
        "case\tscenario\tquantlib\tverdict\ttol\teq_residual\tdigest",
    ]
    for r in rows:
        lines.append(
            f"{r['case']}\t{r['scenario']}\t{r['quantlib']}\tPASS\t{ACCURACY:.0e}\t{r['eq_residual']:.1e}\t{r['digest']}"
        )
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def main(here, mode):
    p = pins(here)
    snap_digest = sha256_bytes(open(os.path.abspath(__file__), "rb").read())
    ql.IborCoupon.createIndexedCoupons()             # a term coupon's forward is over the index's own dates
    answers_path = os.path.join(here, "answers.jsonl.gz")
    ledger_path = os.path.join(here, "ledger.tsv")
    if mode == "write":
        os.makedirs(os.path.join(here, "cases"), exist_ok=True)
        answers = []
        ledger_rows = []
        for name, build, scenarios, curves, source in CASES:
            scen = scenarios()
            x0, T, _ = build(scen[0][1], True)
            case = dict(case=name, source=source, curves=curves, unknowns=T.unknowns, instruments=len(T.k0),
                        knot_times=T.times, k0=T.k0, k1=T.k1,
                        terms=[[i, c0, c1, [[j, w] for j, w in ws]] for i, c0, c1, ws in T.rows],
                        scenarios=[dict(name=s, quotes=q) for s, q in scen])
            text = json.dumps(case, sort_keys=True, separators=(",", ":"))
            digest = sha256_bytes(text.encode())
            with open(os.path.join(here, "cases", name + ".json"), "w", encoding="utf-8") as cf:
                cf.write(text + "\n")
            for s, q in scen:
                x, _, _ = build(q, False)
                worst = max(abs(v) for v in T.residuals(q, x))
                if worst > EQUATION_TOLERANCE:
                    sys.exit(f"EQUATIONS: {name} {s}: {worst:.2e} at QuantLib's knots, over {EQUATION_TOLERANCE:.0e}")
                answers.append(dict(case=name, scenario=s, case_sha256=digest, snap_sha256=snap_digest,
                                    quantlib=p["QUANTLIB_VERSION"], python=p["PYTHON_MINOR"], x=x))
                ledger_rows.append(dict(case=name, scenario=s, quantlib=p["QUANTLIB_VERSION"],
                                        eq_residual=worst, digest=x_digest(x)))
                print(f"{name} {s}: {T.unknowns} knots, {len(T.rows)} terms, "
                      f"up to {max(len(w) for *_, w in T.rows)} knots a term, equations at QuantLib's knots {worst:.1e}")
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
    checked = 0
    for name, build, scenarios, curves, source in CASES:
        scen = scenarios()
        _, T, _ = build(scen[0][1], True)
        case = dict(case=name, source=source, curves=curves, unknowns=T.unknowns, instruments=len(T.k0),
                    knot_times=T.times, k0=T.k0, k1=T.k1,
                    terms=[[i, c0, c1, [[j, w] for j, w in ws]] for i, c0, c1, ws in T.rows],
                    scenarios=[dict(name=s, quotes=q) for s, q in scen])
        text = json.dumps(case, sort_keys=True, separators=(",", ":"))
        digest = sha256_bytes(text.encode())
        case_path = os.path.join(here, "cases", name + ".json")
        if not os.path.exists(case_path):
            issues.append(f"STALE: {name}: missing {case_path}")
        else:
            disk_digest = sha256_bytes(open(case_path, "r", encoding="utf-8").read().strip().encode())
            if disk_digest != digest:
                issues.append(f"STALE: {name}: cases/{name}.json differs from rebuilt case")
        for s, q in scen:
            checked += 1
            x, _, _ = build(q, False)
            worst_eq = max(abs(v) for v in T.residuals(q, x))
            if worst_eq > EQUATION_TOLERANCE:
                issues.append(f"DRIFT: {name} {s}: equations {worst_eq:.2e} over {EQUATION_TOLERANCE:.0e}")
            a = committed_answers.get((name, s))
            if a is None:
                issues.append(f"UNSNAPPED: {name} {s}: missing from answers.jsonl.gz")
                continue
            if a.get("quantlib") != p["QUANTLIB_VERSION"] or a.get("python") != p["PYTHON_MINOR"]:
                issues.append(f"VERSION: {name} {s}: answer has QuantLib {a.get('quantlib')}/Python {a.get('python')}, "
                              f"pins.env has {p['QUANTLIB_VERSION']}/{p['PYTHON_MINOR']}")
            if a.get("case_sha256") != digest:
                issues.append(f"STALE: {name} {s}: case_sha256 mismatch")
            if a.get("snap_sha256") != snap_digest:
                issues.append(f"STALE: {name} {s}: snap_sha256 mismatch (answer={a.get('snap_sha256')}, current={snap_digest})")
            diff = max(abs(u - v) for u, v in zip(x, a["x"])) if len(x) == len(a["x"]) else float("inf")
            if diff > DRIFT_TOLERANCE:
                issues.append(f"DRIFT: {name} {s}: max|x - committed| = {diff:.2e} over {DRIFT_TOLERANCE:.0e}")
            led = committed_ledger.get((name, s))
            if led is None:
                issues.append(f"UNSNAPPED: {name} {s}: missing from ledger.tsv")
            elif led["digest"] != x_digest(a["x"]):
                issues.append(f"DRIFT: {name} {s}: ledger.tsv digest mismatch")
            elif led["quantlib"] != p["QUANTLIB_VERSION"]:
                issues.append(f"VERSION: {name} {s}: ledger.tsv QuantLib {led['quantlib']} != {p['QUANTLIB_VERSION']}")
            print(f"CHECK {name} {s}: max|x - committed|={diff:.1e}, equations={worst_eq:.1e}")
    if issues:
        for msg in issues:
            print(msg, file=sys.stderr)
        sys.exit(1)
    print(f"CHECK OK: {checked} scenarios match QuantLib {p['QUANTLIB_VERSION']} (snap_sha256={snap_digest[:12]})")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Snap or check the QuantLib multi-curve oracle.")
    parser.add_argument("here", nargs="?", default=os.path.dirname(os.path.abspath(__file__)))
    grp = parser.add_mutually_exclusive_group(required=True)
    grp.add_argument("--write", action="store_true", help="Write cases, answers.jsonl.gz, and ledger.tsv.")
    grp.add_argument("--check", action="store_true", help="Re-run QuantLib and report VERSION/UNSNAPPED/STALE/DRIFT.")
    args = parser.parse_args()
    main(os.path.abspath(args.here), "write" if args.write else "check")
