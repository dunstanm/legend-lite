# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""MD_CURVE and MD_CURVE_KNOT: a curve of a model, on a market's day.

Time is ACT/365F from the market's day and a zero rate is continuous.  QuantLib has the curve that is linear in its
zero rates and the one that is log-linear in its discount factors.  The one linear in its discount factors it lacks,
so that one is worked out here, a factor for every day.
"""
import math

import QuantLib as ql

from mapping.conventions import day
from mapping.tables import OracleRefusal

KINDS = ("ZERO_RATE", "DISCOUNT_FACTOR")
INTERPS = ("LINEAR_ZERO", "LOG_LINEAR_DF", "LINEAR_DF")
EXTRAPS = ("FLAT_FORWARD", "FLAT_ZERO")
HORIZON = 60 * 365  # days from the market's day a curve is built to; values.py refuses a payment after it
# the curve and the pillar whose zero rate is moved, and by how much (deltas.py)
MOVED = (None, None, 0.0)


def knots(book, model, market, name):
    """A curve's knots in date order: the row, its date, its value."""
    found = book.rows("MD_CURVE_KNOT", MODEL_ID=model, MARKET_ID=market, CURVE_ID=name)
    return sorted(((k, day(k["KNOT_DATE"]), float(k["KNOT_VALUE"])) for k in found), key=lambda k: (k[1], k[2]))


def curve(book, model, market, name):
    pillar, move = MOVED[1:] if MOVED[0] == name else (None, 0.0)
    return book.once(("curve", model, market, name, pillar, move), lambda: _curve(book, model, market, name, pillar, move))


def _curve(book, model, market, name, pillar, move):
    kind = book.one("MD_CURVE", MODEL_ID=model, CURVE_ID=name)
    for column, known in (("KNOT_VALUE_KIND", KINDS), ("INTERP_METHOD", INTERPS), ("EXTRAP_METHOD", EXTRAPS)):
        if kind[column] not in known:
            raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "MD_CURVE.%s = %s" % (column, kind[column]))
    today, act = day(book.one("MD_MARKET", MARKET_ID=market)["MARKET_DATE"]), ql.Actual365Fixed()
    points = [(d, v, move if k["PILLAR"] == pillar else 0.0) for k, d, v in knots(book, model, market, name)]
    if not points:
        raise OracleRefusal("ROWS", "no MD_CURVE_KNOT for %s" % ((model, market, name),))
    t = lambda d: (d - today) / 365
    is_factor, flat_zero = kind["KNOT_VALUE_KIND"] == "DISCOUNT_FACTOR", kind["EXTRAP_METHOD"] == "FLAT_ZERO"
    # on the market's own day a factor is 1, which says nothing of its zero rate
    if is_factor and kind["INTERP_METHOD"] == "LINEAR_ZERO":
        points = [p for p in points if p[0] > today]
    zero = [(d, m + ((-math.log(v) / t(d) if d > today else 0.0) if is_factor else v)) for d, v, m in points]
    far = today + HORIZON
    # before the first knot the zero rate is flat; after the last QuantLib carries the forward rate on, or a last knot
    # far out with the same zero rate keeps that flat
    nodes = ([(today, zero[0][1])] if zero[0][0] > today else []) + zero
    if flat_zero:
        nodes += [(far, zero[-1][1])]
    if kind["INTERP_METHOD"] == "LINEAR_ZERO":
        c = ql.ZeroCurve([d for d, _ in nodes], [z for _, z in nodes], act, ql.NullCalendar(), ql.Linear(),
                         ql.Continuous)
    elif kind["INTERP_METHOD"] == "LOG_LINEAR_DF":
        c = ql.DiscountCurve([d for d, _ in nodes], [math.exp(-z * t(d)) for d, z in nodes], act)
    else:
        p = [(t(d), math.exp(-z * t(d))) for d, z in zero]
        (x0, p0), (x1, p1) = p[-2:]

        def linear(x):
            if x <= p[0][0]:
                return math.exp(-zero[0][1] * x)
            if x > x1:
                return math.exp(-zero[-1][1] * x) if flat_zero else p1 * math.exp((p1 - p0) / (x1 - x0) / p1 * (x - x1))
            (a, pa), (b, pb) = next(s for s in zip(p, p[1:]) if x <= s[1][0])
            return pa + (pb - pa) * (x - a) / (b - a)
        every = [today + i for i in range(HORIZON + 1)]
        c = ql.DiscountCurve(every, [linear(t(d)) for d in every], act)
    c.enableExtrapolation()
    return ql.YieldTermStructureHandle(c)
