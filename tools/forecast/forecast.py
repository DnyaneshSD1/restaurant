"""Nightly dish forecasts for Elite Plus restaurants.

For each branch and dish it fits a small weekday-seasonal smoothing model to daily plates sold, tests it on the last
14 open days against the simple rule "same weekday last week", and writes a forecast for the next seven days with an
80% range and a sentence explaining it. The API shows a forecast only when the model beat that rule
(forecast.is_shown), so a restaurant never sees a forecast that is worse than guessing from last week.

It connects as the app_forecast role, which can read daily dish sales and write forecasts for Elite Plus restaurants
and nothing else: no orders, customers or payments. Settings come from the usual libpq variables (PGHOST, PGPORT,
PGDATABASE); the role's password from FORECAST_PASSWORD, never from the command line.

    python forecast.py            # run once, now
    python forecast.py --nightly  # run every night at 02:15 India time
"""

from __future__ import annotations

import argparse
import logging
import math
import os
import sys
import time
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

INDIA = ZoneInfo("Asia/Kolkata")
MODEL = "weekday-smoothing-v1"
MIN_HISTORY = 28   # open days of the branch since the dish first sold
MIN_SOLD_DAYS = 7  # days the dish actually sold
BACKTEST = 14      # last open days held back to test the model
HORIZON = 7        # days ahead
GRID = [(a, g) for a in (0.1, 0.2, 0.3) for g in (0.05, 0.1, 0.2)]
WEEKDAYS = ["Mondays", "Tuesdays", "Wednesdays", "Thursdays", "Fridays", "Saturdays", "Sundays"]

log = logging.getLogger("forecast")


# ---- The model: plain Python, so it is easy to read and test -------------------------------------------------------

@dataclass
class State:
    level: float
    season: list[float]  # one adjustment per weekday, Monday first


def start_state(days: list[date], values: list[float]) -> State:
    """Level is the mean of the first four weeks; each weekday's adjustment is how far its days sat from it."""
    first = values[:MIN_HISTORY]
    level = sum(first) / len(first)
    season = [0.0] * 7
    for w in range(7):
        same = [v - level for d, v in zip(days[:MIN_HISTORY], first) if d.weekday() == w]
        season[w] = sum(same) / len(same) if same else 0.0
    return State(level, season)


def step(s: State, day: date, value: float, alpha: float, gamma: float) -> float:
    """Predicts one day, then learns from what happened. Returns the prediction made before seeing the value."""
    w = day.weekday()
    predicted = s.level + s.season[w]
    new_level = alpha * (value - s.season[w]) + (1 - alpha) * s.level
    s.season[w] = gamma * (value - new_level) + (1 - gamma) * s.season[w]
    s.level = new_level
    return predicted


def run(days: list[date], values: list[float], alpha: float, gamma: float) -> tuple[State, list[float]]:
    """Fits on the whole series, returning the final state and the one-step errors after the first four weeks."""
    s = start_state(days, values)
    errors = []
    for i, (d, v) in enumerate(zip(days, values)):
        p = step(s, d, v, alpha, gamma)
        if i >= MIN_HISTORY:
            errors.append(v - max(0.0, p))
    return s, errors


def choose(days: list[date], values: list[float]) -> tuple[float, float]:
    """The smoothing pair with the smallest one-step error on the training days."""
    best = None
    for alpha, gamma in GRID:
        _, errors = run(days, values, alpha, gamma)
        score = sum(abs(e) for e in errors) / len(errors) if errors else math.inf
        if best is None or score < best[0]:
            best = (score, alpha, gamma)
    return best[1], best[2]


def baseline(days: list[date], values: list[float], i: int) -> float | None:
    """'Same weekday last week': the most recent earlier open day on the same weekday, within 14 days."""
    for j in range(i - 1, -1, -1):
        if (days[i] - days[j]).days > 14:
            return None
        if days[j].weekday() == days[i].weekday():
            return values[j]
    return None


def quantile(values: list[float], q: float) -> float:
    v = sorted(values)
    if not v:
        return 0.0
    pos = q * (len(v) - 1)
    lo, hi = math.floor(pos), math.ceil(pos)
    return v[lo] + (v[hi] - v[lo]) * (pos - lo)


@dataclass
class Result:
    for_day: date
    expected: float
    low: float
    high: float
    model_error: float
    baseline_error: float
    explanation: str
    history_days: int


def forecast(days: list[date], values: list[float], today: date, open_weekdays: set[int]) -> list[Result]:
    """Forecasts for the next HORIZON days, or none when there is too little history.

    `days` are the branch's open days since the dish first sold (closed days are left out, not counted as zero),
    `values` the plates sold on each. Days the branch did not open on in recent weeks get no forecast.
    """
    if len(days) < MIN_HISTORY + BACKTEST or sum(1 for v in values if v > 0) < MIN_SOLD_DAYS:
        return []
    split = len(days) - BACKTEST
    alpha, gamma = choose(days[:split], values[:split])
    s, _ = run(days[:split], values[:split], alpha, gamma)
    model_errors, base_errors, residuals = [], [], []
    for i in range(split, len(days)):
        b = baseline(days, values, i)
        p = max(0.0, step(s, days[i], values[i], alpha, gamma))
        residuals.append(abs(values[i] - p))
        if b is not None:  # both judged on the same days
            model_errors.append(abs(values[i] - p))
            base_errors.append(abs(values[i] - b))
    if not model_errors:
        return []
    model_error = sum(model_errors) / len(model_errors)
    base_error = sum(base_errors) / len(base_errors)
    spread = quantile(residuals, 0.8)
    out = []
    for ahead in range(1, HORIZON + 1):
        d = today + timedelta(days=ahead)
        if d.weekday() not in open_weekdays:
            continue
        expected = max(0.0, s.level + s.season[d.weekday()])
        low, high = max(0.0, expected - spread), expected + spread
        out.append(Result(d, round(expected, 2), round(low, 2), round(high, 2), round(model_error, 4), round(base_error, 4),
                          explain(s, d, len(days), model_error, base_error), len(days)))
    return out


def explain(s: State, d: date, history: int, model_error: float, base_error: float) -> str:
    """One or two sentences a restaurant owner can check against what they know."""
    words = f"Based on {history} open days of sales."
    effect = s.season[d.weekday()]
    if s.level > 0.5 and abs(effect) / s.level >= 0.15:
        share = round(abs(effect) / s.level * 100)
        words += f" {WEEKDAYS[d.weekday()]} usually sell about {share}% {'more' if effect > 0 else 'less'} than an average day."
    words += (f" Over the last {BACKTEST} open days it was off by {model_error:.1f} plates a day on average,"
              f" against {base_error:.1f} for 'same day last week'.")
    return words[:400]


# ---- Reading and writing --------------------------------------------------------------------------------------------

def series(rows: list[tuple[date, float]], open_days: list[date]) -> tuple[list[date], list[float]]:
    """A dish's daily plates over the branch's open days, from its first sale, with zeros where it did not sell."""
    sold = {d: float(q) for d, q in rows}
    first = min(sold) if sold else None
    days = [d for d in open_days if first is not None and d >= first]
    return days, [sold.get(d, 0.0) for d in days]


def connect():
    import psycopg  # imported here so the model can be tested without the driver

    password = os.environ.get("FORECAST_PASSWORD")
    if not password:
        sys.exit("Set FORECAST_PASSWORD to the app_forecast role's password.")
    return psycopg.connect(user=os.environ.get("FORECAST_USER", "app_forecast"), password=password,
                           dbname=os.environ.get("PGDATABASE", "platform"), application_name="forecast", autocommit=True)


def run_once(conn, today: date | None = None) -> dict:
    """Forecasts every Elite Plus restaurant. Each restaurant is its own transaction, so one failure spoils nothing else."""
    today = today or datetime.now(INDIA).date()
    with conn.transaction():
        run_id = conn.execute("INSERT INTO forecast_run (made_on) VALUES (%s) RETURNING id", (today,)).fetchone()[0]
    counts = {"restaurants": 0, "series": 0, "shown": 0}
    problem = None
    tenants = [r[0] for r in conn.execute("SELECT tenant_id FROM forecast_tenants()").fetchall()]
    for tenant in tenants:
        try:
            with conn.transaction():
                series_count, shown = forecast_tenant(conn, tenant, today)
            counts["restaurants"] += 1
            counts["series"] += series_count
            counts["shown"] += shown
        except Exception as e:  # noqa: BLE001 - one restaurant must not stop the rest
            log.exception("Forecast failed for one restaurant")
            problem = f"{type(e).__name__} for at least one restaurant; see the job's log."
    with conn.transaction():
        conn.execute("UPDATE forecast_run SET finished_at = now(), restaurants = %s, series = %s, shown = %s, outcome = %s, problem = %s WHERE id = %s",
                     (counts["restaurants"], counts["series"], counts["shown"], "FAILED" if problem else "OK", problem, run_id))
    log.info("Forecasts made: %s", counts)
    return counts


def forecast_tenant(conn, tenant, today: date) -> tuple[int, int]:
    # Whole days only: today's sales are still coming in. Eight months is plenty for weekday patterns.
    rows = conn.execute("""SELECT branch_id, menu_item_id, day, quantity FROM item_daily
                            WHERE tenant_id = %s AND day < %s AND day >= %s ORDER BY branch_id, day""",
                        (tenant, today, today - timedelta(days=240))).fetchall()
    by_branch: dict = {}
    for branch, item, day, quantity in rows:
        b = by_branch.setdefault(branch, {"days": set(), "items": {}})
        b["days"].add(day)
        b["items"].setdefault(item, []).append((day, quantity))
    conn.execute("DELETE FROM forecast WHERE tenant_id = %s AND made_on = %s", (tenant, today))
    made, shown = 0, 0
    for branch, b in by_branch.items():
        open_days = sorted(b["days"])
        recent = [d for d in open_days if d >= today - timedelta(days=56)]
        open_weekdays = {d.weekday() for d in recent}
        for item, item_rows in b["items"].items():
            days, values = series(item_rows, open_days)
            results = forecast(days, values, today, open_weekdays)
            if results:
                made += 1
                shown += results[0].model_error < results[0].baseline_error
            for r in results:
                conn.execute("""INSERT INTO forecast (tenant_id, branch_id, menu_item_id, for_day, made_on, expected, low, high, model, model_error, baseline_error,
                                                      explanation, history_days)
                                VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)""",
                             (tenant, branch, item, r.for_day, today, r.expected, r.low, r.high, MODEL, r.model_error, r.baseline_error, r.explanation, r.history_days))
    return made, shown


def nightly(at_hour: int = 2, at_minute: int = 15) -> None:
    while True:
        now = datetime.now(INDIA)
        target = now.replace(hour=at_hour, minute=at_minute, second=0, microsecond=0)
        if target <= now:
            target += timedelta(days=1)
        time.sleep((target - now).total_seconds())
        try:
            with connect() as conn:
                run_once(conn)
        except Exception:  # noqa: BLE001 - try again tomorrow
            log.exception("Forecast run failed")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--nightly", action="store_true", help="keep running, once a night at 02:15 India time")
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    if args.nightly:
        nightly()
        return 0
    with connect() as conn:
        run_once(conn)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
