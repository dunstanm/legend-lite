"""Which trades, contracts and collateral terms does a valuation read, once some of them have changed?  On DuckDB.  Six
valuations read twelve trades that were amended, ended, cancelled, moved, corrected or booked late.  The answers were
written by hand first.
  one time:  the row last recorded by the valuation's time, as the first draft of the design had it.
  two dates: Legend's business and processing dates, by four plain comparisons.
Then: which trades are refused, so that none is lost without a word.
The same rows gave the same answers through lite on DuckDB, H2 and SQLite.  usage: history.py"""
import duckdb
c = duckdb.connect()
DATES = "from_z DATE, thru_z DATE, in_z TIMESTAMP, out_z TIMESTAMP"
c.execute(f"""CREATE TABLE version(trade TEXT, {DATES}, n INT, status TEXT, contract TEXT, quantity INT, book TEXT, PRIMARY KEY (trade, from_z, in_z));
CREATE TABLE terms(contract TEXT, {DATES}, n INT, PRIMARY KEY (contract, from_z, in_z));
CREATE TABLE csa(book TEXT, {DATES}, csa TEXT, PRIMARY KEY (book, from_z, in_z))""")
EVER, OPEN = "9999-12-31", "9999-12-31 00:00:00"


def say(table, key, day, at, *row, until=EVER):
    """At `at` we learn that from `day` until `until` it is `row`, or nothing.  Every row on record that this touches is
    closed, the days it leaves alone are put back, and the new row is added."""
    k = {"version": "trade", "terms": "contract", "csa": "book"}[table]
    put = lambda a, b, r: c.execute("INSERT INTO %s VALUES (%s)" % (table, ",".join("?" * (5 + len(r)))), [key, a, b, at, OPEN, *r])
    for old in c.execute(f"SELECT * FROM {table} WHERE {k} = ? AND out_z = ? AND from_z < ? AND thru_z > ?", [key, OPEN, until, day]).fetchall():
        c.execute(f"UPDATE {table} SET out_z = ? WHERE {k} = ? AND from_z = ? AND in_z = ?", [at, key, old[1], old[3]])
        if str(old[1]) < day: put(old[1], day, old[5:])
        if str(old[2]) > until: put(until, old[2], old[5:])
    if row: put(day, until, row)


L, P, e, u = "LONDON", "PARIS", "EUR_ESTR", "USD_SOFR"
T1, T10 = "2026-12-01 09:00", "2026-12-10 15:00"
for trade, contract in (("AMENDED", "A"), ("AMENDED THE DAY IT WAS DONE", "B"), ("A CLIENT'S", "SHARED"), ("ITS CLEARED TWIN", "SHARED"), ("CANCELLED", "C"),
                        ("MOVED TO ANOTHER BOOK", "D"), ("HOLDS A BOND", "BOND"), ("BOOKED TO THE WRONG BOOK", "E"), ("BOOKED WITH THE WRONG DATE", "F")):
    say("version", trade, "2026-12-01", T1, 1, "NEW", contract, 1, L)
say("version", "BOOKED LATE", "2026-12-04", "2026-12-07 08:00", 1, "NEW", "G", 1, L)
say("version", "DONE ON THE 14TH", "2026-12-14", "2026-12-14 09:00", 1, "NEW", "H", 1, L)
say("version", "DONE IN TOKYO", "2026-12-22", "2026-12-22 01:00", 1, "NEW", "I", 1, L)
for contract in ("A", "A2", "B", "B2", "SHARED", "C", "D", "E", "E2", "F", "G", "H", "I", "BOND"):
    say("terms", contract, "2020-01-01", "2020-01-01 09:00", 1)
for book in (L, P):
    say("csa", book, "2020-01-01", "2020-01-01 09:00", e)
say("version", "AMENDED THE DAY IT WAS DONE", "2026-12-01", "2026-12-01 15:00", 2, "AMENDED", "B2", 1, L)
say("version", "BOOKED WITH THE WRONG DATE", "2026-12-01", "2026-12-07 10:00", until="2026-12-03")     # it was done on the 3rd
say("csa", L, "2026-12-01", "2026-12-10 09:00", u)                                                    # from the 1st, entered on the 10th
say("version", "AMENDED", "2026-12-10", T10, 2, "AMENDED", "A2", 1, L)                                # a changed rate is a new contract
say("version", "A CLIENT'S", "2026-12-10", T10, 2, "AMENDED", "SHARED", 0, L)                         # ended: its cleared twin goes on
say("version", "CANCELLED", "2026-12-01", T10, 2, "CANCELLED", "C", 1, L)                             # it should never have been booked
say("version", "MOVED TO ANOTHER BOOK", "2026-12-10", T10, 2, "AMENDED", "D", 1, P)
say("version", "BOOKED TO THE WRONG BOOK", "2026-12-10", T10, 2, "AMENDED", "E2", 1, L)               # changed, its book still wrong
say("terms", "BOND", "2020-01-01", "2026-12-11 10:00", 2)                                             # its day count was entered wrongly
say("version", "BOOKED TO THE WRONG BOOK", "2026-12-01", "2026-12-14 10:00", 3, "AMENDED", "E", 1, P, until="2026-12-10")
say("version", "BOOKED TO THE WRONG BOOK", "2026-12-10", "2026-12-14 10:00", 4, "AMENDED", "E2", 1, P)  # the later row had it wrong too

# trade: contract, its terms' version, quantity, book, CSA
first = {"AMENDED": ("A", 1, 1, L, e), "AMENDED THE DAY IT WAS DONE": ("B2", 1, 1, L, e), "A CLIENT'S": ("SHARED", 1, 1, L, e), "ITS CLEARED TWIN": ("SHARED", 1, 1, L, e),
         "CANCELLED": ("C", 1, 1, L, e), "MOVED TO ANOTHER BOOK": ("D", 1, 1, L, e), "HOLDS A BOND": ("BOND", 1, 1, L, e),
         "BOOKED TO THE WRONG BOOK": ("E", 1, 1, L, e), "BOOKED WITH THE WRONG DATE": ("F", 1, 1, L, e)}
new_csa = lambda w: {t: (*r[:4], u if r[3] == L else e) for t, r in w.items()}
without = lambda w, *ts: {t: r for t, r in w.items() if t not in ts}
again = without(new_csa({**first, "HOLDS A BOND": ("BOND", 2, 1, L, e), "BOOKED TO THE WRONG BOOK": ("E", 1, 1, P, e), "BOOKED LATE": ("G", 1, 1, L, e)}), "CANCELLED")
noon = new_csa({**first, "BOOKED LATE": ("G", 1, 1, L, e)})
close = without({**noon, "AMENDED": ("A2", 1, 1, L, u), "A CLIENT'S": ("SHARED", 1, 0, L, u), "MOVED TO ANOTHER BOOK": ("D", 1, 1, P, e), "BOOKED TO THE WRONG BOOK": ("E2", 1, 1, L, u)}, "CANCELLED")
later = {**close, "HOLDS A BOND": ("BOND", 2, 1, L, u), "BOOKED TO THE WRONG BOOK": ("E2", 1, 1, P, e), "DONE ON THE 14TH": ("H", 1, 1, L, u)}
WANT = [("2 December, run again on the 14th", "2026-12-02", "2026-12-14 12:00", without(again, "BOOKED LATE", "BOOKED WITH THE WRONG DATE")),
        ("4 December, as first run", "2026-12-04", "2026-12-04 22:00", first), ("4 December, run again on the 14th", "2026-12-04", "2026-12-14 12:00", again),
        ("10 December, at noon", "2026-12-10", "2026-12-10 12:00", noon), ("10 December, at the close", "2026-12-10", "2026-12-10 22:00", close),
        ("21 December, New York's close", "2026-12-21", "2026-12-22 04:30", later)]
TWO = "SELECT * FROM {t} WHERE from_z <= DATE '{d}' AND thru_z > DATE '{d}' AND in_z <= TIMESTAMP '{a}' AND out_z > TIMESTAMP '{a}'"
ONE = "SELECT * FROM {t} WHERE in_z <= TIMESTAMP '{a}' QUALIFY row_number() OVER (PARTITION BY {k} ORDER BY in_z DESC, from_z DESC) = 1"

if __name__ == "__main__":
    for name, rule in (("one time", ONE), ("two dates", TWO)):
        print("==== " + name)
        for v, d, a, want in WANT:
            q = lambda t, k: rule.format(t=t, k=k, d=d, a=a)
            got = {r[0]: r[1:] for r in c.execute("SELECT v.trade, v.contract, t.n, v.quantity, v.book, s.csa FROM (%s) v LEFT JOIN (%s) t USING (contract) LEFT JOIN (%s) s ON s.book = v.book WHERE v.status <> 'CANCELLED'"
                                                  % (q("version", "trade"), q("terms", "contract"), q("csa", "book"))).fetchall()}
            bad = [t for t in sorted(set(got) | set(want)) if got.get(t) != want.get(t)]
            print("  %-36s %2d trades, %d read wrongly%s" % (v, len(want), len(bad), ": " + ", ".join(bad) if bad else ""))
    # a trade the master lists must have a version; its rows on record may not leave a day out; and its book must exist
    c.execute("INSERT INTO version VALUES ('CLOSED, AND NOTHING PUT BACK', '2026-12-01', ?, ?, ?, 1, 'NEW', 'A', 1, 'LONDON')", [EVER, T1, T10])
    c.execute("INSERT INTO version VALUES ('A DAY LEFT OUT', '2026-12-01', '2026-12-10', ?, ?, 1, 'NEW', 'A', 1, 'LONDON')", [T1, OPEN])
    c.execute("INSERT INTO version VALUES ('IN FORCE TWICE', '2026-12-01', ?, ?, ?, 1, 'NEW', 'A', 1, 'LONDON'), ('IN FORCE TWICE', '2026-12-02', ?, ?, ?, 2, 'NEW', 'A2', 1, 'LONDON')", [EVER, T1, OPEN, EVER, T1, OPEN])
    c.execute("INSERT INTO version VALUES ('IN AN UNKNOWN BOOK', '2026-12-01', ?, ?, ?, 1, 'NEW', 'A', 1, 'ROME')", [EVER, T1, OPEN])
    c.execute("CREATE TABLE trade AS SELECT DISTINCT trade FROM version UNION ALL SELECT 'ITS ROWS NEVER ARRIVED'")
    print("==== refused")
    for v, d, a, want in WANT:
        r = c.execute(f"""SELECT t.trade, count(v.trade) AS any_row, count(*) FILTER (in_z <= TIMESTAMP '{a}') AS by_then, count(*) FILTER (in_z <= TIMESTAMP '{a}' AND out_z > TIMESTAMP '{a}') AS on_record,
              count(*) FILTER (in_z <= TIMESTAMP '{a}' AND out_z > TIMESTAMP '{a}' AND from_z <= DATE '{d}') AS begun,
              count(*) FILTER (in_z <= TIMESTAMP '{a}' AND out_z > TIMESTAMP '{a}' AND from_z <= DATE '{d}' AND thru_z > DATE '{d}') AS live, bool_or(book NOT IN ('LONDON', 'PARIS')) AS lost
              FROM trade t LEFT JOIN version v USING (trade) GROUP BY 1""").fetchall()
        no = sorted(t for t, n, by, rec, begun, live, lost in r if n == 0 or (by and not rec) or (begun and live != 1) or lost)
        print("  %-36s %s" % (v, "; ".join(no)))
