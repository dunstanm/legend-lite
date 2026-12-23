# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""MD_RATE_INDEX and MD_FIXING: an index, and the fixings that had arrived by a time."""
import QuantLib as ql

from mapping.calendars import calendar
from mapping.conventions import COUNT, MOVE, day, word
from mapping.tables import OracleRefusal

UNITS = {"MONTH": ql.Months, "WEEK": ql.Weeks}


def index(book, name, projects=None):
    """The index, reading its forward rates from a curve if one is given.  Fixings are QuantLib's, by the name."""
    i = book.one("MD_RATE_INDEX", RATE_INDEX=name)
    if not hasattr(ql, i["CCY"] + "Currency"):
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "MD_RATE_INDEX.CCY = %s" % i["CCY"])
    ccy, cal = getattr(ql, i["CCY"] + "Currency")(), calendar(book, i["FIXING_CALENDAR_ID"])
    count = word(COUNT, i, "DAY_COUNT", "MD_RATE_INDEX")
    projects = projects or ql.YieldTermStructureHandle()
    if i["INDEX_KIND"] == "OVERNIGHT":
        return ql.OvernightIndex(name, 0, ccy, cal, count, projects)
    if i["INDEX_KIND"] != "TERM":
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "MD_RATE_INDEX.INDEX_KIND = %s" % i["INDEX_KIND"])
    tenor = ql.Period(int(i["TENOR_LENGTH"]), word(UNITS, i, "TENOR_UNIT", "MD_RATE_INDEX"))
    return ql.IborIndex(name, tenor, int(i["FIXING_OFFSET_DAYS"]), ccy, cal,
                        word(MOVE, i, "BUSINESS_DAY_CONVENTION", "MD_RATE_INDEX"), i["IS_END_OF_MONTH"] == "1", count,
                        projects)


def fix(book, iso, time):
    """QuantLib holds the fixings of days up to a day that had arrived by a time, a correction over what it corrects."""
    ql.IndexManager.instance().clearHistories()
    for f in sorted(book.rows("MD_FIXING"), key=lambda f: f["RECEIVED_AT"]):
        if f["FIXING_DATE"] <= iso and f["RECEIVED_AT"] <= time:
            index(book, f["RATE_INDEX"]).addFixing(day(f["FIXING_DATE"]), float(f["FIXING_RATE"]), True)
