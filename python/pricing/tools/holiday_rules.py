"""Optional offline static-data generator for ``core_calendar::Store`` (``CC_CALENDAR`` / ``CC_HOLIDAY``).

This module is NOT imported by ``pricing`` at runtime. Environments without an institutional
holiday reference feed may run this tool offline to materialize static CSV/Arrow tables in
the exact ``core_calendar::Store`` schema (all ``CALENDAR_ID``s <= 8 chars for ``VARCHAR(8)``).
"""

from __future__ import annotations

import calendar as _cal_mod
import datetime as dt
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import Any


def easter_sunday(year: int) -> dt.date:
    """Gregorian Easter Sunday via Meeus/Jones/Butcher (exact for ``year >= 1583``)."""
    if year < 1583:
        raise ValueError(f"Gregorian Easter requires year >= 1583, got {year}")
    a = year % 19
    b, c = divmod(year, 100)
    d, e = divmod(b, 4)
    f = (b + 8) // 25
    g = (b - f + 1) // 3
    h = (19 * a + b - d - g + 15) % 30
    i, k = divmod(c, 4)
    l = (32 + 2 * e + 2 * i - h - k) % 7
    m = (a + 11 * h + 22 * l) // 451
    month, day = divmod(h + l - 7 * m + 114, 31)
    return dt.date(year, month, day + 1)


def _nth_weekday(year: int, month: int, weekday: int, n: int) -> dt.date:
    days = [wk[weekday] for wk in _cal_mod.monthcalendar(year, month) if wk[weekday] != 0]
    return dt.date(year, month, days[-1] if n == -1 else days[n - 1])


def _japan_holidays_for_year(year: int) -> dict[dt.date, tuple[str, bool]]:
    """Statutory Japanese Public Holidays Act + Bank Act Art. 15 closures (1980..2099)."""
    if year < 1980 or year > 2099:
        raise ValueError(f"JPTO equinox rules require year in [1980, 2099], got {year}")
    nat: dict[dt.date, str] = {
        dt.date(year, 1, 1): "New Year's Day",
        (_nth_weekday(year, 1, 0, 2) if year >= 2000 else dt.date(year, 1, 15)): "Coming of Age Day",
        dt.date(year, 2, 11): "National Foundation Day",
    }
    if 1989 <= year <= 2018:
        nat[dt.date(year, 12, 23)] = "Emperor's Birthday"
    elif year >= 2020:
        nat[dt.date(year, 2, 23)] = "Emperor's Birthday"

    vernal_day = int(20.8431 + 0.242194 * (year - 1980) - ((year - 1980) // 4))
    autumn_day = int(23.2488 + 0.242194 * (year - 1980) - ((year - 1980) // 4))
    nat[dt.date(year, 3, vernal_day)] = "Vernal Equinox Day"
    nat[dt.date(year, 4, 29)] = "Showa Day" if year >= 2007 else "Greenery Day"
    nat[dt.date(year, 5, 3)] = "Constitution Memorial Day"
    if year >= 2007:
        nat[dt.date(year, 5, 4)] = "Greenery Day"
    nat[dt.date(year, 5, 5)] = "Children's Day"

    if year == 2020:
        nat.update({dt.date(2020, 7, 23): "Marine Day", dt.date(2020, 7, 24): "Sports Day", dt.date(2020, 8, 10): "Mountain Day"})
    elif year == 2021:
        nat.update({dt.date(2021, 7, 22): "Marine Day", dt.date(2021, 7, 23): "Sports Day", dt.date(2021, 8, 8): "Mountain Day"})
    else:
        nat[_nth_weekday(year, 7, 0, 3) if year >= 2003 else dt.date(year, 7, 20)] = "Marine Day"
        if year >= 2016:
            nat[dt.date(year, 8, 11)] = "Mountain Day"
        nat[_nth_weekday(year, 10, 0, 2) if year >= 2000 else dt.date(year, 10, 10)] = "Sports Day"

    nat[_nth_weekday(year, 9, 0, 3) if year > 2002 else dt.date(year, 9, 15)] = "Respect for the Aged Day"
    nat[dt.date(year, 9, autumn_day)] = "Autumnal Equinox Day"
    nat[dt.date(year, 11, 3)] = "Culture Day"
    nat[dt.date(year, 11, 23)] = "Labor Thanksgiving Day"

    if year == 2019:
        nat.update({
            dt.date(2019, 4, 30): "Abdication Holiday",
            dt.date(2019, 5, 1): "Accession Day",
            dt.date(2019, 5, 2): "Accession Holiday",
            dt.date(2019, 10, 22): "Enthronement Proclamation Ceremony",
        })

    for d_prev in sorted(list(nat)):
        cand = d_prev + dt.timedelta(days=1)
        if cand.weekday() < 5 and cand not in nat and (d_prev + dt.timedelta(days=2)) in nat:
            nat[cand] = "Citizens' Holiday"

    out: dict[dt.date, tuple[str, bool]] = {d: (nm, False) for d, nm in nat.items()}
    for d_orig in sorted(nat):
        if d_orig.weekday() == 6:
            tgt = d_orig + dt.timedelta(days=1)
            if year >= 2007:
                while tgt.weekday() >= 5 or tgt in out:
                    tgt += dt.timedelta(days=1)
                out[tgt] = (f"{nat[d_orig]} (Observed)", True)
            elif tgt not in out:
                out[tgt] = (f"{nat[d_orig]} (Observed)", True)

    for bm, bd, bname in ((1, 2, "Bank Holiday (Jan 2)"), (1, 3, "Bank Holiday (Jan 3)"), (12, 31, "Bank Holiday (Dec 31)")):
        bdate = dt.date(year, bm, bd)
        if bdate not in out:
            out[bdate] = (bname, False)
    return out


@dataclass(frozen=True)
class CalendarRuleSpec:
    calendar_id: str
    calendar_name: str
    financial_centre: str
    country_code: str
    time_zone: str
    weekend_days: str = "SAT,SUN"
    fixed_rules: tuple[tuple[int, int, str, str, int | None], ...] = ()
    nth_rules: tuple[tuple[int, int, int, str, int | None], ...] = ()
    easter_rules: tuple[tuple[int, str, int | None], ...] = ()
    ad_hoc: Mapping[dt.date, tuple[str, bool]] = ()  # date -> (name, is_half_day)
    excluded: frozenset[dt.date] = frozenset()
    japan_rules: bool = False
    valid_from_year: int = 1990

    def holidays_for_year(self, year: int) -> dict[dt.date, tuple[str, bool]]:
        if year < self.valid_from_year:
            raise ValueError(f"{self.calendar_id!r} requires year >= {self.valid_from_year}, got {year}")
        if self.japan_rules:
            hols = {d: (nm, False) for d, (nm, _) in _japan_holidays_for_year(year).items()}
        else:
            hols: dict[dt.date, tuple[str, bool]] = {}
            for m, dy, obs_rule, name, start_yr in self.fixed_rules:
                if start_yr is not None and year < start_yr:
                    continue
                orig = dt.date(year, m, dy)
                if orig in self.excluded:
                    continue
                w = orig.weekday()
                if obs_rule == "Unadjusted":
                    hols[orig] = (name, False)
                elif obs_rule == "MondayIfSunday":
                    if w == 6:
                        tgt = orig + dt.timedelta(days=1)
                        while tgt.weekday() >= 5 or tgt in hols:
                            tgt += dt.timedelta(days=1)
                        hols[tgt] = (f"{name} (Observed)", False)
                    else:
                        hols[orig] = (name, False)
                elif obs_rule == "Following":
                    tgt = orig
                    while tgt.weekday() >= 5 or tgt in hols:
                        tgt += dt.timedelta(days=1)
                    hols[tgt] = (name if tgt == orig else f"{name} (Observed)", False)
                elif obs_rule == "NearestWeekday":
                    tgt = orig - dt.timedelta(days=1) if w == 5 else (orig + dt.timedelta(days=1) if w == 6 else orig)
                    hols[tgt] = (name if tgt == orig else f"{name} (Observed)", False)
                elif obs_rule == "PrecedingMonday":
                    hols[orig - dt.timedelta(days=w)] = (name, False)

            for m, wd, n, name, start_yr in self.nth_rules:
                if start_yr is not None and year < start_yr:
                    continue
                d = _nth_weekday(year, m, wd, n)
                if d not in self.excluded:
                    hols[d] = (name, False)

            easter = easter_sunday(year)
            for offset, name, start_yr in self.easter_rules:
                if start_yr is not None and year < start_yr:
                    continue
                d = easter + dt.timedelta(days=offset)
                if d not in self.excluded:
                    hols[d] = (name, False)

        for ex in self.excluded:
            hols.pop(ex, None)
        for ad_d, (ad_name, half) in dict(self.ad_hoc).items():
            if ad_d.year == year:
                hols[ad_d] = (ad_name, half)
        return {d: val for d, val in sorted(hols.items()) if d.weekday() < 5}


_US_FED_NTH = (
    (1, 0, 3, "Martin Luther King Jr. Day", 1986),
    (2, 0, 3, "Washington's Birthday", None),
    (5, 0, -1, "Memorial Day", None),
    (9, 0, 1, "Labor Day", None),
    (10, 0, 2, "Columbus Day", None),
    (11, 3, 4, "Thanksgiving Day", None),
)

STATUTORY_CALENDAR_SPECS: dict[str, CalendarRuleSpec] = {
    "WEEKENDS": CalendarRuleSpec("WEEKENDS", "Weekends Only", "Global", "XX", "UTC"),
    "USNY": CalendarRuleSpec(
        "USNY", "United States (Fed / New York)", "New York", "US", "America/New_York",
        fixed_rules=(
            (1, 1, "MondayIfSunday", "New Year's Day", None),
            (6, 19, "MondayIfSunday", "Juneteenth National Independence Day", 2021),
            (7, 4, "MondayIfSunday", "Independence Day", None),
            (11, 11, "MondayIfSunday", "Veterans Day", None),
            (12, 25, "MondayIfSunday", "Christmas Day", None),
        ),
        nth_rules=_US_FED_NTH,
    ),
    # NY Fed SOFR fixing calendar (every Good Friday + 2018-12-05 Bush mourning closed)
    "US_SOFR": CalendarRuleSpec(
        "US_SOFR", "US SOFR Fixing (NY Fed / SIFMA)", "New York", "US", "America/New_York",
        fixed_rules=(
            (1, 1, "MondayIfSunday", "New Year's Day", None),
            (6, 19, "NearestWeekday", "Juneteenth National Independence Day", 2022),
            (7, 4, "NearestWeekday", "Independence Day", None),
            (11, 11, "MondayIfSunday", "Veterans Day", None),
            (12, 25, "NearestWeekday", "Christmas Day", None),
        ),
        nth_rules=_US_FED_NTH,
        easter_rules=((-2, "Good Friday", None),),
        ad_hoc={dt.date(2018, 12, 5): ("National Day of Mourning (George H.W. Bush)", False)},
    ),
    # SIFMA US Government Bond calendar (Good Friday on NFP dates 2015/2021/2023 marked IS_HALF_DAY=1)
    "US_GOVT": CalendarRuleSpec(
        "US_GOVT", "US Government Securities (SIFMA)", "New York", "US", "America/New_York",
        fixed_rules=(
            (1, 1, "MondayIfSunday", "New Year's Day", None),
            (6, 19, "NearestWeekday", "Juneteenth National Independence Day", 2022),
            (7, 4, "NearestWeekday", "Independence Day", None),
            (11, 11, "MondayIfSunday", "Veterans Day", None),
            (12, 25, "NearestWeekday", "Christmas Day", None),
        ),
        nth_rules=_US_FED_NTH,
        easter_rules=((-2, "Good Friday", None),),
        ad_hoc={
            dt.date(2015, 4, 3): ("Good Friday (SIFMA Early Close)", True),
            dt.date(2018, 12, 5): ("National Day of Mourning (George H.W. Bush)", False),
            dt.date(2021, 4, 2): ("Good Friday (SIFMA Early Close)", True),
            dt.date(2023, 4, 7): ("Good Friday (SIFMA Early Close)", True),
        },
    ),
    "TARGET": CalendarRuleSpec(
        "TARGET", "TARGET2 Euro Area Interbank", "Frankfurt", "EU", "Europe/Berlin",
        fixed_rules=(
            (1, 1, "Unadjusted", "New Year's Day", 1999),
            (5, 1, "Unadjusted", "Labour Day", 2000),
            (12, 25, "Unadjusted", "Christmas Day", 1999),
            (12, 26, "Unadjusted", "Boxing Day", 2000),
        ),
        easter_rules=((-2, "Good Friday", 2000), (1, "Easter Monday", 2000)),
        ad_hoc={dt.date(1999, 12, 31): ("Y2K Transition Closure", False), dt.date(2001, 12, 31): ("Euro Cash Changeover", False)},
        valid_from_year=1999,
    ),
    "GBLO": CalendarRuleSpec(
        "GBLO", "United Kingdom (London Settlement)", "London", "GB", "Europe/London",
        fixed_rules=(
            (1, 1, "Following", "New Year's Day", None),
            (12, 25, "Following", "Christmas Day", None),
            (12, 26, "Following", "Boxing Day", None),
        ),
        nth_rules=((5, 0, 1, "Early May Bank Holiday", None), (5, 0, -1, "Spring Bank Holiday", None), (8, 0, -1, "Summer Bank Holiday", None)),
        easter_rules=((-2, "Good Friday", None), (1, "Easter Monday", None)),
        excluded=frozenset({dt.date(2020, 5, 4), dt.date(2022, 5, 30)}),
        ad_hoc={
            dt.date(2020, 5, 8): ("VE Day 75th Anniversary Bank Holiday", False),
            dt.date(2022, 6, 2): ("Spring Bank Holiday (Moved)", False),
            dt.date(2022, 6, 3): ("Platinum Jubilee Bank Holiday", False),
            dt.date(2022, 9, 19): ("State Funeral of Queen Elizabeth II", False),
            dt.date(2023, 5, 8): ("Coronation of King Charles III", False),
        },
    ),
    "JPTO": CalendarRuleSpec("JPTO", "Japan (Tokyo Settlement)", "Tokyo", "JP", "Asia/Tokyo", japan_rules=True),
    "CATO": CalendarRuleSpec(
        "CATO", "Canada (Toronto Settlement)", "Toronto", "CA", "America/Toronto",
        fixed_rules=(
            (1, 1, "Following", "New Year's Day", None),
            (5, 24, "PrecedingMonday", "Victoria Day", None),
            (7, 1, "Following", "Canada Day", None),
            (9, 30, "Following", "National Day for Truth and Reconciliation", 2021),
            (11, 11, "Following", "Remembrance Day", None),
            (12, 25, "Following", "Christmas Day", None),
            (12, 26, "Following", "Boxing Day", None),
        ),
        nth_rules=((2, 0, 3, "Family Day", 2008), (8, 0, 1, "Civic Holiday", None), (9, 0, 1, "Labour Day", None), (10, 0, 2, "Thanksgiving Day", None)),
        easter_rules=((-2, "Good Friday", None),),
    ),
    "AUSY": CalendarRuleSpec(
        "AUSY", "Australia (Sydney Settlement)", "Sydney", "AU", "Australia/Sydney",
        fixed_rules=(
            (1, 1, "Following", "New Year's Day", None),
            (1, 26, "Following", "Australia Day", None),
            (4, 25, "Unadjusted", "Anzac Day", None),
            (12, 25, "Following", "Christmas Day", None),
            (12, 26, "Following", "Boxing Day", None),
        ),
        nth_rules=((6, 0, 2, "King's Birthday", None), (8, 0, 1, "Bank Holiday", None), (10, 0, 1, "Labour Day", None)),
        easter_rules=((-2, "Good Friday", None), (1, "Easter Monday", None)),
        ad_hoc={
            dt.date(2022, 9, 22): ("National Day of Mourning (Queen Elizabeth II)", False),
            dt.date(2026, 4, 27): ("Anzac Day (Additional Public Holiday)", False),
            dt.date(2027, 4, 26): ("Anzac Day (Additional Public Holiday)", False),
        },
    ),
    "CHZU": CalendarRuleSpec(
        "CHZU", "Switzerland (Zurich Settlement)", "Zurich", "CH", "Europe/Zurich",
        fixed_rules=(
            (1, 1, "Unadjusted", "New Year's Day", None),
            (1, 2, "Unadjusted", "Berchtold's Day", None),
            (5, 1, "Unadjusted", "Labour Day", None),
            (8, 1, "Unadjusted", "Swiss National Day", None),
            (12, 25, "Unadjusted", "Christmas Day", None),
            (12, 26, "Unadjusted", "St. Stephen's Day", None),
        ),
        easter_rules=((-2, "Good Friday", None), (1, "Easter Monday", None), (39, "Ascension Day", None), (50, "Whit Monday", None)),
    ),
}


def generate_cc_tables(
    calendars: Sequence[str] | None = None,
    start_year: int = 2020,
    end_year: int = 2035,
) -> dict[str, dict[str, list[Any]]]:
    """Generate static ``CC_CALENDAR`` and ``CC_HOLIDAY`` tables in ``core_calendar::Store`` format."""
    if end_year < start_year:
        raise ValueError(f"end_year ({end_year}) must be >= start_year ({start_year})")
    names = list(STATUTORY_CALENDAR_SPECS) if calendars is None else [c.strip().upper() for c in calendars]
    cal_cols: dict[str, list[Any]] = {
        "CALENDAR_ID": [], "CALENDAR_NAME": [], "FINANCIAL_CENTRE": [],
        "COUNTRY_CODE": [], "TIME_ZONE": [], "WEEKEND_DAYS": [], "IS_ACTIVE": [],
    }
    hol_cols: dict[str, list[Any]] = {
        "HOLIDAY_ID": [], "CALENDAR_ID": [], "HOLIDAY_DATE": [],
        "HOLIDAY_YEAR": [], "HOLIDAY_NAME": [], "IS_OBSERVED": [], "IS_HALF_DAY": [],
    }
    for cid in names:
        if cid not in STATUTORY_CALENDAR_SPECS:
            raise KeyError(f"Unknown calendar generator spec {cid!r}")
        spec = STATUTORY_CALENDAR_SPECS[cid]
        if len(spec.calendar_id) > 8:
            raise ValueError(f"CALENDAR_ID {spec.calendar_id!r} exceeds CC_CALENDAR VARCHAR(8)")
        cal_cols["CALENDAR_ID"].append(spec.calendar_id)
        cal_cols["CALENDAR_NAME"].append(spec.calendar_name)
        cal_cols["FINANCIAL_CENTRE"].append(spec.financial_centre)
        cal_cols["COUNTRY_CODE"].append(spec.country_code)
        cal_cols["TIME_ZONE"].append(spec.time_zone)
        cal_cols["WEEKEND_DAYS"].append(spec.weekend_days)
        cal_cols["IS_ACTIVE"].append(True)
        for yr in range(start_year, end_year + 1):
            for h_date, (h_name, half) in spec.holidays_for_year(yr).items():
                hol_cols["HOLIDAY_ID"].append(f"H-{cid}-{h_date.isoformat()}")
                hol_cols["CALENDAR_ID"].append(cid)
                hol_cols["HOLIDAY_DATE"].append(h_date)
                hol_cols["HOLIDAY_YEAR"].append(h_date.year)
                hol_cols["HOLIDAY_NAME"].append(h_name)
                hol_cols["IS_OBSERVED"].append(True)
                hol_cols["IS_HALF_DAY"].append(half)
    return {"CC_CALENDAR": cal_cols, "CC_HOLIDAY": hol_cols}
