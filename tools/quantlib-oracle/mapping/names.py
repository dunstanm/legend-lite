# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""One name for each market value: <ROLE>~<TYPE>~<ASSET>~<CLASS>~<INDEX>...

MD is market data, quoted in transactions and on screens: MD~IR~USD~SOFR-SWAP~5Y, MD~FX~EURUSD~SPOT.
MM is a market model's number, which only the code that fitted it can read: MM~IR~USD-OIS~ZERO~5Y.
A sensitivity is two names and a bar: MM~IR~USD-OIS~ZERO~5Y|MD~IR~USD~SOFR-SWAP~5Y.
The slots are parted by ~ because a slot may itself hold - _ and . (USD-OIS, EUR_OIS, BRK.B).
"""
from mapping.tables import OracleRefusal

ROLES = ("MD", "MM")
KNOT_CLASS = {"ZERO_RATE": "ZERO", "DISCOUNT_FACTOR": "DF"}


def name(role, kind, asset, cls, *index):
    slots = (role, kind, asset, cls) + index
    for s in slots:
        if not s or "~" in s or "|" in s or s != s.strip():
            raise OracleRefusal("NAME", "a slot of %s is empty or holds ~ or |" % "~".join(map(str, slots)))
    if role not in ROLES:
        raise OracleRefusal("NAME", "the role of %s is not one of %s" % ("~".join(slots), ", ".join(ROLES)))
    return "~".join(slots)


def slots(text):
    """A name's slots, checked."""
    found = text.split("~")
    if len(found) < 4:
        raise OracleRefusal("NAME", "%s has fewer than four slots" % text)
    name(*found)
    return found


def under(text, prefix):
    """Whether a name is the prefix or one of its indices: MD~IR~USD~SOFR-SWAP holds every tenor of it."""
    return text == prefix or text.startswith(prefix + "~")


def knot(curve_row, knot_row):
    """A curve's knot: a market model's number, named by its pillar, so that it joins by name across days."""
    return name("MM", "IR", curve_row["CURVE_ID"], KNOT_CLASS[curve_row["KNOT_VALUE_KIND"]], knot_row["PILLAR"])


def discount_factor(curve_id, pillar):
    return name("MM", "IR", curve_id, "DF", pillar)
