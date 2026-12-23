# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""A book: rows of legend-lite's tables, as a test database's file holds them.

The file is blocks parted by a line that is a dash; a block is a schema's name, a table's name, the columns, the rows.
An empty cell is no value.  A table the file lacks has no rows.  A book may be several files: a table in a later one
takes the place of the same table in an earlier one, so a book of new trades shares another's markets and calendars.
"""
import csv


# pricing::values' columns.  Here, with nothing of QuantLib's, so that a file of values is read and compared without it
COLUMNS = ("VALUATION_ID", "MODEL_ID", "TRADE_ID", "PART", "PART_ID", "CCY", "VALUE")


class OracleRefusal(ValueError):
    """A row QuantLib cannot be asked about as it stands.  Named, never skipped: a skipped row is a missing answer."""

    def __init__(self, reason, detail):
        super().__init__("%s: %s" % (reason, detail))
        self.reason, self.detail = reason, detail


class Book:
    def __init__(self, *texts):
        self.tables, self.cache = {}, {}
        for text in texts:
            for block in text.split("\n-\n"):
                lines = block.strip("\n").split("\n")
                if len(lines) > 2:
                    self.tables[lines[1]] = [{k: v or None for k, v in r.items()} for r in csv.DictReader(lines[2:])]

    def rows(self, table, **key):
        return [r for r in self.tables.get(table, []) if all(r[k] == v for k, v in key.items())]

    def one(self, table, **key):
        found = self.rows(table, **key)
        if len(found) != 1:
            raise OracleRefusal("ROWS", "%d rows of %s for %s" % (len(found), table, key))
        return found[0]

    def in_force(self, table, today, time, **key):
        """The rows that apply on a day, as on record at a time.  ISO dates and times compare as text."""
        return [r for r in self.rows(table, **key)
                if r["FROM_Z"] <= today < r["THRU_Z"] and r["IN_Z"] <= time < r["OUT_Z"]]

    def once(self, key, make):
        """What a module builds from a row is built once a book."""
        if key not in self.cache:
            self.cache[key] = make()
        return self.cache[key]
