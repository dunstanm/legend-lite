# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""The words legend-lite's columns hold, and QuantLib's object for each.  A word not here is refused by name."""
import QuantLib as ql

from mapping.tables import OracleRefusal

MOVE = {"UNADJUSTED": ql.Unadjusted, "FOLLOWING": ql.Following, "MODIFIED_FOLLOWING": ql.ModifiedFollowing,
        "PRECEDING": ql.Preceding, "MODIFIED_PRECEDING": ql.ModifiedPreceding}
COUNT = {"ACT_360": ql.Actual360(), "ACT_365F": ql.Actual365Fixed(),
         "THIRTY_360": ql.Thirty360(ql.Thirty360.BondBasis), "THIRTY_E_360": ql.Thirty360(ql.Thirty360.European),
         "ACT_ACT_ISDA": ql.ActualActual(ql.ActualActual.ISDA)}
WEEK = {"MON": ql.Monday, "TUE": ql.Tuesday, "WED": ql.Wednesday, "THU": ql.Thursday, "FRI": ql.Friday,
        "SAT": ql.Saturday, "SUN": ql.Sunday}
SIDE = {"BUY": 1, "BOT": 1, "SELL": -1, "SS": -1}
_DAYS = {}


def word(known, row, column, table):
    """QuantLib's object for the word a column holds."""
    if row[column] not in known:
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "%s.%s = %s" % (table, column, row[column]))
    return known[row[column]]


def day(text):
    if text not in _DAYS:
        y, m, d = map(int, text.split("-"))
        _DAYS[text] = ql.Date(d, m, y)
    return _DAYS[text]


def count(row, column, table, over=None):
    """A day count.  30E/360 (ISDA) reads the last day of the contract, `over`."""
    if row[column] == "THIRTY_E_360_ISDA":
        return ql.Thirty360(ql.Thirty360.ISDA, over)
    return word(COUNT, row, column, table)
