"""Tests for the forecasting job. The database test runs when FORECAST_DB_TEST=1 and a database with the roles exists."""

import os
import random
import uuid
from datetime import date, timedelta

import pytest

import forecast as f

TODAY = date(2026, 12, 25)  # a Friday


def weekly(days: int, weekday_plates: list[float], noise: float = 0.0, seed: int = 1, closed: set[int] = frozenset()):
    """Open days ending yesterday, with plates following a weekly pattern."""
    rng = random.Random(seed)
    out_days, values = [], []
    for back in range(days, 0, -1):
        d = TODAY - timedelta(days=back)
        if d.weekday() in closed:
            continue
        out_days.append(d)
        values.append(max(0.0, weekday_plates[d.weekday()] + rng.uniform(-noise, noise)))
    return out_days, values


PATTERN = [10, 10, 11, 12, 18, 30, 26]  # quiet early week, busy weekend


def test_a_clear_weekly_pattern_is_learned_and_beats_last_week():
    days, values = weekly(84, PATTERN, noise=3)
    results = f.forecast(days, values, TODAY, set(range(7)))
    assert [r.for_day for r in results] == [TODAY + timedelta(days=i) for i in range(1, 8)]
    saturday = next(r for r in results if r.for_day.weekday() == 5)
    tuesday = next(r for r in results if r.for_day.weekday() == 1)
    assert 25 <= saturday.expected <= 35
    assert 6 <= tuesday.expected <= 14
    assert saturday.model_error < saturday.baseline_error  # so the API would show it
    for r in results:
        assert r.low <= r.expected <= r.high and r.low >= 0
    assert "Saturdays usually sell about" in saturday.explanation and "more than an average day" in saturday.explanation
    assert "same day last week" in saturday.explanation and len(saturday.explanation) <= 400


def test_too_little_history_gives_no_forecast():
    days, values = weekly(30, PATTERN)
    assert f.forecast(days, values, TODAY, set(range(7))) == []


def test_a_dish_that_barely_sells_gives_no_forecast():
    days, values = weekly(84, [0] * 7)
    values[-3] = 1
    assert f.forecast(days, values, TODAY, set(range(7))) == []


def test_closed_days_are_left_out_not_counted_as_zero():
    days, values = weekly(98, PATTERN, noise=1, closed={0})  # shut on Mondays
    assert all(d.weekday() != 0 for d in days)
    results = f.forecast(days, values, TODAY, {d.weekday() for d in days})
    assert results and all(r.for_day.weekday() != 0 for r in results)
    assert len(results) == 6


def test_the_baseline_is_the_same_weekday_a_week_before():
    days = [TODAY - timedelta(days=i) for i in (16, 8, 7, 1)]
    values = [3.0, 5.0, 9.0, 4.0]
    assert f.baseline(days, values, 1) is None  # nothing on the same weekday before it
    assert f.baseline(days, values, 3) == 5.0   # TODAY-8 is the same weekday as TODAY-1


def test_series_fills_open_days_from_the_first_sale():
    open_days = [date(2026, 12, d) for d in (1, 2, 3, 5, 6)]
    days, values = f.series([(date(2026, 12, 2), 4), (date(2026, 12, 6), 1)], open_days)
    assert days == open_days[1:]
    assert values == [4.0, 0.0, 0.0, 1.0]


def test_smoothing_follows_a_level_change():
    s = f.State(level=10.0, season=[0.0] * 7)
    for i in range(30):
        f.step(s, TODAY + timedelta(days=i), 20.0, 0.3, 0.1)
    assert 18 < s.level + s.season[0] <= 20.5


def test_quantile_interpolates():
    assert f.quantile([1, 2, 3, 4, 5], 0.8) == pytest.approx(4.2)
    assert f.quantile([], 0.8) == 0.0


def test_no_password_stops_the_job(monkeypatch):
    monkeypatch.delenv("FORECAST_PASSWORD", raising=False)
    with pytest.raises(SystemExit, match="FORECAST_PASSWORD"):
        f.connect()


# ---- Against a real database ---------------------------------------------------------------------------------------

needs_db = pytest.mark.skipif(os.environ.get("FORECAST_DB_TEST") != "1", reason="set FORECAST_DB_TEST=1 with PGHOST and superuser PGUSER/PGPASSWORD")


def seed(admin, plan: str) -> tuple[uuid.UUID, uuid.UUID]:
    t, b, m = uuid.uuid4(), uuid.uuid4(), uuid.uuid4()
    admin.execute("INSERT INTO tenant (id, slug, name, status) VALUES (%s, %s, 'Forecast test', 'ACTIVE')", (t, f"f-{t}"))
    admin.execute("INSERT INTO subscription (tenant_id, plan_code, cycle, status, period_start, period_end) VALUES (%s, %s, 'MONTHLY', 'ACTIVE', now(), now() + interval '1 month')", (t, plan))
    admin.execute("INSERT INTO branch (id, tenant_id, name, line1, city, state_code, pin_code) VALUES (%s, %s, 'Main', '1 MG Road', 'Bengaluru', '29', '560001')", (b, t))
    admin.execute("INSERT INTO menu_category (id, tenant_id, name) VALUES (%s, %s, 'Mains')", (m, t))
    admin.execute("INSERT INTO menu_item (id, tenant_id, category_id, name, diet, price_paise, tax_code) VALUES (%s, %s, %s, 'Thali', 'VEG', 20000, 'RESTAURANT_5')", (m, t, m))
    days, values = weekly(84, PATTERN, noise=2)
    for d, v in zip(days, values):
        admin.execute("INSERT INTO item_daily (tenant_id, branch_id, menu_item_id, day, quantity, revenue_paise) VALUES (%s, %s, %s, %s, %s, %s)",
                      (t, b, m, d, round(v), round(v) * 20000))
    return t, m


@needs_db
def test_the_job_writes_forecasts_only_for_elite_plus(monkeypatch):
    import psycopg

    monkeypatch.setenv("FORECAST_PASSWORD", os.environ.get("FORECAST_PASSWORD", "forecast"))
    with psycopg.connect(dbname="platform", autocommit=True) as admin:
        plus, _ = seed(admin, "ELITE_PLUS")
        elite, _ = seed(admin, "ELITE")
        with f.connect() as conn:
            counts = f.run_once(conn, TODAY)
            # The job's role cannot see restaurants outside Elite Plus, nor anything but daily dish sales.
            assert conn.execute("SELECT count(*) FROM item_daily WHERE tenant_id = %s", (elite,)).fetchone()[0] == 0
            with pytest.raises(psycopg.errors.InsufficientPrivilege):
                conn.execute("SELECT 1 FROM orders LIMIT 1")
        assert counts["restaurants"] >= 1 and counts["shown"] >= 1
        rows = admin.execute("SELECT count(*), bool_and(is_shown), min(history_days) FROM forecast WHERE tenant_id = %s AND made_on = %s", (plus, TODAY)).fetchone()
        assert rows[0] == 7 and rows[1] is True and rows[2] >= 70
        assert admin.execute("SELECT count(*) FROM forecast WHERE tenant_id = %s", (elite,)).fetchone()[0] == 0
        run = admin.execute("SELECT outcome, finished_at IS NOT NULL FROM forecast_run ORDER BY started_at DESC LIMIT 1").fetchone()
        assert run == ("OK", True)
        # Running again the same night replaces the night's forecasts rather than doubling them.
        with f.connect() as conn:
            f.run_once(conn, TODAY)
        assert admin.execute("SELECT count(*) FROM forecast WHERE tenant_id = %s AND made_on = %s", (plus, TODAY)).fetchone()[0] == 7
