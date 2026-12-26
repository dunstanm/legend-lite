# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""What QuantLib says of the curves in fit.csv, which PricingFitTest holds the library's fit to: each fitted curve's zero rate
at each of its points (quantlib-fit.csv), and what each gains for a move of each quote (quantlib-fit-deltas.csv).

It reads the rows the fit reads (fit.csv, and book.csv's calendars, indices and markets), and nothing else.  Where a point
sits is its node's recipe, worked here on QuantLib's calendar and given to QuantLib as each helper's pillar.  The
contracts (its rate helpers), the bootstrap and the curve (linear in zero rates) are QuantLib's; it shares no method with
the library's solver.  Beside each point is the day QuantLib would put it left to itself (its helper's last relevant date).

usage: quantlib-fit.py --write | --check        (needs QuantLib 1.44.1, and nothing else)
"""
import csv
import pathlib
import sys
from functools import lru_cache

import QuantLib as ql

HERE = pathlib.Path(__file__).parent
MOVE = {"UNADJUSTED": ql.Unadjusted, "FOLLOWING": ql.Following, "MODIFIED_FOLLOWING": ql.ModifiedFollowing,
        "PRECEDING": ql.Preceding, "MODIFIED_PRECEDING": ql.ModifiedPreceding}
COUNT = {"ACT_360": ql.Actual360(), "ACT_365F": ql.Actual365Fixed()}
WEEK = {"MON": ql.Monday, "TUE": ql.Tuesday, "WED": ql.Wednesday, "THU": ql.Thursday, "FRI": ql.Friday,
        "SAT": ql.Saturday, "SUN": ql.Sunday}
EVERY = {12: ql.Annual, 6: ql.Semiannual, 3: ql.Quarterly, 1: ql.Monthly}
# a quote is moved by this much, up and down, to find what a point gains for it
BUMP = 1e-5


def tables(*files):
    """Test databases' rows: a schema, a table's name, its columns and its rows, up to a line that is a dash."""
    out = {}
    for f in files:
        for block in (HERE / f).read_text().split("\n-\n"):
            lines = block.strip("\n").split("\n")
            if len(lines) > 2:
                out.setdefault(lines[1], []).extend({k: v or None for k, v in r.items()} for r in csv.DictReader(lines[2:]))
    return out


T = tables("book.csv", "fit.csv")


def rows(table, **key):
    return [r for r in T.get(table, []) if all(r[k] == v for k, v in key.items())]


def one(table, **key):
    found = rows(table, **key)
    if len(found) != 1:
        raise ValueError("%d rows of %s for %s" % (len(found), table, key))
    return found[0]


@lru_cache(None)
def day(text):
    y, m, d = map(int, text.split("-"))
    return ql.Date(d, m, y)


@lru_cache(None)
def calendar(name):
    joined = [calendar(j["JOINED_CALENDAR_ID"]) for j in rows("PR_JOINT_CALENDAR", CALENDAR_ID=name)]
    if joined:
        return ql.JointCalendar(joined[0], joined[1], ql.JoinHolidays)
    c = ql.BespokeCalendar(name)
    for d in one("CC_CALENDAR", CALENDAR_ID=name)["WEEKEND_DAYS"].split(","):
        c.addWeekend(WEEK[d])
    for h in rows("CC_HOLIDAY", CALENDAR_ID=name):
        c.addHoliday(day(h["HOLIDAY_DATE"]))
    return c


def index(name, projects):
    i = one("MD_RATE_INDEX", RATE_INDEX=name)
    ccy, cal, count = getattr(ql, i["CCY"] + "Currency")(), calendar(i["FIXING_CALENDAR_ID"]), COUNT[i["DAY_COUNT"]]
    if i["INDEX_KIND"] == "OVERNIGHT":
        return ql.OvernightIndex(name, 0, ccy, cal, count, projects)
    return ql.IborIndex(name, ql.Period(int(i["TENOR_LENGTH"]), ql.Months), int(i["FIXING_OFFSET_DAYS"]), ccy, cal,
                        MOVE[i["BUSINESS_DAY_CONVENTION"]], i["IS_END_OF_MONTH"] == "1", count, projects)


def knot(node, today):
    """Where a node's point sits on a day, by its recipe: MD_CURVE_NODE.KNOT_RULE."""
    if node["KNOT_RULE"] == "DATE":
        return day(node["KNOT_DATE"])
    cal, move = calendar(node["KNOT_CALENDAR_ID"]), MOVE[node["KNOT_CONVENTION"]]
    spot = cal.advance(today, int(node["KNOT_SPOT_LAG_DAYS"]), ql.Days)
    months, lag = int(node["KNOT_TENOR_MONTHS"]), int(node["KNOT_LAG_DAYS"])
    if node["KNOT_RULE"] == "TENOR":
        at = cal.adjust(spot + ql.Period(months, ql.Months), move)
    elif node["KNOT_RULE"] == "RATE_END":
        starts = cal.adjust(spot + ql.Period(months - int(node["KNOT_PERIOD_MONTHS"]), ql.Months), move)
        # the index's own period: from its month's last open day, to that month's
        to_end = node["KNOT_END_OF_MONTH"] == "1" and cal.isEndOfMonth(starts)
        at = cal.advance(starts, int(node["KNOT_INDEX_MONTHS"]), ql.Months, move, to_end)
    else:
        raise ValueError("no rule %s" % node["KNOT_RULE"])
    return cal.advance(at, lag, ql.Days)


def reads(model, node):
    """The curves a node's quoted contract reads besides its own: the one it is discounted on, and each its rates are read from."""
    out = set()
    for x in rows("PR_QUOTE_FX_SWAP", QUOTE_ID=node["QUOTE_ID"]):
        for ccy in (x["UNDER_CCY"], x["OVER_CCY"]):
            out.add(one("MD_DISCOUNT_BINDING", MODEL_ID=model, CCY=ccy, CSA=node["CSA"])["DISCOUNT_CURVE_ID"])
    for p in rows("PR_QUOTE_RATE_PAYOUT", QUOTE_ID=node["QUOTE_ID"]):
        out.add(one("MD_DISCOUNT_BINDING", MODEL_ID=model, CCY=p["CCY"], CSA=node["CSA"])["DISCOUNT_CURVE_ID"])
        if p["RATE_INDEX"]:
            out.add(one("MD_INDEX_BINDING", MODEL_ID=model, CSA=node["CSA"], RATE_INDEX=p["RATE_INDEX"])["PROJ_CURVE_ID"])
    return out - {node["CURVE_ID"]}


def fx_helper(model, market, node, curves, moved, pillar):
    """An FX swap's points: the curve of the currency whose collateral it is not, from the other's and the spot rate.  A pair
    is written UNDER then OVER, its rate OVER/UNDER: QuantLib's base currency is UNDER."""
    quote = node["QUOTE_ID"]
    x = one("PR_QUOTE_FX_SWAP", QUOTE_ID=quote)
    bound = lambda ccy: one("MD_DISCOUNT_BINDING", MODEL_ID=model, CCY=ccy, CSA=node["CSA"])["DISCOUNT_CURVE_ID"]
    if x["QUOTED"] != "FORWARD_POINTS" or bound(x["UNDER_CCY"]) != node["CURVE_ID"]:
        raise ValueError("%s: only forward points, their point on the curve of the currency bought at spot" % quote)
    value = lambda q: float(one("MD_QUOTE", MARKET_ID=market, QUOTE_ID=q)["QUOTE_VALUE"]) + moved.get(q, 0.0)
    h = ql.FxSwapRateHelper(ql.QuoteHandle(ql.SimpleQuote(value(quote))), ql.QuoteHandle(ql.SimpleQuote(value(x["SPOT_QUOTE_ID"]))),
                            ql.Period(int(x["TENOR_MONTHS"]), ql.Months), int(x["SPOT_LAG_DAYS"]), calendar(x["CALENDAR_ID"]),
                            MOVE[x["BUSINESS_DAY_CONVENTION"]], False, False, curves[bound(x["OVER_CCY"])])
    # QuantLib puts this helper's point on the swap's far day, and takes no other: the node must say the same
    if pillar and h.pillarDate() != pillar:
        raise ValueError("%s: QuantLib puts its point on %s, the node on %s" % (quote, h.pillarDate().ISO(), pillar.ISO()))
    return h


def xccy_helper(model, market, node, curves, moved, pillar, payouts):
    """A cross-currency basis swap of constant notionals: a floating payout in each of two currencies, their notionals
    exchanged at the start and the end, the quote a spread on the one whose discount curve the point is on.  QuantLib sums
    the two legs as they are today; the library takes each from its start.  They agree while the collateral currency's leg
    is worth nothing: its rate read from the curve it is discounted on, and paid with no lag."""
    quote = node["QUOTE_ID"]
    quoted, other = next(p for p in payouts if p["QUOTED"]), next(p for p in payouts if not p["QUOTED"])
    bound = lambda p: one("MD_INDEX_BINDING", MODEL_ID=model, CSA=node["CSA"], RATE_INDEX=p["RATE_INDEX"])["PROJ_CURVE_ID"]
    discount = lambda p: one("MD_DISCOUNT_BINDING", MODEL_ID=model, CCY=p["CCY"], CSA=node["CSA"])["DISCOUNT_CURVE_ID"]
    same = lambda k: quoted[k] == other[k]
    if (quoted["QUOTED"] != "SPREAD" or discount(quoted) != node["CURVE_ID"] or discount(other) != bound(other) or float(other["SPREAD"] or 0) != 0
            or any(p["NOTIONAL_EXCHANGE"] != "1" or p["PAYMENT_LAG_DAYS"] != "0" for p in payouts)
            or not all(same(k) for k in ("TENOR_MONTHS", "SPOT_LAG_DAYS", "FREQUENCY_LENGTH", "CALENDAR_ID", "BUSINESS_DAY_CONVENTION"))):
        raise ValueError("%s: only a spread on the leg its point's curve discounts, against the collateral currency's rate flat, notionals exchanged" % quote)
    rate = ql.QuoteHandle(ql.SimpleQuote(float(one("MD_QUOTE", MARKET_ID=market, QUOTE_ID=quote)["QUOTE_VALUE"]) + moved.get(quote, 0.0)))
    h = ql.ConstNotionalCrossCurrencyBasisSwapRateHelper(
        rate, ql.Period(int(quoted["TENOR_MONTHS"]), ql.Months), int(quoted["SPOT_LAG_DAYS"]), calendar(quoted["CALENDAR_ID"]), MOVE[quoted["BUSINESS_DAY_CONVENTION"]], False,
        index(quoted["RATE_INDEX"], curves[bound(quoted)]), index(other["RATE_INDEX"], curves[bound(other)]), curves[discount(other)], False, True,
        EVERY[int(quoted["FREQUENCY_LENGTH"])], 0)
    if pillar and h.pillarDate() != pillar:
        raise ValueError("%s: QuantLib puts its point on %s, the node on %s" % (quote, h.pillarDate().ISO(), pillar.ISO()))
    return h


def helper(model, market, node, today, curves, moved, pillar):
    """The contract a node's quote is the rate of, as QuantLib's rate helper, its point where the node says (or, with no
    pillar given, where QuantLib would put it)."""
    quote = node["QUOTE_ID"]
    if rows("PR_QUOTE_FX_SWAP", QUOTE_ID=quote):
        return fx_helper(model, market, node, curves, moved, pillar)
    payouts = rows("PR_QUOTE_RATE_PAYOUT", QUOTE_ID=quote)
    quoted = [p for p in payouts if p["QUOTED"]]
    if len(payouts) != 2 or len(quoted) != 1:
        raise ValueError("%s: only a swap of two payouts, one of them quoted" % quote)
    if payouts[0]["CCY"] != payouts[1]["CCY"]:
        return xccy_helper(model, market, node, curves, moved, pillar, payouts)
    if any(p.get("NOTIONAL_EXCHANGE") == "1" for p in payouts):
        raise ValueError("%s: notionals are exchanged only between two currencies" % quote)
    quoted, other = quoted[0], next(p for p in payouts if not p["QUOTED"])
    rate = ql.QuoteHandle(ql.SimpleQuote(float(one("MD_QUOTE", MARKET_ID=market, QUOTE_ID=quote)["QUOTE_VALUE"]) + moved.get(quote, 0.0)))
    tenor, cal, move = ql.Period(int(quoted["TENOR_MONTHS"]), ql.Months), calendar(quoted["CALENDAR_ID"]), MOVE[quoted["BUSINESS_DAY_CONVENTION"]]
    bound = lambda p: one("MD_INDEX_BINDING", MODEL_ID=model, CSA=node["CSA"], RATE_INDEX=p["RATE_INDEX"])["PROJ_CURVE_ID"]
    discount = one("MD_DISCOUNT_BINDING", MODEL_ID=model, CCY=quoted["CCY"], CSA=node["CSA"])["DISCOUNT_CURVE_ID"]
    where = (ql.Pillar.CustomDate, pillar) if pillar else (ql.Pillar.LastRelevantDate, ql.Date())
    if quoted["QUOTED"] == "SPREAD":
        # a tenor basis swap: the quoted payout's index and the spread, against the other's; the point is on the quoted one's curve
        if bound(quoted) != node["CURVE_ID"] or float(other["SPREAD"] or 0) != 0 or any(p["PAYMENT_LAG_DAYS"] != "0" for p in payouts):
            raise ValueError("%s: only a spread on the index its point's curve projects, against an index flat" % quote)
        if any(int(p["FREQUENCY_LENGTH"]) != int(one("MD_RATE_INDEX", RATE_INDEX=p["RATE_INDEX"])["TENOR_LENGTH"]) for p in payouts):
            raise ValueError("%s: each leg is paid as often as its index runs" % quote)
        # QuantLib puts this helper's point where its last rate ends, and takes no other: the node must say the same
        h = ql.IborIborBasisSwapRateHelper(rate, tenor, int(quoted["SPOT_LAG_DAYS"]), cal, move, False,
                                           index(quoted["RATE_INDEX"], ql.YieldTermStructureHandle()), index(other["RATE_INDEX"], curves[bound(other)]),
                                           curves[discount], True, True, ql.DateGeneration.Forward)
        if pillar and h.pillarDate() != pillar:
            raise ValueError("%s: QuantLib puts its point on %s, the node on %s" % (quote, h.pillarDate().ISO(), pillar.ISO()))
        return h
    if quoted["QUOTED"] != "FIXED_RATE" or other["RATE_INDEX"] is None:
        raise ValueError("%s: only a swap quoted by its fixed rate, or by a spread" % quote)
    fixed, floating = quoted, other
    if bound(floating) != node["CURVE_ID"]:
        raise ValueError("%s: its point is not on the curve its rate is read from" % quote)
    projects = bound(floating)
    i = one("MD_RATE_INDEX", RATE_INDEX=floating["RATE_INDEX"])
    if i["INDEX_KIND"] == "OVERNIGHT":
        if discount != projects or (fixed["FREQUENCY_LENGTH"], fixed["DAY_COUNT"]) != (floating["FREQUENCY_LENGTH"], i["DAY_COUNT"]):
            raise ValueError("%s: an overnight swap whose legs are not alike, discounted on its own curve" % quote)
        return ql.OISRateHelper(int(fixed["SPOT_LAG_DAYS"]), tenor, rate, index(i["RATE_INDEX"], ql.YieldTermStructureHandle()),
                                paymentLag=int(fixed["PAYMENT_LAG_DAYS"]), paymentConvention=move,
                                paymentFrequency=EVERY[int(fixed["FREQUENCY_LENGTH"])], paymentCalendar=cal, rule=ql.DateGeneration.Forward, pillar=where[0], customPillarDate=where[1])
    return ql.SwapRateHelper(rate, tenor, cal, EVERY[int(fixed["FREQUENCY_LENGTH"])], move, COUNT[fixed["DAY_COUNT"]],
                             index(i["RATE_INDEX"], ql.YieldTermStructureHandle()), ql.QuoteHandle(), ql.Period(0, ql.Days),
                             curves[discount], int(fixed["SPOT_LAG_DAYS"]), *where, False, True)


def fitted(model, market, moved=()):
    """Each fitted curve's points: where the node says, where QuantLib would have put it, and the zero rate there."""
    today, act = day(one("MD_MARKET", MARKET_ID=market)["MARKET_DATE"]), ql.Actual365Fixed()
    ql.Settings.instance().evaluationDate = today
    nodes = rows("MD_CURVE_NODE", MODEL_ID=model, LAYER_ID="BASE")
    names = sorted({n["CURVE_ID"] for n in nodes})
    for name in names:
        kind = one("MD_CURVE", MODEL_ID=model, CURVE_ID=name)
        if (kind["KNOT_VALUE_KIND"], kind["INTERP_METHOD"]) != ("ZERO_RATE", "LINEAR_ZERO"):
            raise ValueError("%s: only a curve of zero rates, linear between them" % name)
    curves = {name: ql.RelinkableYieldTermStructureHandle() for name in names}
    out, left = [], list(names)
    while left:
        # a curve is fitted once every other curve its quotes read is
        name = next(n for n in left if not any(reads(model, x) & set(left) for x in nodes if x["CURVE_ID"] == n))
        left.remove(name)
        mine = [n for n in nodes if n["CURVE_ID"] == name]
        at = {n["PILLAR"]: knot(n, today) for n in mine}
        c = ql.PiecewiseLinearZero(today, [helper(model, market, n, today, curves, dict(moved), at[n["PILLAR"]]) for n in mine], act)
        c.enableExtrapolation()
        curves[name].linkTo(c)
        own = {n["PILLAR"]: helper(model, market, n, today, curves, {}, None).latestRelevantDate() for n in mine}
        out += [(market, name, n["PILLAR"], at[n["PILLAR"]], own[n["PILLAR"]], c.zeroRate(at[n["PILLAR"]], act, ql.Continuous).rate()) for n in mine]
    return out


def values(model, market):
    return [dict(MARKET_ID=m, CURVE_ID=c, PILLAR=p, KNOT_DATE=d.ISO(), QUANTLIB_PILLAR=q.ISO(), ZERO_RATE=repr(z)) for m, c, p, d, q, z in fitted(model, market)]


def deltas(model, market):
    """What each point's zero rate gains for a move of each quote, by moving it up and down.  A quote that moves no point is left out."""
    out = []
    for quote in sorted({n["QUOTE_ID"] for n in rows("MD_CURVE_NODE", MODEL_ID=model, LAYER_ID="BASE")}):
        up, down = fitted(model, market, ((quote, BUMP),)), fitted(model, market, ((quote, -BUMP),))
        for (m, c, p, _, _, u), d in zip(up, down):
            if abs(u - d[5]) > 1e-13:
                out.append(dict(MARKET_ID=m, CURVE_ID=c, PILLAR=p, QUOTE_ID=quote, DZ_DQ="%.9f" % ((u - d[5]) / (2 * BUMP))))
    return out


def kept(name, found, write):
    path = HERE / name
    text = "".join(",".join(r) + "\n" for r in [list(found[0])] + [list(r.values()) for r in found])
    if write:
        path.write_text(text)
        return True
    if path.read_text() != text:
        print("%s is not what QuantLib %s says: run --write and read what changed" % (name, ql.__version__))
        return False
    return True


def main():
    if len(sys.argv) != 2 or sys.argv[1] not in ("--write", "--check"):
        sys.exit(__doc__)
    write = sys.argv[1] == "--write"
    ok = [kept("quantlib-fit.csv", values("FIT", "NOON"), write), kept("quantlib-fit-deltas.csv", deltas("FIT", "NOON"), write)]
    sys.exit(0 if all(ok) else 1)


if __name__ == "__main__":
    main()
