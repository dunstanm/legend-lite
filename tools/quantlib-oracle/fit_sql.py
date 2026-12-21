"""THE NON-LOCAL FITTER, AS ONE SQL STATEMENT (Spark's dialect; README.md).

A case of cases/*.json is a set of equations in the knots of several curves at once (snap.py). This writes the
statement that solves them by Newton's method, every quote scenario in the same statement:

  recursive   WITH RECURSIVE, one Newton round a level, each scenario stopping when its last step is under the
              tolerance (or at the round cap);
  static N    N Newton rounds written one after another, no recursion at all.

The state is ONE ROW a scenario, the knots held in an array, and a round is array arithmetic on that row: the
equations and their Jacobian from the array of terms, and a Gauss-Jordan elimination over the pivots. So a round holds
no aggregate, no window and no sort over the rows of the recursion, which Spark and Databricks refuse there. The
solver's text does not grow with the number of knots; the case's terms and quotes are written in as literals.
"""
import json
import sys


def lit(v):
    return repr(float(v)) + "D"


def arr(xs, kind="DOUBLE"):
    if kind == "INT":
        return "array(" + ", ".join(str(int(v)) for v in xs) + ")"
    return "array(" + ", ".join(lit(v) for v in xs) + ")"


def step(n, src, where=""):
    """One Newton round over the rows of src (s, it, x, err): (s, it + 1, the new knots, the largest step). Each
    stage is its own derived table, innermost first: a stage reads the one beneath it by column (Spark's analyzer
    gives up on six rounds of same-select aliases reading each other)."""
    return f"""SELECT s, it + 1 AS it,
    transform(x, (v, c) -> if(c = 0, 0D, v + dz[greatest(c - 1, 0)])) AS x,
    aggregate(dz, 0D, (a, v) -> greatest(a, abs(v))) AS err
  FROM (SELECT s, it, x, transform(gj, row -> row[{n}]) AS dz
  FROM (SELECT s, it, x,
      aggregate(sequence(0, {n - 1}), m0, (m, p) -> transform(m, (row, r) ->
        if(r = p, transform(row, v -> v / m[p][p]),
                  transform(row, (v, c) -> v - row[p] / m[p][p] * m[p][c])))) AS gj
  FROM (SELECT s, it, x,
      transform(sequence(0, {n - 1}), i -> concat(
        transform(sequence(1, {n}), c -> aggregate(filter(ev, t -> t.i = i), 0D,
          (a, t) -> a + t.e * aggregate(zip_with(t.j, t.w, (jj, ww) -> if(jj = c, ww, 0D)), 0D, (b, v) -> b + v))),
        array(-(k0[i] + k1[i] * q[i] + aggregate(filter(ev, t -> t.i = i), 0D, (a, t) -> a + t.e))))) AS m0
  FROM (SELECT st.s, st.it, st.x, sc.q, kk.k0, kk.k1,
      transform(tm.tm, t -> named_struct('i', t.i, 'j', t.j, 'w', t.w,
        'e', (t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * st.x[jj]), 0D, (a, v) -> a + v)))) AS ev
    FROM {src} st JOIN sc ON sc.s = st.s CROSS JOIN tm CROSS JOIN kk{where}) s1) s2) s3) s4"""


def statement(case, mode, rounds=None, tolerance=1e-13, cap=40):
    n = case["unknowns"]
    assert n == case["instruments"], "the solver is for as many instruments as knots"
    x0 = [0.0] + [0.03 * t for ts in case["knot_times"] for t in ts[1:]]
    terms = ",\n  ".join(f"({i}, {lit(c0)}, {lit(c1)}, {arr([j for j, _ in w], 'INT')}, {arr([v for _, v in w])})"
                         for i, c0, c1, w in case["terms"])
    scen = ",\n  ".join(f"({k}, {arr(s['quotes'])})" for k, s in enumerate(case["scenarios"]))
    data = f"""terms(i, c0, c1, j, w) AS (VALUES
  {terms}),
tm AS (SELECT collect_list(named_struct('i', i, 'c0', c0, 'c1', c1, 'j', j, 'w', w)) AS tm FROM terms),
kk AS (SELECT {arr(case['k0'])} AS k0, {arr(case['k1'])} AS k1, {arr(x0)} AS x0),
sc(s, q) AS (VALUES
  {scen})"""
    seed = "SELECT sc.s AS s, 0 AS it, kk.x0 AS x, CAST(1 AS DOUBLE) AS err FROM sc CROSS JOIN kk"
    if mode == "recursive":
        solver = f"""fit(s, it, x, err) MAX RECURSION LEVEL {cap + 5} AS (
  {seed}
  UNION ALL
  {step(n, 'fit', f' WHERE st.err > {tolerance!r} AND st.it < {cap}')}
)
SELECT s, max(it) AS rounds, max_by(err, it) AS err, max_by(x, it) AS x FROM fit GROUP BY s ORDER BY s"""
        return "WITH RECURSIVE\n" + data + ",\n" + solver, len(solver)
    chain = [f"r0 AS ({seed})"] + [f"r{k} AS (\n  {step(n, f'r{k - 1}')})" for k in range(1, rounds + 1)]
    solver = ",\n".join(chain) + f"\nSELECT s, it AS rounds, err, x FROM r{rounds} ORDER BY s"
    return "WITH\n" + data + ",\n" + solver, len(solver)


if __name__ == "__main__":
    case = json.load(open(sys.argv[1]))
    mode = sys.argv[2]
    sql, solver_chars = statement(case, mode, int(sys.argv[3]) if mode == "static" else None)
    sys.stdout.write(sql)
    sys.stderr.write(f"{case['case']} {mode}: {len(sql)} characters, the solver {solver_chars}\n")
