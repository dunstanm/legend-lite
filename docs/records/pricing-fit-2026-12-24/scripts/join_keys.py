# Join keys compared: one long string name, one integer, two strings, four strings, two integers, an ENUM (DuckDB),
# and a name mapped to an integer through a small table. Same rows, same answers, each engine.
import sys, time, os, sqlite3, duckdb
S = os.path.dirname(os.path.abspath(__file__))
N_FACT, N_DELTA = int(float(sys.argv[1])), int(float(sys.argv[2]))
engines = sys.argv[3].split(',')
CURVES, PILLARS, QUOTES = 200, 50, 20   # 10,000 parameters; each moved by 20 quotes

d = duckdb.connect()
d.execute(f"""
create table param as
select c * 100000 + k as id, c as curve_no, k,
       'CCY' || lpad((c % 20)::varchar, 2, '0') as asset, 'IDX' || lpad((c // 20)::varchar, 2, '0') as cls,
       'CCY' || lpad((c % 20)::varchar, 2, '0') || '_IDX' || lpad((c // 20)::varchar, 2, '0') as curve_id,
       (k * 3)::varchar || 'M' as pillar
from range({CURVES}) t(c), range(1, {PILLARS + 1}) u(k);
alter table param add column name varchar;
update param set name = 'MP~IR~' || curve_id || '~ZERO@' || pillar;
create table fact as select p.*, (random() * 2 - 1) as v from (select (random() * {CURVES * PILLARS})::int % {CURVES * PILLARS} as r from range({N_FACT})) x
  join (select row_number() over () - 1 as r, * exclude (r) from (select 0 as r, * from param)) p using (r);
create table delta as select p.*, (random() * 2 - 1) as v from (select (random() * {CURVES * PILLARS})::int % {CURVES * PILLARS} as r from range({N_DELTA})) x
  join (select row_number() over () - 1 as r, * exclude (r) from (select 0 as r, * from param)) p using (r);
create table jac as select p.*, 'MD~IR~' || p.curve_id || '~SWAP@' || (q * 3)::varchar || 'M' as quote, p.curve_no * 100000 + q as quote_id, random() as moves
  from param p, range(1, {QUOTES + 1}) t(q);
""")
KEYS = {
  'A one string name':   ['name'],
  'B one integer':       ['id'],
  'C two strings':       ['curve_id', 'pillar'],
  'C4 four strings':     ['asset', 'cls', 'pillar', 'k_s'],
  'D two integers':      ['curve_no', 'k'],
}
d.execute("alter table param add column k_s varchar; update param set k_s = 'K' || k::varchar")
for t in ('fact', 'delta', 'jac'):
    d.execute(f"alter table {t} add column k_s varchar; update {t} set k_s = 'K' || k::varchar")
# C4's four strings must make a key: asset, cls, pillar are (curve, pillar); k_s repeats the pillar (a fourth slot)
def tables(variant):
    cols = KEYS[variant]
    tag = variant.split()[0]
    return tag, cols, {
        f'dim_{tag}': f"select {', '.join(cols)}, curve_no as grp, k * 0.01 as w from param",
        f'fact_{tag}': f"select {', '.join(cols)}, v from fact",
        f'delta_{tag}': f"select {', '.join(cols)}, v from delta",
        f'jac_{tag}': f"select {', '.join(cols)}, {'quote_id' if tag in 'BD' else 'quote'} as q, moves from jac",
    }
def queries(tag, cols):
    on = lambda a, b: ' and '.join(f'{a}.{c} = {b}.{c}' for c in cols)
    return {
      'Q1 look up 10k params': f"select d.grp, sum(f.v * d.w) from fact_{tag} f join dim_{tag} d on {on('f','d')} group by d.grp",
      'Q2 group by the key':   f"select {', '.join(cols)}, sum(v) from fact_{tag} group by {', '.join(cols)}",
      'Q3 deltas x Jacobian':  f"select j.q, sum(x.v * j.moves) from delta_{tag} x join jac_{tag} j on {on('x','j')} group by j.q",
    }
def best(run, n=3):
    ts = []
    for _ in range(n):
        t = time.perf_counter(); out = run(); ts.append((time.perf_counter() - t) * 1000)
    return min(ts), out
rows = []
def report(engine, variant, q, ms, check):
    rows.append((engine, variant, q, ms)); print(f"{engine:22} {variant:20} {q:24} {ms:9.1f} ms   check {check}", flush=True)

for variant in KEYS:
    tag, cols, defs = tables(variant)
    for name, sql in defs.items(): d.execute(f"create table {name} as {sql}")
# the ENUM and the mapped name, DuckDB's
d.execute("create type pname as enum (select name from param order by name)")
for t in ('dim', 'fact', 'delta', 'jac'):
    d.execute(f"create table {t}_E as select name::pname as name, * exclude (name) from {t}_A")
d.execute("create table name_map as select name, id from param")

if 'duckdb' in engines or 'duckdb1' in engines:
    for threads, label in ((None, 'duckdb 2.0 (14 threads)'), (1, 'duckdb 2.0 (1 thread)')):
        if (threads is None and 'duckdb' not in engines) or (threads == 1 and 'duckdb1' not in engines): continue
        d.execute(f"set threads = {threads or 14}")
        for variant in list(KEYS) + ['E an ENUM name', 'F name mapped to int']:
            if variant.startswith('E'): tag, cols = 'E', ['name']
            elif variant.startswith('F'): tag, cols = 'A', ['name']
            else: tag, cols, _ = tables(variant)
            qs = queries(tag, cols)
            if variant.startswith('F'):
                qs = {'Q1 look up 10k params': "select d.grp, sum(f.v * d.w) from (select m.id, f.v from fact_A f join name_map m on m.name = f.name) f join dim_B d on d.id = f.id group by d.grp",
                      'Q3 deltas x Jacobian': "select j.q, sum(x.v * j.moves) from (select m.id, x.v from delta_A x join name_map m on m.name = x.name) x join jac_B j on j.id = x.id group by j.q"}
            for q, sql in qs.items():
                ms, out = best(lambda: d.execute(f"select count(*), sum(s) from ({sql.replace('sum(', 'sum(', 1)}) t(" + ("a,s" if q != 'Q2 group by the key' else ','.join(f'c{i}' for i in range(len(cols))) + ',s') + ")").fetchone())
                report(label, variant, q, ms, f"{out[0]} {out[1]:.3f}")
        if threads is None:
            for tag in ('A', 'B', 'C', 'C4', 'D', 'E'):
                kb = d.execute(f"select sum(estimated_size) from duckdb_tables() where table_name in ('fact_{tag}')").fetchone()[0]
                print(f"   size fact_{tag}: {kb/1e6:.1f} MB (estimated)")

if 'sqlite' in engines:
    s = sqlite3.connect(':memory:')
    for variant in KEYS:
        tag, cols, defs = tables(variant)
        for name in defs:
            cur = d.execute(f"select * from {name}")
            names = [c[0] for c in cur.description]
            s.execute(f"create table {name} ({', '.join(names)})")
            while True:
                chunk = [tuple(float(x) if type(x).__name__ == "Decimal" else x for x in r) for r in cur.fetchmany(200000)]
                if not chunk: break
                s.executemany(f"insert into {name} values ({','.join('?' * len(names))})", chunk)
        s.execute(f"create unique index i_dim_{tag} on dim_{tag} ({', '.join(cols)})"); s.execute(f"create index i_jac_{tag} on jac_{tag} ({', '.join(cols)})")
        s.execute('analyze')
        for q, sql in queries(tag, cols).items():
            ms, out = best(lambda: s.execute(f"select count(*) from ({sql})").fetchone(), 2)
            report(f'sqlite {sqlite3.sqlite_version}', variant, q, ms, out[0])

if 'postgres' in engines:
    import psycopg
    pg = psycopg.connect(os.environ['PG_DSN'], autocommit=True)
    pg.execute("set max_parallel_workers_per_gather = 4; set work_mem = '1GB'")
    for variant in KEYS:
        tag, cols, defs = tables(variant)
        for name in defs:
            path = f"{S}/{name}.csv"
            d.execute(f"copy {name} to '{path}' (header false)")
            types = d.execute(f"describe {name}").fetchall()
            pg.execute(f"drop table if exists {name}"); pg.execute(f"create table {name} ({', '.join(c[0] + ' ' + ('text' if c[1] == 'VARCHAR' else 'double precision' if c[1] in ('DOUBLE', 'DECIMAL(13,2)') or c[1].startswith('DEC') else 'bigint') for c in types)})")
            pg.execute(f"copy {name} from '{path}' (format csv)"); os.remove(path)
        pg.execute(f"create unique index on dim_{tag} ({', '.join(cols)})"); pg.execute(f"create index on jac_{tag} ({', '.join(cols)})")
        for name in defs: pg.execute(f"analyze {name}")
        for q, sql in queries(tag, cols).items():
            ms, out = best(lambda: pg.execute(f"select count(*) from ({sql}) t").fetchone(), 2)
            report('postgres', variant, q, ms, out[0])
import json; json.dump(rows, open(f"{S}/results_{'_'.join(engines)}.json", 'w'))
