# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""CC_CALENDAR, CC_HOLIDAY and PR_JOINT_CALENDAR: a calendar is its weekend and its holidays, or two calendars joined."""
import QuantLib as ql

from mapping.conventions import WEEK, day
from mapping.tables import OracleRefusal


def calendar(book, name):
    return book.once(("calendar", name), lambda: _calendar(book, name))


def _calendar(book, name):
    joined = [calendar(book, j["JOINED_CALENDAR_ID"]) for j in book.rows("PR_JOINT_CALENDAR", CALENDAR_ID=name)]
    if joined:
        return ql.JointCalendar(joined[0], joined[1], ql.JoinHolidays)
    c = ql.BespokeCalendar(name)
    for d in book.one("CC_CALENDAR", CALENDAR_ID=name)["WEEKEND_DAYS"].split(","):
        if d not in WEEK:
            raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "CC_CALENDAR.WEEKEND_DAYS = %s" % d)
        c.addWeekend(WEEK[d])
    for h in book.rows("CC_HOLIDAY", CALENDAR_ID=name):
        c.addHoliday(day(h["HOLIDAY_DATE"]))
    return c
