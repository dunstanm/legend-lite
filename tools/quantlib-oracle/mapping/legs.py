# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""PR_RATE_PAYOUT and PR_AMOUNT_PAYOUT: a payout's flows, each the day it is paid and what is paid."""
import QuantLib as ql

from mapping.calendars import calendar
from mapping.conventions import MOVE, count, day, flag, number, word
from mapping.indices import index
from mapping.schedules import boundaries
from mapping.tables import OracleRefusal

T = "PR_RATE_PAYOUT"
# what a row may hold in a column this module does not yet read; anything else would be valued as if it were not there
PLAIN = {"PAYMENT_TIMING": ("PERIOD_END", "PERIOD_START_DISCOUNTED"), "STUB_RATE": (None, "INDEX")}
METHOD = {"COMPOUNDED": dict(), "COMPOUNDED_WITH_SPREAD": dict(compoundSpreadDaily=True),
          "AVERAGED": dict(averagingMethod=ql.RateAveraging.Simple)}


def overnight(book, p, days):
    """How an overnight leg's rate is put together, in QuantLib's words.

    A contract's lock-out of n days uses the frozen rate n times (ISDA's memorandum on compounding); QuantLib's
    lockoutDays of n uses it n + 1 times, so it is given n - 1.  With a lookback, a shift or a lock-out, QuantLib and
    ISDA part where a period starts or ends on a day the index does not fix, so such a leg is refused.  So is a
    spread compounded daily, and an averaged rate with a lookback or a lock-out, which QuantLib does not price.
    """
    how = dict(word(METHOD, p, "OVERNIGHT_METHOD", T)) if p["OVERNIGHT_METHOD"] else {}
    back = number(p, "LOOKBACK_DAYS", T, whole=True, least=0) if p["LOOKBACK_DAYS"] else 0
    lock = number(p, "LOCKOUT_DAYS", T, whole=True, least=0) if p["LOCKOUT_DAYS"] else 0
    shift = flag(p, "IS_OBSERVATION_SHIFT", T)
    if shift and not back:
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "%s.IS_OBSERVATION_SHIFT = 1 with no LOOKBACK_DAYS" % T)
    if back or lock:
        fixes = calendar(book, book.one("MD_RATE_INDEX", RATE_INDEX=p["RATE_INDEX"])["FIXING_CALENDAR_ID"])
        closed = [d for d in days if not fixes.isBusinessDay(d)]
        if closed:
            raise OracleRefusal("QUANTLIB_DIFFERS", "%s of %s turns on %s, a day %s does not fix, with a lookback or "
                                "a lock-out" % (p["PAYOUT_ID"], p["INSTRUMENT_ID"], closed[0].ISO(), p["RATE_INDEX"]))
    if p["OVERNIGHT_METHOD"] == "COMPOUNDED_WITH_SPREAD" and number(p, "SPREAD", T):
        # measured on QuantLib 1.44.1: a coupon wholly ahead, 10 bp compounded daily, is worth what it is with none
        raise OracleRefusal("QUANTLIB_DIFFERS", "QuantLib leaves a spread compounded daily out of the days it "
                            "forecasts: %s of %s" % (p["PAYOUT_ID"], p["INSTRUMENT_ID"]))
    if p["OVERNIGHT_METHOD"] == "AVERAGED" and (back or lock > 1):
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "QuantLib prices no averaged rate with a lookback or a lock-out: "
                            "%s of %s" % (p["PAYOUT_ID"], p["INSTRUMENT_ID"]))
    if back:
        how.update(lookbackDays=back, applyObservationShift=shift)
    if lock > 1:
        how.update(lockoutDays=lock - 1)
    return how


def rate_flows(book, p, over, projects):
    """A fixed, term-rate or overnight leg's coupons.  `over` is the last day of the contract."""
    for column, plain in PLAIN.items():
        if p[column] not in plain:
            raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "%s.%s = %s" % (T, column, p[column]))
    turns = boundaries(book, p)
    terms = dict(nominals=[number(p, "NOTIONAL", T)], schedule=ql.Schedule(turns),
                 paymentCalendar=calendar(book, p["PAYMENT_CALENDAR_ID"]),
                 paymentLag=number(p, "PAYMENT_LAG_DAYS", T, whole=True, least=0))
    days, move = count(p, "DAY_COUNT", T, over), word(MOVE, p, "PAYMENT_CONVENTION", T)
    early = p["PAYMENT_TIMING"] == "PERIOD_START_DISCOUNTED"
    if early and (p["RATE_INDEX"] is None or p["FIXING_OFFSET_DAYS"] is None):
        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "%s.PAYMENT_TIMING = PERIOD_START_DISCOUNTED on a leg that is "
                            "not a term rate's: %s of %s" % (T, p["PAYOUT_ID"], p["INSTRUMENT_ID"]))
    if p["RATE_INDEX"] is None:
        leg = ql.FixedRateLeg(dayCount=days, couponRates=[number(p, "FIXED_RATE", T)], paymentAdjustment=move, **terms)
    else:
        terms.update(index=index(book, p["RATE_INDEX"], projects), paymentDayCounter=days, paymentConvention=move,
                     spreads=[number(p, "SPREAD", T) if p["SPREAD"] is not None else 0.0])
        if p["FIXING_OFFSET_DAYS"] is None:
            leg = ql.OvernightLeg(**terms, **overnight(book, p, turns))
        else:
            # the rate over the index's own period, not over the coupon's
            leg = ql.IborLeg(fixingDays=[number(p, "FIXING_OFFSET_DAYS", T, whole=True, least=0)], withIndexedCoupons=True, **terms)
    if not early:
        return [(c.date(), c.amount) for c in leg]

    # an FRA settles at its period's start, discounted over the period at the period's own rate (what
    # ql.ForwardRateAgreement pays, which works it out only for a period that is its index's own)
    fixed = number(p, "FIXED_RATE", T)

    def settles(c):
        years, rate = c.accrualPeriod(), c.indexFixing()
        return c.nominal() * years * (rate - fixed) / (1 + years * rate)
    return [(terms["paymentCalendar"].advance(c.accrualStartDate(), terms["paymentLag"], ql.Days, move),
             lambda c=c: settles(c)) for c in map(ql.as_floating_rate_coupon, leg)]


def amount_flows(book, a):
    """A known amount, on its day moved as the row says."""
    paid = calendar(book, a["PAYMENT_CALENDAR_ID"]).adjust(day(a["PAY_DATE"]),
                                                          word(MOVE, a, "BUSINESS_DAY_CONVENTION", "PR_AMOUNT_PAYOUT"))
    amount = number(a, "AMOUNT", "PR_AMOUNT_PAYOUT")
    return [(paid, lambda: amount)]
