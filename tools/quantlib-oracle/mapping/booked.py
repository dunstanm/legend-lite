# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""PR_CASHFLOW: the cashflows another system booked for a contract, each paid as its own row says.

A booked cashflow is not worked out from a rule: its days, the part of a year it lasts and the days its rate is read
over are the row's.  QuantLib gives the index's fixing, or the rate its curve implies over those days.
"""
from mapping.conventions import day, number
from mapping.indices import index
from mapping.tables import OracleRefusal

T = "PR_CASHFLOW"


def legs(book, key):
    """A contract's booked cashflows, by the leg and currency they are of, in the order the book first names them."""
    found = {}
    for c in book.rows(T, **key):
        found.setdefault((c["LEG_ID"], c["CCY"]), []).append(c)
    return found


def amount(book, c, today, projects):
    """What a booked cashflow pays: at its fixed rate, or at its index's over the days it says itself.  `projects`
    gives the curve an index's rates are read from."""
    rate = number(c, "FIXED_RATE", T) + number(c, "SPREAD", T)
    if c["RATE_INDEX"]:
        if c["OBS_START_DATE"] is None or (c["FIXING_DATE"] is None and c["OBS_END_DATE"] is None):
            raise OracleRefusal("ROWS", "%s %s of %s reads %s over no days" % (
                c["LEG_ID"], c["CF_IDX"], c["INSTRUMENT_ID"], c["RATE_INDEX"]))
        fixes, i = day(c["FIXING_DATE"] or c["OBS_START_DATE"]), index(book, c["RATE_INDEX"])
        if i.hasHistoricalFixing(fixes):
            rate += i.fixing(fixes)
        elif fixes < today:
            raise OracleRefusal("QUANTLIB_REFUSES", "no fixing of %s on %s, for %s %s of %s" % (
                c["RATE_INDEX"], fixes.ISO(), c["LEG_ID"], c["CF_IDX"], c["INSTRUMENT_ID"]))
        else:
            p = projects(c["RATE_INDEX"]).discount
            rate += (p(day(c["OBS_START_DATE"])) / p(day(c["OBS_END_DATE"])) - 1) / number(c, "OBS_DCF", T)
    return number(c, "NOTIONAL", T) * number(c, "PAY_RECEIVE", T) * number(c, "DCF", T) * rate
