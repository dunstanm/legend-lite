"""Which trades, terms and collateral terms does a valuation read, once some of them have changed?  Eight trades, one bond, two
CSAs and five valuations, on DuckDB.  The answers were written by hand first.
  one time:  the row last recorded by the valuation's time, as the first draft of the design had it.
  two dates: Legend's business and processing dates, by four plain filters.
The same rows and filters gave the same answers through lite on DuckDB, H2 and SQLite.  usage: history.py"""
import duckdb
c = duckdb.connect()
c.execute("""CREATE TABLE ver(trade TEXT, from_z DATE, thru_z DATE, in_z TIMESTAMP, out_z TIMESTAMP, n INT, status TEXT, instrument TEXT, book TEXT);
CREATE TABLE terms(instrument TEXT, from_z DATE, thru_z DATE, in_z TIMESTAMP, out_z TIMESTAMP, n INT);
CREATE TABLE csa(book TEXT, from_z DATE, thru_z DATE, in_z TIMESTAMP, out_z TIMESTAMP, csa TEXT)""")
EVER, NOW = "9999-12-31", "9999-12-31 00:00"
T10, T1 = "2026-12-10 15:00", "2026-12-01 09:00"


def new(table, key, day, at, *rest):                    # a first row: it applies from its day, and is on record from its time
    c.execute("INSERT INTO %s VALUES (%s)" % (table, ",".join("?" * (5 + len(rest)))), [key, day, EVER, at, NOW, *rest])


def change(table, key, day, at, *rest):                 # a change from `day` on, recorded at `at`
    k = c.execute("SELECT column_name FROM information_schema.columns WHERE table_name = ? ORDER BY ordinal_position", [table]).fetchone()[0]
    old = c.execute("SELECT * FROM %s WHERE %s = ? AND out_z = ?" % (table, k), [key, NOW]).fetchone()
    c.execute("UPDATE %s SET out_z = ? WHERE %s = ? AND out_z = ?" % (table, k), [at, key, NOW])        # close the old row
    if str(old[1]) < day:                                                                                 # and restate the days it still covers
        c.execute("INSERT INTO %s VALUES (%s)" % (table, ",".join("?" * len(old))), [key, old[1], day, at, NOW, *old[5:]])
    new(table, key, day, at, *rest)


for t in ("AMENDED", "CANCELLED", "LEFT", "MOVED"):
    new("ver", t, "2026-12-01", T1, 1, "NEW", t, "LONDON"); new("terms", t, "2026-12-01", T1, 1)
new("ver", "HOLDS A BOND", "2026-12-01", T1, 1, "NEW", "BOND", "LONDON"); new("terms", "BOND", "2025-05-15", "2025-05-15 09:00", 1)
new("ver", "BOOKED LATE", "2026-12-04", "2026-12-07 08:00", 1, "NEW", "BOOKED LATE", "LONDON"); new("terms", "BOOKED LATE", "2026-12-04", "2026-12-07 08:00", 1)
new("ver", "DONE ON THE 14TH", "2026-12-14", "2026-12-14 09:00", 1, "NEW", "DONE ON THE 14TH", "LONDON"); new("terms", "DONE ON THE 14TH", "2026-12-14", "2026-12-14 09:00", 1)
new("ver", "DONE IN TOKYO", "2026-12-22", "2026-12-22 01:00", 1, "NEW", "DONE IN TOKYO", "LONDON"); new("terms", "DONE IN TOKYO", "2026-12-22", "2026-12-22 01:00", 1)
change("terms", "AMENDED", "2026-12-10", T10, 2)                                    # the parties change the rate
change("ver", "CANCELLED", "2026-12-01", T10, 2, "CANCELLED", "CANCELLED", "LONDON")   # it should never have been booked
change("ver", "LEFT", "2026-12-10", T10, 2, "QUANTITY 0", "LEFT", "LONDON")         # assigned to another bank
change("ver", "MOVED", "2026-12-10", T10, 2, "NEW", "MOVED", "PARIS")               # to a book of the group's Paris bank
change("terms", "BOND", "2025-05-15", "2026-12-11 10:00", 2)                        # its day count was entered wrongly
new("csa", "LONDON", "2020-01-01", "2020-01-01 09:00", "EUR_ESTR"); new("csa", "PARIS", "2020-01-01", "2020-01-01 09:00", "EUR_ESTR")
change("csa", "LONDON", "2026-12-01", "2026-12-10 09:00", "USD_SOFR")               # new collateral terms from the 1st, entered on the 10th

e, u, L, P = "EUR_ESTR", "USD_SOFR", "LONDON", "PARIS"
WANT = {    # trade: version, terms' version, book, CSA
    ("4 December, as first run", "2026-12-04", "2026-12-04 22:00"): {"AMENDED": (1, 1, L, e), "CANCELLED": (1, 1, L, e), "LEFT": (1, 1, L, e), "MOVED": (1, 1, L, e), "HOLDS A BOND": (1, 1, L, e)},
    ("4 December, run again on the 14th", "2026-12-04", "2026-12-14 12:00"): {"AMENDED": (1, 1, L, u), "LEFT": (1, 1, L, u), "MOVED": (1, 1, L, u), "HOLDS A BOND": (1, 2, L, u), "BOOKED LATE": (1, 1, L, u)},
    ("10 December, at noon", "2026-12-10", "2026-12-10 12:00"): {"AMENDED": (1, 1, L, u), "CANCELLED": (1, 1, L, u), "LEFT": (1, 1, L, u), "MOVED": (1, 1, L, u), "HOLDS A BOND": (1, 1, L, u), "BOOKED LATE": (1, 1, L, u)},
    ("10 December, at the close", "2026-12-10", "2026-12-10 22:00"): {"AMENDED": (1, 2, L, u), "LEFT": (2, 1, L, u), "MOVED": (2, 1, P, e), "HOLDS A BOND": (1, 1, L, u), "BOOKED LATE": (1, 1, L, u)},
    ("21 December, New York's close", "2026-12-21", "2026-12-22 04:30"): {"AMENDED": (1, 2, L, u), "LEFT": (2, 1, L, u), "MOVED": (2, 1, P, e), "HOLDS A BOND": (1, 2, L, u), "BOOKED LATE": (1, 1, L, u), "DONE ON THE 14TH": (1, 1, L, u)}}
TWO = "SELECT * FROM {t} WHERE from_z <= DATE '{d}' AND thru_z > DATE '{d}' AND in_z <= TIMESTAMP '{a}' AND out_z > TIMESTAMP '{a}'"
ONE = "SELECT * FROM {t} WHERE in_z <= TIMESTAMP '{a}' QUALIFY row_number() OVER (PARTITION BY {k} ORDER BY in_z DESC, from_z DESC) = 1"
for name, rule in (("one time", ONE), ("two dates", TWO)):
    print("\n==== " + name)
    for (v, d, a), want in WANT.items():
        q = lambda t, k: rule.format(t=t, k=k, d=d, a=a)
        got = {r[0]: r[1:] for r in c.execute("SELECT v.trade, v.n, t.n, v.book, s.csa FROM (%s) v LEFT JOIN (%s) t USING (instrument) LEFT JOIN (%s) s ON s.book = v.book WHERE v.status <> 'CANCELLED'"
                                              % (q("ver", "trade"), q("terms", "instrument"), q("csa", "book"))).fetchall()}
        bad = ["%s: %s, should be %s" % (t, got.get(t, "absent"), want.get(t, "absent")) for t in sorted(set(got) | set(want)) if got.get(t) != want.get(t)]
        print("%-36s %d trades, %d read wrongly%s" % (v, len(want), len(bad), "".join("\n      " + b for b in bad)))
