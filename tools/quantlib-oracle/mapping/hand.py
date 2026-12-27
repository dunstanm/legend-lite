# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""The overnight rate's forms, each worked out a day at a time and held to QuantLib's coupon.

legs.py gives QuantLib a contract's lookback, shift, lock-out and averaging in QuantLib's words.  This says those words
mean what the contract means: one coupon in each form, with every day fixed, with half of them fixed and with none,
against a daily calculation written here.  books.py --check runs it, so a QuantLib that changes a meaning is noticed.

Where a shifted period starts or ends on a closed day QuantLib has no word for the contract, and legs.shifted puts
the coupon together from two of QuantLib's: that is held to the same daily calculation, from open days and from
closed ones.
"""
import random

import QuantLib as ql

from mapping import legs

TOLERANCE = 1e-12  # relative
FORMS = (  # a name, the contract's terms, QuantLib's words for them
    ("plain", dict(), dict()),
    ("lookback 2", dict(back=2), dict(lookbackDays=2)),
    ("lookback 5 shifted", dict(back=5, shift=True), dict(lookbackDays=5, applyObservationShift=True)),
    ("lock-out 4", dict(lock=4), dict(lockoutDays=3)),
    ("lookback 2 and lock-out 3", dict(back=2, lock=3), dict(lookbackDays=2, lockoutDays=2)),
    ("averaged", dict(averaged=True), dict(averagingMethod=ql.RateAveraging.Simple)),
    ("averaged with a spread", dict(averaged=True, spread=0.001),
     dict(averagingMethod=ql.RateAveraging.Simple, spreads=[0.001])),
    ("a spread", dict(spread=0.001), dict(spreads=[0.001])),
)
# legs.shifted's coupon, 5 days back with a spread: a name, the day its period starts and the day it ends
SHIFTED = (("shifted as ISDA counts, from open days", ql.Date(23, 9, 2026), ql.Date(23, 9, 2027)),
           ("shifted as ISDA counts, from a Saturday to a Sunday", ql.Date(26, 9, 2026), ql.Date(26, 9, 2027)))


def worst():
    """The furthest any form is from its daily calculation, and where."""
    cal, count = ql.UnitedStates(ql.UnitedStates.SOFR), ql.Actual360()
    start, end = ql.Date(23, 9, 2026), ql.Date(23, 9, 2027)
    was, found = ql.Settings.instance().evaluationDate, (0.0, "")
    for label, today in (("all fixed", ql.Date(1, 12, 2027)), ("half fixed", ql.Date(21, 12, 2026)),
                         ("none fixed", ql.Date(1, 6, 2026))):
        ql.Settings.instance().evaluationDate = today
        ql.IndexManager.instance().clearHistories()
        dates = [today + int(365 * y) for y in (0, 0.5, 1, 2, 3, 5)]
        curve = ql.YieldTermStructureHandle(ql.ZeroCurve(dates, [0.03, 0.034, 0.038, 0.041, 0.043, 0.045],
                                                         ql.Actual365Fixed(), ql.NullCalendar(), ql.Linear(),
                                                         ql.Continuous))
        index = ql.OvernightIndex("HAND", 0, ql.USDCurrency(), cal, count, curve)
        draw, fixed, d = random.Random(3), {}, cal.advance(start, -30, ql.Days)
        while d < min(today, end):
            fixed[d.serialNumber()] = 0.03 + draw.random() * 0.02
            index.addFixing(d, fixed[d.serialNumber()], True)
            d = cal.advance(d, 1, ql.Days)

        def rate(day):
            if day.serialNumber() in fixed:
                return fixed[day.serialNumber()]
            after = cal.advance(day, 1, ql.Days)
            return (curve.discount(day) / curve.discount(after) - 1) / count.yearFraction(day, after)

        days, d = [], start
        while d < end:
            days.append(d)
            d = cal.advance(d, 1, ql.Days)
        n = len(days)

        def hand(back=0, shift=False, lock=0, averaged=False, spread=0.0):
            seen = [cal.advance(x, -back, ql.Days) for x in days]
            for i in range(n - lock + 1, n) if lock > 1 else ():
                seen[i] = seen[n - lock]  # the frozen rate is used `lock` times
            rates = [rate(x) for x in seen]
            edges = [cal.advance(x, -back, ql.Days) for x in days + [end]] if shift else days + [end]
            weights = [count.yearFraction(edges[i], edges[i + 1]) for i in range(n)]
            if averaged:
                r = sum(x * w for x, w in zip(rates, weights)) / sum(weights)
            else:
                grown = 1.0
                for x, w in zip(rates, weights):
                    grown *= 1 + x * w
                r = (grown - 1) / sum(weights)
            return (r + spread) * count.yearFraction(start, end)

        for name, contract, words in FORMS:
            by_hand = hand(**contract)
            theirs = ql.OvernightLeg([1.0], ql.Schedule([start, end]), index, count, **words)[0].amount()
            found = max(found, (abs(by_hand - theirs) / abs(theirs), "%s, %s" % (name, label)))

        def isda(a, z, back, spread):
            d = first = cal.advance(a, -back, ql.Days)
            last, grown = cal.advance(z, -back, ql.Days), 1.0
            while d < last:
                after = cal.advance(d, 1, ql.Days)
                grown *= 1 + rate(d) * count.yearFraction(d, after)
                d = after
            return ((grown - 1) / count.yearFraction(first, last) + spread) * count.yearFraction(a, z)

        for name, a, z in SHIFTED:
            terms = dict(nominals=[1.0], schedule=ql.Schedule([a, z]), index=index, paymentDayCounter=count,
                         spreads=[0.001])
            ((c, w),) = legs.shifted(terms, [a, z], 5)
            by_hand, theirs = isda(a, z, 5, 0.001), c.accrualPeriod() * (w.rate() + 0.001)
            found = max(found, (abs(by_hand - theirs) / abs(theirs), "%s, %s" % (name, label)))
    ql.Settings.instance().evaluationDate = was
    ql.IndexManager.instance().clearHistories()
    return found
