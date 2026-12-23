# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""A book: rows of legend-lite's tables, as a test database's file holds them.

The file is blocks parted by a line that is a dash; a block is a schema's name, a table's name, the columns, the rows.
An empty cell is no value.  A table the file lacks has no rows.  A book may be several files: a later one's rows are
added to the tables before it, or its tables take their place, as books.tsv says, so a book of new trades shares
another's markets and calendars.
"""
import csv


# What each answer's rows are, by the function that gives them: its columns, the last one the value.  Here, with nothing
# of QuantLib's, so that a file of answers is read and compared without it.
COLUMNS = ("VALUATION_ID", "MODEL_ID", "TRADE_ID", "PART", "PART_ID", "CCY", "VALUE")
DELTA_COLUMNS = ("VALUATION_ID", "MODEL_ID", "TRADE_ID", "CURVE_ID", "PILLAR", "CCY", "DELTA")
ANSWERS = {"values": COLUMNS, "deltas": DELTA_COLUMNS}


class OracleRefusal(ValueError):
    """A row QuantLib cannot be asked about as it stands.  Named, never skipped: a skipped row is a missing answer."""

    def __init__(self, reason, detail):
        super().__init__("%s: %s" % (reason, detail))
        self.reason, self.detail = reason, detail

    def __reduce__(self):  # so that one raised in another process comes back as itself
        return OracleRefusal, (self.reason, self.detail)


class Book:
    def __init__(self, *texts):
        """Each text is a file, or a pair of a file and whether its tables take the place of those before it."""
        self.tables, self.cache = {}, {}
        for text in texts:
            text, replaces = text if isinstance(text, tuple) else (text, False)
            for block in text.split("\n-\n"):
                lines = block.strip("\n").split("\n")
                if len(lines) > 2:
                    rows = [{k: v or None for k, v in r.items()} for r in csv.DictReader(lines[2:])]
                    held = self.tables.get(lines[1])
                    if held and not replaces and list(held[0]) != lines[2].split(","):
                        raise OracleRefusal("ROWS", "%s has other columns in a later file" % lines[1])
                    self.tables[lines[1]] = rows if replaces or held is None else held + rows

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
