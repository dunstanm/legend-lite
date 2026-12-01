"""Pure-stdlib linear algebra, regularized least squares, and ALM-SSN QP solvers.

Provides shared LU factorization, linear inequality/equality constraints,
quadratic regularization penalties, Augmented Lagrangian + Semismooth Newton
(ALM-SSN) quadratic programming, and implicit KKT active-set sensitivity
differentiation for calibration across curves, vol clocks, and surfaces.
"""

from __future__ import annotations

import math
import sys
from collections.abc import Mapping, Sequence
from dataclasses import dataclass


def _require_finite(val: float, name: str) -> float:
    if isinstance(val, bool) or not isinstance(val, (int, float)):
        raise TypeError(f"{name} must be numeric, got {type(val).__name__}")
    fval = float(val)
    if not math.isfinite(fval):
        raise ValueError(f"{name} must be finite, got {val!r}")
    return fval


def lu_factor(mat: Sequence[Sequence[float]], label: str = "matrix") -> tuple[list[list[float]], list[int]]:
    """Compute partial-pivoting LU factorization ``(lu, piv)`` for a square matrix."""
    n = len(mat)
    if n == 0:
        raise ValueError(f"Cannot factor empty square matrix {label!r}")
    lu: list[list[float]] = []
    for r_idx, row in enumerate(mat):
        if len(row) != n:
            raise ValueError(f"Expected square {n}x{n} matrix for {label!r}, got row {r_idx} of length {len(row)}")
        lu.append([_require_finite(v, f"{label}[{r_idx},{c_idx}]") for c_idx, v in enumerate(row)])
    piv = list(range(n))
    # a pivot is zero RELATIVE to the row and the column it stands in: below n * eps * (the smaller of the largest
    # entry of its row and of its column, in the matrix as given), the rounding of the elimination itself. An absolute
    # floor would refuse a well-conditioned matrix of small entries (a Jacobian in other units) and accept a
    # rank-deficient one of large entries, whose leftover pivot is rounding noise far above the floor. One scale for
    # the whole matrix would refuse a regular system whose rows or columns differ in scale: a KKT matrix
    # [[H, A'], [A, 0]] with a large H has a last pivot near A H^-1 A', small against H and not against A.
    row_scale = [max(abs(v) for v in row) for row in lu]
    col_scale = [max(abs(lu[r][c]) for r in range(n)) for c in range(n)]
    for col in range(n):
        best = max(range(col, n), key=lambda r: abs(lu[r][col]))
        scale = min(row_scale[piv[best]], col_scale[col])
        if not math.isfinite(lu[best][col]) or abs(lu[best][col]) <= n * sys.float_info.epsilon * scale:
            raise RuntimeError(
                f"Singular matrix while factoring {label!r} at column {col}: pivot {abs(lu[best][col]):.3e} against "
                f"entries up to {scale:.3e} in its row and column"
            )
        if best != col:
            lu[col], lu[best] = lu[best], lu[col]
            piv[col], piv[best] = piv[best], piv[col]
        diag = lu[col][col]
        for r in range(col + 1, n):
            lu[r][col] /= diag
            fac = lu[r][col]
            for c in range(col + 1, n):
                lu[r][c] -= fac * lu[col][c]
    return lu, piv


def lu_solve(lu: Sequence[Sequence[float]], piv: Sequence[int], rhs: Sequence[float]) -> list[float]:
    """Solve ``A x = rhs`` given ``lu_factor(A)`` output ``(lu, piv)``."""
    n = len(lu)
    if len(rhs) != n or len(piv) != n:
        raise ValueError(f"lu_solve dimension mismatch: n={n}, len(piv)={len(piv)}, len(rhs)={len(rhs)}")
    y = [_require_finite(rhs[piv[i]], f"rhs[{i}]") for i in range(n)]
    for i in range(n):
        s = y[i]
        row_i = lu[i]
        for j in range(i):
            s -= row_i[j] * y[j]
        y[i] = s
    x = [0.0] * n
    for i in range(n - 1, -1, -1):
        s = y[i]
        row_i = lu[i]
        for j in range(i + 1, n):
            s -= row_i[j] * x[j]
        x[i] = _require_finite(s / row_i[i], f"lu_solve[{i}]")
    return x


def solve_linear_system(mat: Sequence[Sequence[float]], rhs: Sequence[float], label: str = "linear") -> list[float]:
    """Factor and solve square linear system ``mat @ x = rhs``."""
    lu, piv = lu_factor(mat, label=label)
    return lu_solve(lu, piv, rhs)


def _normalize_matrix(
    rows: Sequence[Sequence[float]], name: str, *, expected_cols: int | None = None
) -> tuple[tuple[tuple[float, ...], ...], int | None]:
    if not rows:
        return (), expected_cols
    cols = expected_cols if expected_cols is not None else len(rows[0])
    if cols <= 0:
        raise ValueError(f"{name} rows must have at least 1 column")
    out: list[tuple[float, ...]] = []
    for i, row in enumerate(rows):
        if len(row) != cols:
            raise ValueError(f"{name} row {i} has length {len(row)}, expected {cols}")
        out.append(tuple(_require_finite(v, f"{name}[{i},{j}]") for j, v in enumerate(row)))
    return tuple(out), cols


@dataclass(frozen=True)
class LinearConstraint:
    """Linear inequality (``A_ineq @ x <= u_ineq``) and equality (``A_eq @ x == b_eq``) constraints."""

    A_ineq: tuple[tuple[float, ...], ...] = ()
    u_ineq: tuple[float, ...] = ()
    A_eq: tuple[tuple[float, ...], ...] = ()
    b_eq: tuple[float, ...] = ()
    names: tuple[str, ...] = ()

    def __post_init__(self) -> None:
        a_in, cols_in = _normalize_matrix(self.A_ineq, "A_ineq")
        u_in = tuple(_require_finite(v, f"u_ineq[{i}]") for i, v in enumerate(self.u_ineq))
        if len(a_in) != len(u_in):
            raise ValueError(f"len(A_ineq) ({len(a_in)}) != len(u_ineq) ({len(u_in)})")
        a_eq, _ = _normalize_matrix(self.A_eq, "A_eq", expected_cols=cols_in)
        b_eq = tuple(_require_finite(v, f"b_eq[{i}]") for i, v in enumerate(self.b_eq))
        if len(a_eq) != len(b_eq):
            raise ValueError(f"len(A_eq) ({len(a_eq)}) != len(b_eq) ({len(b_eq)})")
        total_rows = len(a_in) + len(a_eq)
        if self.names and len(self.names) != total_rows:
            raise ValueError(f"len(names) ({len(self.names)}) must match A_ineq + A_eq ({total_rows})")
        object.__setattr__(self, "A_ineq", a_in)
        object.__setattr__(self, "u_ineq", u_in)
        object.__setattr__(self, "A_eq", a_eq)
        object.__setattr__(self, "b_eq", b_eq)
        object.__setattr__(self, "names", tuple(self.names))

    @property
    def dim(self) -> int:
        """Parameter dimension implied by rows, or ``0`` if unconstrained."""
        if self.A_ineq:
            return len(self.A_ineq[0])
        if self.A_eq:
            return len(self.A_eq[0])
        return 0

    @property
    def is_empty(self) -> bool:
        """True when neither inequality nor equality rows are present."""
        return not self.A_ineq and not self.A_eq

    @classmethod
    def box_bounds(
        cls,
        dim: int,
        lower: Mapping[int, float] | Sequence[float | None] | None = None,
        upper: Mapping[int, float] | Sequence[float | None] | None = None,
        *,
        name_prefix: str = "bound",
    ) -> LinearConstraint:
        """Build per-coordinate box constraints ``lower[i] <= x[i] <= upper[i]``."""
        if isinstance(dim, bool) or not isinstance(dim, int) or dim < 1:
            raise ValueError(f"dim must be a positive integer, got {dim!r}")
        rows: list[tuple[float, ...]] = []
        rhs: list[float] = []
        names: list[str] = []

        def _iter_bounds(spec: Mapping[int, float] | Sequence[float | None] | None) -> list[tuple[int, float]]:
            if spec is None:
                return []
            if isinstance(spec, Mapping):
                items = sorted((int(k), _require_finite(v, f"{name_prefix}[{k}]")) for k, v in spec.items())
            else:
                if len(spec) != dim:
                    raise ValueError(f"Sequence bound length {len(spec)} != dim={dim}")
                items = [(i, _require_finite(v, f"{name_prefix}[{i}]")) for i, v in enumerate(spec) if v is not None]
            for idx, _ in items:
                if idx < 0 or idx >= dim:
                    raise ValueError(f"Bound index {idx} out of range [0, {dim})")
            return items

        lo_map = dict(_iter_bounds(lower))
        hi_map = dict(_iter_bounds(upper))
        for idx in sorted(set(lo_map) & set(hi_map)):
            if lo_map[idx] > hi_map[idx]:
                raise ValueError(f"Inconsistent box bounds on index {idx}: lower={lo_map[idx]} > upper={hi_map[idx]}")

        for idx, lo in lo_map.items():
            row = [0.0] * dim
            row[idx] = -1.0
            rows.append(tuple(row))
            rhs.append(-lo)
            names.append(f"{name_prefix}_lo[{idx}]")
        for idx, hi in hi_map.items():
            row = [0.0] * dim
            row[idx] = 1.0
            rows.append(tuple(row))
            rhs.append(hi)
            names.append(f"{name_prefix}_hi[{idx}]")
        return cls(A_ineq=tuple(rows), u_ineq=tuple(rhs), names=tuple(names))

    @classmethod
    def non_negative(
        cls,
        dim: int,
        indices: Sequence[int] | None = None,
        *,
        name_prefix: str = "nonneg",
    ) -> LinearConstraint:
        """Build ``x[i] >= 0`` inequalities across all coordinates or ``indices``."""
        if isinstance(dim, bool) or not isinstance(dim, int) or dim < 1:
            raise ValueError(f"dim must be a positive integer, got {dim!r}")
        idxs = list(range(dim)) if indices is None else list(indices)
        return cls.box_bounds(dim, lower={i: 0.0 for i in idxs}, name_prefix=name_prefix)

    def shift_columns(self, offset: int, total_dim: int) -> LinearConstraint:
        """Zero-pad constraint columns into a larger ``total_dim`` block vector at ``offset``."""
        if offset < 0 or total_dim < 1:
            raise ValueError(f"Invalid shift_columns(offset={offset}, total_dim={total_dim})")
        if self.is_empty:
            return LinearConstraint()
        cur_dim = self.dim
        if offset + cur_dim > total_dim:
            raise ValueError(f"offset ({offset}) + cur_dim ({cur_dim}) exceeds total_dim ({total_dim})")
        right = total_dim - offset - cur_dim
        prefix = (0.0,) * offset
        suffix = (0.0,) * right
        return LinearConstraint(
            A_ineq=tuple(prefix + r + suffix for r in self.A_ineq),
            u_ineq=self.u_ineq,
            A_eq=tuple(prefix + r + suffix for r in self.A_eq),
            b_eq=self.b_eq,
            names=self.names,
        )


def merge_constraints(constraints: Sequence[LinearConstraint], dim: int) -> LinearConstraint:
    """Concatenate compatible :class:`LinearConstraint` instances into one constraint bundle."""
    if dim < 0:
        raise ValueError(f"dim must be non-negative, got {dim}")
    a_in: list[tuple[float, ...]] = []
    u_in: list[float] = []
    a_eq: list[tuple[float, ...]] = []
    b_eq: list[float] = []
    ineq_names: list[str] = []
    eq_names: list[str] = []
    for c_idx, con in enumerate(constraints):
        if con.is_empty:
            continue
        if con.dim != dim:
            raise ValueError(f"Constraint[{c_idx}] has dim={con.dim}, expected {dim}")
        n_in = len(con.A_ineq)
        n_eq = len(con.A_eq)
        a_in.extend(con.A_ineq)
        u_in.extend(con.u_ineq)
        a_eq.extend(con.A_eq)
        b_eq.extend(con.b_eq)
        if con.names:
            ineq_names.extend(con.names[:n_in])
            eq_names.extend(con.names[n_in:])
        else:
            ineq_names.extend(f"ineq_{c_idx}_{i}" for i in range(n_in))
            eq_names.extend(f"eq_{c_idx}_{i}" for i in range(n_eq))
    return LinearConstraint(
        A_ineq=tuple(a_in),
        u_ineq=tuple(u_in),
        A_eq=tuple(a_eq),
        b_eq=tuple(b_eq),
        names=tuple(ineq_names + eq_names),
    )


@dataclass(frozen=True)
class QuadraticPenalty:
    """Quadratic Tikhonov / smoothness penalty ``0.5 * weight * ||R @ x - target||_2^2``."""

    R: tuple[tuple[float, ...], ...]
    target: tuple[float, ...] = ()
    weight: float = 1.0
    name: str = "penalty"

    def __post_init__(self) -> None:
        w = _require_finite(self.weight, "QuadraticPenalty.weight")
        if w < 0.0:
            raise ValueError(f"QuadraticPenalty.weight must be >= 0, got {w}")
        r_mat, _ = _normalize_matrix(self.R, "QuadraticPenalty.R")
        if not self.target and r_mat:
            t_vec = (0.0,) * len(r_mat)
        else:
            t_vec = tuple(_require_finite(v, f"target[{i}]") for i, v in enumerate(self.target))
        if len(r_mat) != len(t_vec):
            raise ValueError(f"len(R) ({len(r_mat)}) != len(target) ({len(t_vec)})")
        object.__setattr__(self, "R", r_mat)
        object.__setattr__(self, "target", t_vec)
        object.__setattr__(self, "weight", w)

    @property
    def dim(self) -> int:
        """Parameter dimension implied by ``R``, or ``0`` if empty."""
        return len(self.R[0]) if self.R else 0

    @classmethod
    def second_difference_penalty(
        cls,
        dim: int,
        weight: float,
        *,
        indices: Sequence[int] | None = None,
        knot_times: Sequence[float] | None = None,
        name: str = "smoothness",
    ) -> QuadraticPenalty:
        """Build uniform-step or non-uniform time-divided 2nd-difference smoothness penalty."""
        if isinstance(dim, bool) or not isinstance(dim, int) or dim < 1:
            raise ValueError(f"dim must be a positive integer, got {dim!r}")
        idxs = list(range(dim)) if indices is None else list(indices)
        if any(i < 0 or i >= dim for i in idxs):
            raise ValueError(f"Smoothness indices {idxs} out of range [0, {dim})")
        if len(idxs) < 3:
            raise ValueError(f"second_difference_penalty requires >= 3 indices, got {len(idxs)}")
        if knot_times is not None:
            if len(knot_times) != len(idxs):
                raise ValueError(f"len(knot_times) ({len(knot_times)}) != len(indices) ({len(idxs)})")
            times = [_require_finite(t, f"knot_times[{k}]") for k, t in enumerate(knot_times)]
            for k in range(1, len(times)):
                if times[k] <= times[k - 1]:
                    raise ValueError(f"knot_times must be strictly increasing, got {times}")
        else:
            times = [float(k) for k in range(len(idxs))]

        rows: list[tuple[float, ...]] = []
        for k in range(1, len(idxs) - 1):
            dt_l = times[k] - times[k - 1]
            dt_r = times[k + 1] - times[k]
            dt_tot = times[k + 1] - times[k - 1]
            c_l = 2.0 / (dt_l * dt_tot)
            c_m = -2.0 * (1.0 / dt_l + 1.0 / dt_r) / dt_tot
            c_r = 2.0 / (dt_r * dt_tot)
            row = [0.0] * dim
            row[idxs[k - 1]] = c_l
            row[idxs[k]] = c_m
            row[idxs[k + 1]] = c_r
            rows.append(tuple(row))
        return cls(R=tuple(rows), target=(0.0,) * len(rows), weight=weight, name=name)

    @classmethod
    def ridge_penalty(
        cls,
        dim: int,
        weight: float,
        *,
        target: Sequence[float] | None = None,
        indices: Sequence[int] | None = None,
        name: str = "ridge",
    ) -> QuadraticPenalty:
        """Build diagonal ridge penalty ``0.5 * weight * sum_{i in indices} (x[i] - target[i])^2``."""
        if isinstance(dim, bool) or not isinstance(dim, int) or dim < 1:
            raise ValueError(f"dim must be a positive integer, got {dim!r}")
        idxs = list(range(dim)) if indices is None else list(indices)
        if any(i < 0 or i >= dim for i in idxs):
            raise ValueError(f"Ridge indices {idxs} out of range [0, {dim})")
        if target is None:
            t_vals = [0.0] * len(idxs)
        else:
            if len(target) != len(idxs):
                raise ValueError(f"len(target) ({len(target)}) != len(indices) ({len(idxs)})")
            t_vals = [_require_finite(v, f"target[{k}]") for k, v in enumerate(target)]
        rows: list[tuple[float, ...]] = []
        for idx in idxs:
            row = [0.0] * dim
            row[idx] = 1.0
            rows.append(tuple(row))
        return cls(R=tuple(rows), target=tuple(t_vals), weight=weight, name=name)

    def shift_columns(self, offset: int, total_dim: int) -> QuadraticPenalty:
        """Zero-pad penalty columns into a larger ``total_dim`` block vector at ``offset``."""
        if offset < 0 or total_dim < 1:
            raise ValueError(f"Invalid shift_columns(offset={offset}, total_dim={total_dim})")
        if not self.R:
            return QuadraticPenalty(R=(), target=(), weight=self.weight, name=self.name)
        cur_dim = self.dim
        if offset + cur_dim > total_dim:
            raise ValueError(f"offset ({offset}) + cur_dim ({cur_dim}) exceeds total_dim ({total_dim})")
        right = total_dim - offset - cur_dim
        prefix = (0.0,) * offset
        suffix = (0.0,) * right
        return QuadraticPenalty(
            R=tuple(prefix + r + suffix for r in self.R),
            target=self.target,
            weight=self.weight,
            name=self.name,
        )


@dataclass(frozen=True)
class QpSolution:
    """Primal-dual solution and active-set certificate returned by :func:`solve_qp_alm_ssn`."""

    x: tuple[float, ...]
    dual_ineq: tuple[float, ...]
    dual_eq: tuple[float, ...]
    active_mask: tuple[bool, ...]
    primal_resid: float
    dual_resid: float
    outer_iters: int


def _matvec(mat: Sequence[Sequence[float]], vec: Sequence[float]) -> list[float]:
    return [sum(row[j] * vec[j] for j in range(len(vec))) for row in mat]


def accumulate_normal_equations(
    jac: Sequence[Sequence[float]],
    residuals: Sequence[float],
    *,
    weights: Sequence[float] | None = None,
    penalties: Sequence[QuadraticPenalty] = (),
    damping: float = 1e-12,
    params: Sequence[float] | None = None,
) -> tuple[list[list[float]], list[float]]:
    """Assemble ``(H, g)`` for ``0.5 * (r + J d)^T W (r + J d) + sum_p 0.5 w_p ||R_p (x + d) - t_p||^2``."""
    m = len(jac)
    if m == 0:
        raise ValueError("Residual Jacobian must have at least 1 row")
    n = len(jac[0])
    if n == 0:
        raise ValueError("Residual Jacobian must have at least 1 column")
    if len(residuals) != m:
        raise ValueError(f"len(residuals) ({len(residuals)}) != len(jac) ({m})")
    damp = _require_finite(damping, "damping")
    if damp < 0.0:
        raise ValueError(f"damping must be >= 0, got {damping!r}")
    if weights is None:
        w_vec = [1.0] * m
    else:
        if len(weights) != m:
            raise ValueError(f"len(weights) ({len(weights)}) != len(residuals) ({m})")
        w_vec = [_require_finite(w, f"weights[{i}]") for i, w in enumerate(weights)]
        for i, w in enumerate(w_vec):
            if w < 0.0:
                raise ValueError(f"weights[{i}] must be >= 0, got {w}")
    theta = [0.0] * n if params is None else [_require_finite(v, f"params[{i}]") for i, v in enumerate(params)]
    if len(theta) != n:
        raise ValueError(f"len(params) ({len(theta)}) != n ({n})")

    h_mat = [[(damp if i == j else 0.0) for j in range(n)] for i in range(n)]
    g_vec = [0.0] * n

    for row_idx in range(m):
        j_row = jac[row_idx]
        if len(j_row) != n:
            raise ValueError(f"Jacobian row {row_idx} has length {len(j_row)}, expected {n}")
        r_i = _require_finite(residuals[row_idx], f"residuals[{row_idx}]")
        w_i = w_vec[row_idx]
        if w_i == 0.0:
            continue
        for c1 in range(n):
            jv1 = _require_finite(j_row[c1], f"jac[{row_idx},{c1}]")
            g_vec[c1] += w_i * jv1 * r_i
            for c2 in range(c1, n):
                val = w_i * jv1 * _require_finite(j_row[c2], f"jac[{row_idx},{c2}]")
                h_mat[c1][c2] += val
                if c1 != c2:
                    h_mat[c2][c1] += val

    for pen in penalties:
        if not pen.R or pen.weight == 0.0:
            continue
        if pen.dim != n:
            raise ValueError(f"Penalty {pen.name!r} dim ({pen.dim}) != n ({n})")
        pw = pen.weight
        for r_row, t_val in zip(pen.R, pen.target):
            err = sum(r_row[c] * theta[c] for c in range(n)) - t_val
            for c1 in range(n):
                rc1 = r_row[c1]
                if rc1 == 0.0:
                    continue
                g_vec[c1] += pw * rc1 * err
                for c2 in range(c1, n):
                    rc2 = r_row[c2]
                    if rc2 == 0.0:
                        continue
                    val = pw * rc1 * rc2
                    h_mat[c1][c2] += val
                    if c1 != c2:
                        h_mat[c2][c1] += val
    return h_mat, g_vec


def solve_regularized_ls(
    jac: Sequence[Sequence[float]],
    residuals: Sequence[float],
    *,
    weights: Sequence[float] | None = None,
    penalties: Sequence[QuadraticPenalty] = (),
    damping: float = 1e-12,
    params: Sequence[float] | None = None,
) -> list[float]:
    """Solve one regularized Gauss-Newton normal-equation step ``(H, -g)``."""
    h_mat, g_vec = accumulate_normal_equations(
        jac,
        residuals,
        weights=weights,
        penalties=penalties,
        damping=damping,
        params=params,
    )
    return solve_linear_system(h_mat, [-v for v in g_vec], label="regularized_ls")


def solve_qp_alm_ssn(
    P: Sequence[Sequence[float]],
    q: Sequence[float],
    A_ineq: Sequence[Sequence[float]] = (),
    u_ineq: Sequence[float] = (),
    A_eq: Sequence[Sequence[float]] = (),
    b_eq: Sequence[float] = (),
    *,
    x0: Sequence[float] | None = None,
    rho: float = 10.0,
    max_outer: int = 40,
    max_inner: int = 20,
    tol: float = 1e-10,
) -> QpSolution:
    """Solve convex QP ``min 0.5 x^T P x + q^T x`` s.t. ``A_ineq x <= u_ineq, A_eq x == b_eq`` via ALM-SSN."""
    n = len(q)
    if n == 0:
        raise ValueError("QP objective dimension n must be >= 1")
    if len(P) != n:
        raise ValueError(f"len(P) ({len(P)}) != len(q) ({n})")
    p_mat = [[0.0] * n for _ in range(n)]
    for i in range(n):
        if len(P[i]) != n:
            raise ValueError(f"P row {i} has length {len(P[i])}, expected {n}")
    for i in range(n):
        for j in range(i, n):
            v_ij = _require_finite(P[i][j], f"P[{i},{j}]")
            v_ji = _require_finite(P[j][i], f"P[{j},{i}]")
            sym = 0.5 * (v_ij + v_ji)
            p_mat[i][j] = sym
            p_mat[j][i] = sym
    q_vec = [_require_finite(v, f"q[{i}]") for i, v in enumerate(q)]

    a_in, _ = _normalize_matrix(A_ineq, "A_ineq", expected_cols=n)
    u_in = tuple(_require_finite(v, f"u_ineq[{i}]") for i, v in enumerate(u_ineq))
    if len(a_in) != len(u_in):
        raise ValueError(f"len(A_ineq) ({len(a_in)}) != len(u_ineq) ({len(u_in)})")
    a_eq, _ = _normalize_matrix(A_eq, "A_eq", expected_cols=n)
    b_eq_t = tuple(_require_finite(v, f"b_eq[{i}]") for i, v in enumerate(b_eq))
    if len(a_eq) != len(b_eq_t):
        raise ValueError(f"len(A_eq) ({len(a_eq)}) != len(b_eq) ({len(b_eq_t)})")

    rho_val = _require_finite(rho, "rho")
    if rho_val <= 0.0:
        raise ValueError(f"rho must be > 0, got {rho}")
    tol_f = _require_finite(tol, "tol")
    if tol_f <= 0.0:
        raise ValueError(f"tol must be > 0, got {tol}")
    if isinstance(max_outer, bool) or not isinstance(max_outer, int) or max_outer < 1:
        raise ValueError(f"max_outer must be positive int, got {max_outer!r}")
    if isinstance(max_inner, bool) or not isinstance(max_inner, int) or max_inner < 1:
        raise ValueError(f"max_inner must be positive int, got {max_inner!r}")

    if x0 is None:
        x = [0.0] * n
    else:
        if len(x0) != n:
            raise ValueError(f"len(x0) ({len(x0)}) != n ({n})")
        x = [_require_finite(v, f"x0[{i}]") for i, v in enumerate(x0)]

    m_in = len(a_in)
    m_eq = len(a_eq)

    # Exact fast-path when unconstrained
    if m_in == 0 and m_eq == 0:
        x_unc = solve_linear_system(p_mat, [-v for v in q_vec], label="qp_unconstrained")
        px = _matvec(p_mat, x_unc)
        d_res = max(abs(px[i] + q_vec[i]) for i in range(n))
        return QpSolution(
            x=tuple(x_unc),
            dual_ineq=(),
            dual_eq=(),
            active_mask=(),
            primal_resid=0.0,
            dual_resid=d_res,
            outer_iters=0,
        )

    lam = [0.0] * m_in
    mu = [0.0] * m_eq
    diag_scale = max(1.0, max(abs(p_mat[i][i]) for i in range(n)))
    tikhonov = 1e-13 * diag_scale

    def _alm_val_grad(
        x_cur: Sequence[float], lam_cur: Sequence[float], mu_cur: Sequence[float], cur_rho: float
    ) -> tuple[float, list[float], list[int]]:
        px = _matvec(p_mat, x_cur)
        val = 0.5 * sum(x_cur[i] * px[i] for i in range(n)) + sum(q_vec[i] * x_cur[i] for i in range(n))
        grad = [px[i] + q_vec[i] for i in range(n)]
        active: list[int] = []
        inv_2rho = 0.5 / cur_rho
        for idx in range(m_in):
            row = a_in[idx]
            viol = sum(row[j] * x_cur[j] for j in range(n)) - u_in[idx]
            s_i = lam_cur[idx] + cur_rho * viol
            if s_i > 0.0:
                active.append(idx)
                val += inv_2rho * (s_i * s_i - lam_cur[idx] * lam_cur[idx])
                for j in range(n):
                    if row[j] != 0.0:
                        grad[j] += s_i * row[j]
            else:
                val -= inv_2rho * (lam_cur[idx] * lam_cur[idx])
        for idx in range(m_eq):
            row = a_eq[idx]
            eq_r = sum(row[j] * x_cur[j] for j in range(n)) - b_eq_t[idx]
            eff_mu = mu_cur[idx] + cur_rho * eq_r
            val += mu_cur[idx] * eq_r + 0.5 * cur_rho * eq_r * eq_r
            for j in range(n):
                if row[j] != 0.0:
                    grad[j] += eff_mu * row[j]
        return val, grad, active

    def _kkt_residuals(
        x_cur: Sequence[float], lam_cur: Sequence[float], mu_cur: Sequence[float]
    ) -> tuple[float, float, float]:
        px = _matvec(p_mat, x_cur)
        dual_vec = [px[j] + q_vec[j] for j in range(n)]
        p_res = 0.0
        comp = 0.0
        for idx in range(m_in):
            row = a_in[idx]
            slack_viol = sum(row[j] * x_cur[j] for j in range(n)) - u_in[idx]
            p_res = max(p_res, slack_viol)
            c_i = abs(lam_cur[idx] * slack_viol)
            comp = max(comp, c_i)
            if lam_cur[idx] != 0.0:
                for j in range(n):
                    if row[j] != 0.0:
                        dual_vec[j] += lam_cur[idx] * row[j]
        for idx in range(m_eq):
            row = a_eq[idx]
            eq_r = abs(sum(row[j] * x_cur[j] for j in range(n)) - b_eq_t[idx])
            p_res = max(p_res, eq_r)
            if mu_cur[idx] != 0.0:
                for j in range(n):
                    if row[j] != 0.0:
                        dual_vec[j] += mu_cur[idx] * row[j]
        d_res = max(abs(v) for v in dual_vec) if dual_vec else 0.0
        return p_res, d_res, comp

    prev_p_res = float("inf")
    outer_used = 0
    for outer in range(1, max_outer + 1):
        outer_used = outer
        inner_tol = max(min(tol_f * 0.05, 1e-11), 1e-13)
        for _ in range(max_inner):
            val0, grad, active = _alm_val_grad(x, lam, mu, rho_val)
            g_norm = max(abs(v) for v in grad)
            if g_norm <= inner_tol:
                break
            h_mat = [[p_mat[i][j] for j in range(n)] for i in range(n)]
            for i in range(n):
                h_mat[i][i] += tikhonov
            for idx in active:
                row = a_in[idx]
                for i in range(n):
                    ri = row[i]
                    if ri == 0.0:
                        continue
                    for j in range(i, n):
                        rj = row[j]
                        if rj == 0.0:
                            continue
                        add_v = rho_val * ri * rj
                        h_mat[i][j] += add_v
                        if i != j:
                            h_mat[j][i] += add_v
            for idx in range(m_eq):
                row = a_eq[idx]
                for i in range(n):
                    ri = row[i]
                    if ri == 0.0:
                        continue
                    for j in range(i, n):
                        rj = row[j]
                        if rj == 0.0:
                            continue
                        add_v = rho_val * ri * rj
                        h_mat[i][j] += add_v
                        if i != j:
                            h_mat[j][i] += add_v
            try:
                direction = solve_linear_system(h_mat, [-v for v in grad], label="alm_ssn")
            except RuntimeError as exc:
                raise ValueError(f"ALM-SSN inner system singular at outer={outer}: {exc}") from exc

            slope = sum(grad[j] * direction[j] for j in range(n))
            if slope >= 0.0:
                direction = [-v for v in grad]
                slope = -sum(v * v for v in grad)

            alpha = 1.0
            accepted = False
            for _ls in range(25):
                cand = [x[j] + alpha * direction[j] for j in range(n)]
                cand_val, _, _ = _alm_val_grad(cand, lam, mu, rho_val)
                if cand_val <= val0 + 1e-4 * alpha * slope + 1e-14 * (1.0 + abs(val0)):
                    x = cand
                    accepted = True
                    break
                alpha *= 0.5
            if not accepted:
                x = [x[j] + alpha * direction[j] for j in range(n)]

        for idx in range(m_in):
            row = a_in[idx]
            viol = sum(row[j] * x[j] for j in range(n)) - u_in[idx]
            lam[idx] = max(0.0, lam[idx] + rho_val * viol)
        for idx in range(m_eq):
            row = a_eq[idx]
            eq_r = sum(row[j] * x[j] for j in range(n)) - b_eq_t[idx]
            mu[idx] = mu[idx] + rho_val * eq_r

        p_res, d_res, comp = _kkt_residuals(x, lam, mu)
        if p_res <= tol_f and d_res <= tol_f * max(1.0, max(abs(v) for v in q_vec)) and comp <= tol_f:
            break
        if p_res > 0.25 * prev_p_res and p_res > tol_f:
            rho_val = min(rho_val * 5.0, 1e9)
        prev_p_res = p_res

    p_res, d_res, comp = _kkt_residuals(x, lam, mu)
    q_scale = max(1.0, max(abs(v) for v in q_vec))
    allowed_p = max(tol_f * 1e2, 1e-7)
    allowed_d = max(tol_f * 1e2 * q_scale, 1e-7)
    if p_res > allowed_p or d_res > allowed_d or comp > allowed_p:
        raise ValueError(
            f"solve_qp_alm_ssn failed to converge or constraints infeasible "
            f"(primal_resid={p_res:.3e}, dual_resid={d_res:.3e}, comp={comp:.3e})"
        )

    active_mask = []
    for idx in range(m_in):
        row = a_in[idx]
        viol = sum(row[j] * x[j] for j in range(n)) - u_in[idx]
        active_mask.append(lam[idx] > 1e-9 or abs(viol) <= max(1e-8, tol_f * 10.0))

    return QpSolution(
        x=tuple(x),
        dual_ineq=tuple(lam),
        dual_eq=tuple(mu),
        active_mask=tuple(active_mask),
        primal_resid=p_res,
        dual_resid=d_res,
        outer_iters=outer_used,
    )


def _independent_rows(rows: Sequence[Sequence[float]], tol: float = 1e-12) -> list[list[float]]:
    """Filter linearly dependent constraint rows via modified Gram-Schmidt."""
    basis: list[list[float]] = []
    selected: list[list[float]] = []
    for row in rows:
        vec = [float(v) for v in row]
        orig_norm = math.sqrt(sum(v * v for v in vec))
        if orig_norm <= tol:
            continue
        orth = list(vec)
        for b in basis:
            dot = sum(orth[j] * b[j] for j in range(len(orth)))
            for j in range(len(orth)):
                orth[j] -= dot * b[j]
        rem_norm = math.sqrt(sum(v * v for v in orth))
        if rem_norm > tol * max(1.0, orig_norm):
            inv = 1.0 / rem_norm
            basis.append([v * inv for v in orth])
            selected.append(vec)
    return selected


def kkt_active_set_jacobian(
    H: Sequence[Sequence[float]],
    A_active: Sequence[Sequence[float]],
    rhs_cols: Sequence[Sequence[float]],
) -> list[list[float]]:
    """Compute implicit KKT sensitivity ``d(theta*)/d(q)`` from active-set KKT equations.

    Solves the block system ``[[H, A^T], [A, 0]] @ [[dtheta], [dnu]] = [[rhs], [0]]``
    for each column of ``rhs_cols`` and returns the top ``n x K`` block.
    """
    n = len(H)
    if n == 0:
        raise ValueError("H must be non-empty")
    if len(rhs_cols) != n:
        raise ValueError(f"len(rhs_cols) ({len(rhs_cols)}) != len(H) ({n})")
    k_cols = len(rhs_cols[0]) if n > 0 else 0
    for i, row in enumerate(rhs_cols):
        if len(row) != k_cols:
            raise ValueError(f"rhs_cols row {i} length {len(row)} != {k_cols}")
    for i, row in enumerate(H):
        if len(row) != n:
            raise ValueError(f"H row {i} length {len(row)} != {n}")

    a_ind = _independent_rows(A_active)
    m_a = len(a_ind)
    tot = n + m_a
    kkt = [[0.0] * tot for _ in range(tot)]
    for i in range(n):
        for j in range(n):
            kkt[i][j] = _require_finite(H[i][j], f"H[{i},{j}]")
    for r_idx, a_row in enumerate(a_ind):
        if len(a_row) != n:
            raise ValueError(f"A_active row {r_idx} length {len(a_row)} != {n}")
        for j in range(n):
            val = _require_finite(a_row[j], f"A_active[{r_idx},{j}]")
            kkt[n + r_idx][j] = val
            kkt[j][n + r_idx] = val

    lu, piv = lu_factor(kkt, label="kkt_active_set")
    out = [[0.0] * k_cols for _ in range(n)]
    for col in range(k_cols):
        rhs_vec = [_require_finite(rhs_cols[i][col], f"rhs[{i},{col}]") for i in range(n)] + [0.0] * m_a
        sol = lu_solve(lu, piv, rhs_vec)
        for i in range(n):
            out[i][col] = sol[i]
    return out


__all__ = [
    "LinearConstraint",
    "QpSolution",
    "QuadraticPenalty",
    "accumulate_normal_equations",
    "kkt_active_set_jacobian",
    "lu_factor",
    "lu_solve",
    "merge_constraints",
    "solve_linear_system",
    "solve_qp_alm_ssn",
    "solve_regularized_ls",
]
