# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""What each trade is worth at a valuation under a model, payout by payout and payment by payment: the rows of
pricing::values, in its columns.

Which rows are in force, the trade's CSA and the curves bound to it are read here as the library reads them.  The
coupons and the discounting are QuantLib's.
"""
import QuantLib as ql

from mapping.conventions import SIDE, day, word
from mapping.curves import curve
from mapping.indices import fix
from mapping.legs import amount_flows, rate_flows
from mapping.schedules import boundaries
from mapping.tables import OracleRefusal

COLUMNS = ("VALUATION_ID", "MODEL_ID", "TRADE_ID", "PART", "PART_ID", "CCY", "VALUE")


def models(book):
    """The models that have curves, in the order the book first names them."""
    return list(dict.fromkeys(c["MODEL_ID"] for c in book.rows("MD_CURVE")))


def valuations(book):
    """Each valuation with each model that has knots on its market."""
    return [(v["VALUATION_ID"], m) for v in book.rows("RSK_VALUATION") for m in models(book)
            if book.rows("MD_CURVE_KNOT", MODEL_ID=m, MARKET_ID=v["MARKET_ID"])]


def csa(book, version, iso, time):
    """A trade's own side letter, or what the book's legal entity and the counterparty's have agreed."""
    if version["SIDE_LETTER_CSA"]:
        return version["SIDE_LETTER_CSA"]
    pair = dict(BOOKING_ENTITY_ID=book.one("CB_BOOK", BOOK_ID=version["BOOK_ID"])["LEGAL_ENTITY_ID"],
                COUNTERPARTY_ENTITY_ID=book.one("TC_COUNTERPARTY", COUNTERPARTY_ID=version["COUNTERPARTY_ID"])["ENTITY_ID"])
    agreed = book.in_force("TC_ENTITY_CSA", iso, time, **pair)
    if len(agreed) != 1:
        raise OracleRefusal("ROWS", "%d rows of TC_ENTITY_CSA in force for %s" % (len(agreed), pair))
    return agreed[0]["CSA"]


def values(book, valuation, model):
    v = book.one("RSK_VALUATION", VALUATION_ID=valuation)
    market, time = v["MARKET_ID"], v["VALUATION_TS"]
    iso = book.one("MD_MARKET", MARKET_ID=market)["MARKET_DATE"]
    today = day(iso)
    ql.Settings.instance().evaluationDate = today
    fix(book, iso, time)
    for t in book.rows("TC_TRADE"):
        for r in book.in_force("TC_TRADE_VERSION", iso, time, TRADE_ID=t["TRADE_ID"]):
            if r["VERSION_STATUS"] == "CANCELLED":
                continue
            agreed = csa(book, r, iso, time)

            def discount(ccy):
                bound = book.one("MD_DISCOUNT_BINDING", MODEL_ID=model, CCY=ccy, CSA=agreed)
                return curve(book, model, market, bound["DISCOUNT_CURVE_ID"]).discount

            def projects(name):
                bound = book.one("MD_INDEX_BINDING", MODEL_ID=model, CSA=agreed, RATE_INDEX=name)
                return curve(book, model, market, bound["PROJ_CURVE_ID"])

            held = word(SIDE, r, "SIDE", "TC_TRADE_VERSION") * float(r["VERSION_QUANTITY"])
            if held:
                terms = book.in_force("PR_TERMS", iso, time, INSTRUMENT_ID=r["INSTRUMENT_ID"])[0]
                key = dict(INSTRUMENT_ID=r["INSTRUMENT_ID"], TERMS_VERSION=terms["TERMS_VERSION"])
                legs = book.rows("PR_RATE_PAYOUT", **key)
                for p in book.rows("PR_PAYOUT", **key):
                    if p["PAYOUT_KIND"] == "AMOUNT":
                        a = book.one("PR_AMOUNT_PAYOUT", PAYOUT_ID=p["PAYOUT_ID"], **key)
                        flows = amount_flows(book, a)
                    elif p["PAYOUT_KIND"] == "RATE":
                        a = book.one("PR_RATE_PAYOUT", PAYOUT_ID=p["PAYOUT_ID"], **key)
                        over = max(boundaries(book, x)[-1] for x in legs)
                        flows = rate_flows(book, a, over, a["RATE_INDEX"] and projects(a["RATE_INDEX"]))
                    else:
                        raise OracleRefusal("UNSUPPORTED_BY_ORACLE", "PR_PAYOUT.PAYOUT_KIND = %s" % p["PAYOUT_KIND"])
                    try:
                        worth = sum(amount() * discount(a["CCY"])(d) for d, amount in flows if d > today)
                    except RuntimeError as e:  # QuantLib's own refusal: a fixing it has not been given, most often
                        raise OracleRefusal("QUANTLIB_REFUSES", "%s of %s at %s under %s: %s" % (
                            p["PAYOUT_ID"], t["TRADE_ID"], valuation, model, e)) from None
                    yield (valuation, model, t["TRADE_ID"], "PAYOUT", p["PAYOUT_ID"], a["CCY"],
                           held * int(p["DIRECTION"]) * worth + 0.0)
            for p in book.in_force("TC_TRADE_PAYMENT", iso, time, TRADE_ID=t["TRADE_ID"]):
                if p["PAY_DATE"] > iso:
                    yield (valuation, model, t["TRADE_ID"], "PAYMENT", p["PAYMENT_ID"], p["CCY"],
                           float(p["AMOUNT"]) * discount(p["CCY"])(day(p["PAY_DATE"])))


def every(book):
    return [r for valuation, model in valuations(book) for r in values(book, valuation, model)]
