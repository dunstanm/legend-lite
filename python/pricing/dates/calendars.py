"""Table-driven business calendars hydrated from ``core_calendar::Store`` (``CC_CALENDAR`` / ``CC_HOLIDAY``)."""

from __future__ import annotations

import calendar as _cal_mod
import datetime as dt
import os
from abc import ABC, abstractmethod
from collections.abc import Iterable, Mapping, Sequence
from enum import Enum
from pathlib import Path
from typing import Any

import legend_lite as ll
import pyarrow as pa


class BDConvention(str, Enum):
    """ISDA business-day adjustment conventions."""

    UNADJUSTED = "UNADJUSTED"
    FOLLOWING = "FOLLOWING"
    MOD_FOLLOWING = "MOD_FOLLOWING"
    PRECEDING = "PRECEDING"
    MOD_PRECEDING = "MOD_PRECEDING"


_CONV_ALIASES: dict[str, BDConvention] = {
    "UNADJUSTED": BDConvention.UNADJUSTED,
    "NONE": BDConvention.UNADJUSTED,
    "FOLLOWING": BDConvention.FOLLOWING,
    "MOD_FOLLOWING": BDConvention.MOD_FOLLOWING,
    "MODIFIED_FOLLOWING": BDConvention.MOD_FOLLOWING,
    "MODIFIEDFOLLOWING": BDConvention.MOD_FOLLOWING,
    "PRECEDING": BDConvention.PRECEDING,
    "MOD_PRECEDING": BDConvention.MOD_PRECEDING,
    "MODIFIED_PRECEDING": BDConvention.MOD_PRECEDING,
    "MODIFIEDPRECEDING": BDConvention.MOD_PRECEDING,
}

_WEEKDAY_NAME_TO_INT: dict[str, int] = {
    "MON": 0,
    "TUE": 1,
    "WED": 2,
    "THU": 3,
    "FRI": 4,
    "SAT": 5,
    "SUN": 6,
}


def normalize_convention(convention: str | BDConvention) -> BDConvention:
    if isinstance(convention, BDConvention):
        return convention
    key = convention.strip().upper()
    if key not in _CONV_ALIASES:
        raise ValueError(f"Unsupported business-day convention: {convention!r}")
    return _CONV_ALIASES[key]


def _coerce_date(val: Any) -> dt.date:
    if isinstance(val, dt.datetime):
        return val.date()
    if isinstance(val, dt.date):
        return val
    return dt.date.fromisoformat(str(val).strip()[:10])


def _parse_bool(val: Any, col_name: str) -> bool:
    if isinstance(val, bool):
        return val
    if isinstance(val, int) and val in (0, 1):
        return bool(val)
    if isinstance(val, str):
        norm = val.strip().lower()
        if norm in ("true", "1"):
            return True
        if norm in ("false", "0"):
            return False
    raise ValueError(f"Invalid boolean value {val!r} in column {col_name!r}")


def _to_rows(src: Mapping[str, Sequence[Any]] | Sequence[Mapping[str, Any]]) -> list[dict[str, Any]]:
    if isinstance(src, Mapping):
        keys = list(src.keys())
        n = len(src[keys[0]]) if keys else 0
        if any(len(src[k]) != n for k in keys):
            raise ValueError(f"Mismatched column lengths in table mapping: { {k: len(src[k]) for k in keys} }")
        return [{k: src[k][i] for k in keys} for i in range(n)]
    return [dict(r) for r in src]


class Calendar(ABC):
    """Abstract business calendar supporting ISDA date adjustments, lags, and joint composition."""

    @property
    @abstractmethod
    def code(self) -> str:
        """Canonical calendar identifier (e.g. ``'USNY'``, ``'TARGET'``, ``'USNY+GBLO'``)."""

    @abstractmethod
    def is_business_day(self, d: dt.date) -> bool:
        """Return ``True`` iff ``d`` is an open business day."""

    def is_weekend(self, d: dt.date) -> bool:
        return d.weekday() >= 5

    def is_holiday(self, d: dt.date) -> bool:
        return (not self.is_weekend(d)) and (not self.is_business_day(d))

    def holiday_name(self, d: dt.date) -> str | None:
        if self.is_business_day(d):
            return None
        if self.is_weekend(d):
            return _cal_mod.day_name[d.weekday()]
        return "Holiday"

    def adjust(self, d: dt.date, convention: str | BDConvention = BDConvention.MOD_FOLLOWING) -> dt.date:
        conv = normalize_convention(convention)
        if conv is BDConvention.UNADJUSTED or self.is_business_day(d):
            return d
        if conv is BDConvention.FOLLOWING:
            return self._step_to_bd(d, 1)
        if conv is BDConvention.PRECEDING:
            return self._step_to_bd(d, -1)
        if conv is BDConvention.MOD_FOLLOWING:
            nxt = self._step_to_bd(d, 1)
            return self._step_to_bd(d, -1) if nxt.month != d.month else nxt
        if conv is BDConvention.MOD_PRECEDING:
            prv = self._step_to_bd(d, -1)
            return self._step_to_bd(d, 1) if prv.month != d.month else prv
        raise ValueError(f"Unhandled convention: {conv}")

    def advance_business_days(
        self,
        d: dt.date,
        n: int,
        convention: str | BDConvention = BDConvention.FOLLOWING,
    ) -> dt.date:
        if n == 0:
            return self.adjust(d, convention)
        step = 1 if n > 0 else -1
        rem = abs(n)
        cur = d
        delta = dt.timedelta(days=step)
        while rem > 0:
            cur += delta
            if self.is_business_day(cur):
                rem -= 1
        return cur

    def business_days_between(self, start: dt.date, end: dt.date) -> int:
        if start == end:
            return 0
        if start > end:
            return -self.business_days_between(end, start)
        cnt = 0
        cur = start
        one = dt.timedelta(days=1)
        while cur < end:
            if self.is_business_day(cur):
                cnt += 1
            cur += one
        return cnt

    def _step_to_bd(self, d: dt.date, step: int) -> dt.date:
        cur = d + dt.timedelta(days=step)
        delta = dt.timedelta(days=step)
        while not self.is_business_day(cur):
            cur += delta
        return cur

    def __or__(self, other: Calendar) -> JointCalendar:
        return JointCalendar((self, other))


class TableCalendar(Calendar):
    """Calendar hydrated strictly from ``CC_CALENDAR`` and ``CC_HOLIDAY`` static rows."""

    def __init__(
        self,
        calendar_id: str,
        holidays: Mapping[dt.date, str],
        *,
        weekend: Iterable[int] = (5, 6),
        valid_from_year: int,
        valid_to_year: int,
        covered_years: Iterable[int] | None = None,
    ) -> None:
        if valid_to_year < valid_from_year:
            raise ValueError(f"Invalid coverage range [{valid_from_year}, {valid_to_year}] for {calendar_id!r}")
        self._id = calendar_id.strip().upper()
        self._holidays = dict(holidays)
        self._weekend = frozenset(weekend)
        self.valid_from_year = int(valid_from_year)
        self.valid_to_year = int(valid_to_year)
        self._covered_years = (
            frozenset(range(self.valid_from_year, self.valid_to_year + 1))
            if covered_years is None
            else frozenset(int(y) for y in covered_years)
        )

    @property
    def code(self) -> str:
        return self._id

    def is_weekend(self, d: dt.date) -> bool:
        d0 = _coerce_date(d)
        return d0.weekday() in self._weekend

    def is_business_day(self, d: dt.date) -> bool:
        d0 = _coerce_date(d)
        if d0.year < self.valid_from_year or d0.year > self.valid_to_year:
            raise ValueError(
                f"Calendar {self._id!r} queried at year {d0.year} outside loaded coverage "
                f"[{self.valid_from_year}, {self.valid_to_year}]"
            )
        if d0.year not in self._covered_years:
            raise ValueError(f"Calendar {self._id!r} has no holiday coverage for gap year {d0.year}")
        if d0.weekday() in self._weekend:
            return False
        return d0 not in self._holidays

    def holiday_name(self, d: dt.date) -> str | None:
        d0 = _coerce_date(d)
        if d0.weekday() in self._weekend:
            return _cal_mod.day_name[d0.weekday()]
        return self._holidays.get(d0)


class JointCalendar(Calendar):
    """Intersection of business days across multiple calendars (``cal1 | cal2``)."""

    def __init__(self, calendars: Sequence[Calendar]) -> None:
        flat: list[Calendar] = []
        seen: set[str] = set()
        for cal in calendars:
            if isinstance(cal, JointCalendar):
                for sub in cal.calendars:
                    if sub.code not in seen:
                        flat.append(sub)
                        seen.add(sub.code)
            elif cal.code not in seen:
                flat.append(cal)
                seen.add(cal.code)
        if not flat:
            raise ValueError("JointCalendar requires at least one Calendar")
        self.calendars: tuple[Calendar, ...] = tuple(flat)
        self._code = "+".join(c.code for c in self.calendars)

    @property
    def code(self) -> str:
        return self._code

    def is_weekend(self, d: dt.date) -> bool:
        return any(c.is_weekend(d) for c in self.calendars)

    def is_business_day(self, d: dt.date) -> bool:
        return all(c.is_business_day(d) for c in self.calendars)

    def holiday_name(self, d: dt.date) -> str | None:
        names = [c.holiday_name(d) for c in self.calendars if not c.is_business_day(d)]
        clean = [n for n in names if n]
        return " / ".join(dict.fromkeys(clean)) if clean else None


def calendars_from_cc_tables(
    cc_calendar: Mapping[str, Sequence[Any]] | Sequence[Mapping[str, Any]],
    cc_holiday: Mapping[str, Sequence[Any]] | Sequence[Mapping[str, Any]],
    *,
    calendar_ids: Iterable[str] | None = None,
    valid_from_year: int | None = None,
    valid_to_year: int | None = None,
    treat_half_day_as_holiday: bool = False,
) -> dict[str, TableCalendar]:
    """Hydrate ``TableCalendar`` instances from ``CC_CALENDAR`` and ``CC_HOLIDAY`` rows."""
    cal_rows = _to_rows(cc_calendar)
    hol_rows = _to_rows(cc_holiday)
    wanted = {c.strip().upper() for c in calendar_ids} if calendar_ids is not None else None

    cal_meta: dict[str, dict[str, Any]] = {}
    for row in cal_rows:
        cid = str(row["CALENDAR_ID"]).strip().upper()
        if wanted is not None and cid not in wanted:
            continue
        is_active = _parse_bool(row["IS_ACTIVE"], "IS_ACTIVE") if row.get("IS_ACTIVE") is not None else True
        if not is_active:
            continue
        if cid in cal_meta:
            raise ValueError(f"Duplicate active CALENDAR_ID {cid!r} in CC_CALENDAR")
        wknd_tokens = [tok.strip().upper() for tok in str(row.get("WEEKEND_DAYS", "SAT,SUN")).split(",") if tok.strip()]
        wknd_ints = tuple(_WEEKDAY_NAME_TO_INT[t] for t in wknd_tokens)
        cal_meta[cid] = {"weekend": wknd_ints}

    if wanted is not None:
        missing = sorted(wanted - set(cal_meta))
        if missing:
            raise KeyError(f"Requested calendar_ids not found/active in CC_CALENDAR: {missing}")

    hols_by_cal: dict[str, dict[dt.date, str]] = {cid: {} for cid in cal_meta}
    years_by_cal: dict[str, list[int]] = {cid: [] for cid in cal_meta}
    for row in hol_rows:
        cid = str(row["CALENDAR_ID"]).strip().upper()
        if cid not in cal_meta:
            continue
        is_obs = _parse_bool(row["IS_OBSERVED"], "IS_OBSERVED") if row.get("IS_OBSERVED") is not None else True
        if not is_obs:
            continue
        is_half = _parse_bool(row["IS_HALF_DAY"], "IS_HALF_DAY") if row.get("IS_HALF_DAY") is not None else False
        hdate = _coerce_date(row["HOLIDAY_DATE"])
        years_by_cal[cid].append(int(row.get("HOLIDAY_YEAR", hdate.year)))
        if is_half and not treat_half_day_as_holiday:
            continue
        hols_by_cal[cid][hdate] = str(row.get("HOLIDAY_NAME", "Holiday"))

    out: dict[str, TableCalendar] = {}
    for cid, meta in cal_meta.items():
        yrs = years_by_cal[cid]
        if valid_from_year is not None and valid_to_year is not None:
            vfrom, vto = valid_from_year, valid_to_year
            cov_years = None
        elif yrs:
            vfrom = valid_from_year if valid_from_year is not None else min(yrs)
            vto = valid_to_year if valid_to_year is not None else max(yrs)
            cov_years = set(yrs)
        else:
            raise ValueError(
                f"Calendar {cid!r} has zero CC_HOLIDAY rows; pass explicit valid_from_year and valid_to_year "
                "(e.g. for weekend-only calendars)"
            )
        out[cid] = TableCalendar(
            cid,
            hols_by_cal[cid],
            weekend=meta["weekend"],
            valid_from_year=vfrom,
            valid_to_year=vto,
            covered_years=cov_years,
        )
    return out


_CC_JOINED_HOLIDAYS_QUERY = """
    |core_calendar::CcHoliday.all()
       ->filter(h | $h.isObserved && $h.calendar.isActive)
       ->project(~[
          calendarId: h | $h.calendar.calendarId,
          weekendDays: h | $h.calendar.weekendDays,
          holidayDate: h | $h.holidayDate,
          holidayYear: h | $h.holidayYear,
          holidayName: h | $h.holidayName,
          isHalfDay: h | $h.isHalfDay
       ])
       ->from(core_calendar::Mapping, core_calendar::DuckDbRuntime)
"""

_CC_ACTIVE_CALENDARS_QUERY = """
    |core_calendar::CcCalendar.all()
       ->filter(c | $c.isActive)
       ->project(~[calendarId: c | $c.calendarId, weekendDays: c | $c.weekendDays])
       ->from(core_calendar::Mapping, core_calendar::DuckDbRuntime)
"""

_CC_HOLIDAY_COUNTS_QUERY = """
    |core_calendar::CcHolidayCount.all()
       ->project(~[calendarId: c | $c.calendarId, holidayYear: c | $c.holidayYear, holidayCount: c | $c.holidayCount])
       ->from(core_calendar::Mapping, core_calendar::DuckDbRuntime)
"""

_CORE_CAL_HELD: ll.HeldModel | None = None
_CORE_CAL_PLANS: dict[str, ll.Plan] = {}


def _resolve_core_calendar_dir(core_calendar_dir: Path | None = None) -> Path:
    if core_calendar_dir is not None:
        return core_calendar_dir
    env_files = os.environ.get("CORE_CALENDAR_PROJECT_FILES")
    if env_files:
        from python.runfiles import runfiles

        rf = runfiles.Create()
        if rf is None:
            raise RuntimeError("CORE_CALENDAR_PROJECT_FILES is set, but Bazel runfiles could not be initialized")
        for rel in env_files.split():
            if rel.endswith("/model.pure"):
                resolved = rf.Rlocation(rel, source_repo="")
                if resolved and Path(resolved).is_file():
                    return Path(resolved).parent
    raise FileNotFoundError("Cannot resolve core-calendar Pure files; set CORE_CALENDAR_PROJECT_FILES via Bazel runfiles")


def _core_calendar_plans(core_calendar_dir: Path | None = None) -> tuple[ll.Plan, ll.Plan, ll.Plan]:
    global _CORE_CAL_HELD
    if _CORE_CAL_HELD is None:
        cdir = _resolve_core_calendar_dir(core_calendar_dir)
        model_text = "\n\n".join((cdir / n).read_text(encoding="utf-8") for n in ("store.pure", "model.pure", "mapping.pure"))
        model_text += """

###Connection
RelationalDatabaseConnection core_calendar::DuckDbConn
{
   type: DuckDB;
   specification: DuckDB { };
   auth: Test;
}

###Runtime
Runtime core_calendar::DuckDbRuntime
{
   mappings: [ core_calendar::Mapping ];
   connections: [ core_calendar::Store: [ environment: core_calendar::DuckDbConn ] ];
}
"""
        _CORE_CAL_HELD = ll.HeldModel(model_text)
    for key, query in (
        ("cals", _CC_ACTIVE_CALENDARS_QUERY),
        ("hols", _CC_JOINED_HOLIDAYS_QUERY),
        ("counts", _CC_HOLIDAY_COUNTS_QUERY),
    ):
        if key not in _CORE_CAL_PLANS:
            _CORE_CAL_PLANS[key] = _CORE_CAL_HELD.plan(ll.parse(query), "core_calendar::DuckDbRuntime")
    return _CORE_CAL_PLANS["cals"], _CORE_CAL_PLANS["hols"], _CORE_CAL_PLANS["counts"]


def load_calendars_from_pure(
    cc_calendar: Mapping[str, Sequence[Any]],
    cc_holiday: Mapping[str, Sequence[Any]],
    *,
    calendar_ids: Iterable[str] | None = None,
    valid_from_year: int | None = None,
    valid_to_year: int | None = None,
    treat_half_day_as_holiday: bool = False,
    core_calendar_dir: Path | None = None,
) -> dict[str, TableCalendar]:
    """Hydrate ``TableCalendar``s by querying ``core_calendar::Store`` via ``ll.Frames``."""
    p_cals, p_hols, p_counts = _core_calendar_plans(core_calendar_dir)
    cal_tbl = pa.table(
        {
            "CALENDAR_ID": pa.array(cc_calendar["CALENDAR_ID"], type=pa.string()),
            "CALENDAR_NAME": pa.array(cc_calendar["CALENDAR_NAME"], type=pa.string()),
            "FINANCIAL_CENTRE": pa.array(cc_calendar["FINANCIAL_CENTRE"], type=pa.string()),
            "COUNTRY_CODE": pa.array(cc_calendar["COUNTRY_CODE"], type=pa.string()),
            "TIME_ZONE": pa.array(cc_calendar["TIME_ZONE"], type=pa.string()),
            "WEEKEND_DAYS": pa.array(cc_calendar["WEEKEND_DAYS"], type=pa.string()),
            "IS_ACTIVE": pa.array([_parse_bool(v, "IS_ACTIVE") for v in cc_calendar["IS_ACTIVE"]], type=pa.bool_()),
        }
    )
    hol_tbl = pa.table(
        {
            "HOLIDAY_ID": pa.array(cc_holiday["HOLIDAY_ID"], type=pa.string()),
            "CALENDAR_ID": pa.array(cc_holiday["CALENDAR_ID"], type=pa.string()),
            "HOLIDAY_DATE": pa.array(cc_holiday["HOLIDAY_DATE"], type=pa.date32()),
            "HOLIDAY_YEAR": pa.array(cc_holiday["HOLIDAY_YEAR"], type=pa.int64()),
            "HOLIDAY_NAME": pa.array(cc_holiday["HOLIDAY_NAME"], type=pa.string()),
            "IS_OBSERVED": pa.array([_parse_bool(v, "IS_OBSERVED") for v in cc_holiday["IS_OBSERVED"]], type=pa.bool_()),
            "IS_HALF_DAY": pa.array([_parse_bool(v, "IS_HALF_DAY") for v in cc_holiday["IS_HALF_DAY"]], type=pa.bool_()),
        }
    )
    frames = ll.Frames()
    try:
        frames.register("CC_CALENDAR", cal_tbl)
        frames.register("CC_HOLIDAY", hol_tbl)
        with frames.serving():
            cal_rows = frames.run(p_cals).to_pylist()
            hol_rows = frames.run(p_hols).to_pylist()
            cnt_rows = frames.run(p_counts).to_pylist()
    finally:
        frames.close()

    wanted = {c.strip().upper() for c in calendar_ids} if calendar_ids is not None else None
    yr_bounds: dict[str, list[int]] = {}
    for cr in cnt_rows:
        if int(cr["holidayCount"]) > 0:
            cid = str(cr["calendarId"]).strip().upper()
            yr_bounds.setdefault(cid, []).append(int(cr["holidayYear"]))

    wknd_by_cal: dict[str, tuple[int, ...]] = {}
    for cr in cal_rows:
        cid = str(cr["calendarId"]).strip().upper()
        if wanted is not None and cid not in wanted:
            continue
        wknd_by_cal[cid] = tuple(
            _WEEKDAY_NAME_TO_INT[t.strip().upper()] for t in str(cr["weekendDays"]).split(",") if t.strip()
        )

    if wanted is not None:
        missing = sorted(wanted - set(wknd_by_cal))
        if missing:
            raise KeyError(f"Requested calendar_ids not found/active in CC_CALENDAR: {missing}")

    hols_by_cal: dict[str, dict[dt.date, str]] = {cid: {} for cid in wknd_by_cal}
    for hr in hol_rows:
        cid = str(hr["calendarId"]).strip().upper()
        if cid not in hols_by_cal:
            continue
        if bool(hr["isHalfDay"]) and not treat_half_day_as_holiday:
            continue
        hols_by_cal[cid][_coerce_date(hr["holidayDate"])] = str(hr["holidayName"])

    out: dict[str, TableCalendar] = {}
    for cid, wknd in wknd_by_cal.items():
        yrs = yr_bounds.get(cid, [])
        if valid_from_year is not None and valid_to_year is not None:
            vfrom, vto = valid_from_year, valid_to_year
            cov_years = None
        elif yrs:
            vfrom = valid_from_year if valid_from_year is not None else min(yrs)
            vto = valid_to_year if valid_to_year is not None else max(yrs)
            cov_years = set(yrs)
        else:
            raise ValueError(
                f"Calendar {cid!r} has zero rows in CC_HOLIDAY_COUNT; pass explicit valid_from_year and valid_to_year"
            )
        out[cid] = TableCalendar(
            cid,
            hols_by_cal[cid],
            weekend=wknd,
            valid_from_year=vfrom,
            valid_to_year=vto,
            covered_years=cov_years,
        )
    return out


CalendarSpec = Calendar | str | Sequence[str | Calendar]


def resolve_calendar(spec: CalendarSpec, calendars: Mapping[str, Calendar]) -> Calendar:
    """Resolve a ``Calendar``, ``'USNY+GBLO'`` string, or sequence against loaded ``CC_CALENDAR`` tables."""
    if isinstance(spec, Calendar):
        return spec
    if isinstance(spec, str):
        tokens = [t.strip().upper() for t in spec.replace(",", "+").replace("|", "+").split("+") if t.strip()]
        if not tokens:
            raise ValueError(f"Empty calendar specification: {spec!r}")
        resolved = []
        for tok in tokens:
            if tok not in calendars:
                raise KeyError(f"Calendar {tok!r} not present in loaded calendars {sorted(calendars)}")
            resolved.append(calendars[tok])
        return resolved[0] if len(resolved) == 1 else JointCalendar(resolved)
    items = [resolve_calendar(item, calendars) for item in spec]
    if not items:
        raise ValueError("Calendar sequence must be non-empty")
    return items[0] if len(items) == 1 else JointCalendar(items)
