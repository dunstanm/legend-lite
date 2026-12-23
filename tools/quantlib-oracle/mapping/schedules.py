# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""PR_RATE_PAYOUT's dates: the days a leg's periods start and end on.

The days are worked out here from the leg's own rule, then handed to QuantLib as they are: QuantLib's schedule builder
has rules of its own, and a contract's are the ones to hold to.  Moving a day is QuantLib's.
"""
import QuantLib as ql

from mapping.calendars import calendar
from mapping.conventions import MOVE, day, word
from mapping.tables import OracleRefusal

T = "PR_RATE_PAYOUT"


def turn(p, month):
    """The day a leg turns on in a month, counted from the year 0, before it is moved."""
    y, m = month // 12, month % 12 + 1
    end = ql.Date.endOfMonth(ql.Date(1, m, y))
    if p["ROLL_RULE"] == "IMM":
        return ql.Date.nthWeekday(3, ql.Wednesday, m, y)
    if p["ROLL_RULE"] == "MONTH_END":
        return end
    if p["ROLL_DAY"] is None:
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "%s.ROLL_RULE = %s with no ROLL_DAY" % (T, p["ROLL_RULE"]))
    return ql.Date(min(int(p["ROLL_DAY"]), end.dayOfMonth()), m, y)


def boundaries(book, p):
    """The days a leg's periods start and end on, each moved as the leg says."""
    start, first, last, end = (day(p[c]) for c in ("START_DATE", "FIRST_REGULAR_DATE", "LAST_REGULAR_DATE", "END_DATE"))
    n = int(p["FREQUENCY_LENGTH"] or 0)
    if p["FREQUENCY_UNIT"] == "TERM":
        turns = [start, end]
    elif p["FREQUENCY_UNIT"] == "WEEK":
        turns = [first + 7 * n * k for k in range((last - first) // (7 * n) + 1)]
    elif p["FREQUENCY_UNIT"] == "MONTH":
        of = lambda d: 12 * d.year() + d.month() - 1
        turns = [turn(p, m) for m in range(of(first), of(last) + 1, n)]
    else:
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "%s.FREQUENCY_UNIT = %s" % (T, p["FREQUENCY_UNIT"]))
    move = lambda d, c: calendar(book, p["CALENDAR_ID"]).adjust(d, word(MOVE, p, c, T))
    days = [move(d, "BUSINESS_DAY_CONVENTION") for d in turns]
    # an odd period at either end; or the leg's own first and last days, which a contract may print already moved
    if start < first:
        days.insert(0, move(start, "START_DATE_CONVENTION"))
    else:
        days[0] = move(start, "START_DATE_CONVENTION") if start == turns[0] else start
    if last < end:
        days.append(move(end, "END_DATE_CONVENTION"))
    else:
        days[-1] = move(end, "END_DATE_CONVENTION") if end == turns[-1] else end
    return days
