# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""What each trade gains as the zero rate at one knot of one curve rises by a basis point, the other knots staying: the
rows of pricing::deltas, in its columns.

It is a sensitivity to the model's own knots, not to a quote: no curve here is fitted.  QuantLib values the book with
the knot 1 and 2 basis points higher and lower, and the two slopes are put together (Richardson) so that only rounding
is left.  A trade's payouts and payments in a currency are one delta.
"""
from mapping import curves
from mapping.values import values

STEPS = ((1e-4, 4 / 6), (-1e-4, -4 / 6), (2e-4, -1 / 12), (-2e-4, 1 / 12))  # a move of the zero rate, and its weight


def deltas(book, valuation, model):
    market = book.one("RSK_VALUATION", VALUATION_ID=valuation)["MARKET_ID"]
    found = {}
    try:
        for k in book.rows("MD_CURVE_KNOT", MODEL_ID=model, MARKET_ID=market):
            for move, weight in STEPS:
                curves.MOVED = (k["CURVE_ID"], k["PILLAR"], move)
                for _, _, trade, _, _, ccy, value in values(book, valuation, model):
                    key = valuation, model, trade, k["CURVE_ID"], k["PILLAR"], ccy
                    found[key] = found.get(key, 0.0) + weight * value
    finally:
        curves.MOVED = (None, None, 0.0)
    return [(*k, round(v, 8)) for k, v in sorted(found.items()) if abs(v) > 1e-7]
