"""Fills a local database with restaurants for the load test: owners and waiters who can sign in, branches, menus and
tables made through the API as an owner would, and weeks of past orders written straight into the tables.

Never run this against a real environment: it refuses any database that is not on this machine.

    OWNER_PASSWORD=... python3 perf/seed.py --restaurants 20 --days 60
The API must be running on http://localhost:8080 with platform.security.sign-ins-per-address raised (see docs/performance.md).
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import sys
import time
import urllib.request
import uuid
from pathlib import Path

PASSWORD = "load test sentence, never a real one"
API = os.environ.get("API", "http://localhost:8080/api/v1")


def call(method: str, path: str, body: dict | None = None, token: str | None = None) -> dict:
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(API + path, data=data, method=method, headers={"Content-Type": "application/json", "X-Client": "app"})
    if token:
        request.add_header("Authorization", f"Bearer {token}")
    with urllib.request.urlopen(request, timeout=30) as r:
        return json.loads(r.read() or b"{}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--restaurants", type=int, default=20)
    parser.add_argument("--days", type=int, default=60)
    parser.add_argument("--orders-per-day", type=int, default=120, help="per branch, on an average day")
    parser.add_argument("--out", default="perf/target/accounts.csv")
    args = parser.parse_args()

    host = os.environ.get("PGHOST", "localhost")
    if host not in ("localhost", "127.0.0.1"):
        sys.exit("The load-test seed only runs against a database on this machine.")
    import psycopg
    from argon2 import PasswordHasher

    # The same settings as the API's Argon2 encoder, so it accepts these hashes.
    hashed = PasswordHasher(time_cost=2, memory_cost=16384, parallelism=1, hash_len=32, salt_len=16).hash(PASSWORD)
    run = uuid.uuid4().hex[:6]
    accounts = []
    with psycopg.connect(host=host, dbname="platform", user="platform_owner", password=os.environ["OWNER_PASSWORD"], autocommit=True) as db:
        for i in range(args.restaurants):
            tenant = uuid.uuid4()
            db.execute("INSERT INTO tenant (id, slug, name, status) VALUES (%s, %s, %s, 'ACTIVE')", (tenant, f"load-{run}-{i}", f"Load Kitchen {i + 1}"))
            db.execute("INSERT INTO subscription (tenant_id, plan_code, cycle, status, period_start, period_end) VALUES (%s, 'ELITE_PLUS', 'MONTHLY', 'ACTIVE', now(), now() + interval '1 month')", (tenant,))
            people = {}
            for role in ("OWNER", "WAITER"):
                person = uuid.uuid4()
                email = f"{role.lower()}-{run}-{i}@load.test"
                db.execute("INSERT INTO user_account (id, phone_e164, phone_verified_at, email, email_verified_at, full_name) VALUES (%s, %s, now(), %s, now(), %s)",
                           (person, f"+9198{abs(hash((run, i, role))) % 10**8:08d}", email, f"{role.title()} {i + 1}"))
                db.execute("INSERT INTO credential (user_id, password_hash) VALUES (%s, %s)", (person, hashed))
                db.execute("INSERT INTO membership (tenant_id, user_id, role_id) SELECT %s, %s, id FROM role WHERE code = %s AND tenant_id IS NULL", (tenant, person, role))
                people[role] = email

            token = call("POST", "/auth/email", {"email": people["OWNER"], "password": PASSWORD})["data"]["accessToken"]
            tax = call("POST", "/tax-registrations", {"legalName": f"Load Kitchen {i + 1} LLP", "gstin": "29ABCDE1234F1Z5", "stateCode": "29", "scheme": "REGULAR"}, token)["data"]["id"]
            address = {"line1": "12 MG Road", "city": "Bengaluru", "stateCode": "29", "pinCode": "560001"}
            branches = [call("POST", "/branches", {"name": name, "address": address, "taxRegistrationId": tax, "status": "OPEN"}, token)["data"]["id"] for name in ("Indiranagar", "Koramangala")]
            dishes = []
            for c, category in enumerate(("Starters", "Mains", "Breads", "Desserts")):
                cid = call("POST", "/menu/categories", {"name": category, "position": c, "visible": True}, token)["data"]["id"]
                for d in range(6):
                    price = 8000 + ((c * 6 + d) * 2300) % 32000
                    dishes.append((call("POST", "/menu/items", {"categoryId": cid, "name": f"{category[:-1]} {d + 1}", "diet": "VEG", "price": price, "taxCode": "RESTAURANT_5"}, token)["data"]["id"], price))
            tables = {b: [call("POST", "/tables", {"branchId": b, "label": f"T{t + 1}", "seats": 4, "active": True}, token)["data"]["id"] for t in range(15)] for b in branches}
            db.execute("""INSERT INTO membership_branch (tenant_id, membership_id, branch_id)
                          SELECT m.tenant_id, m.id, %s FROM membership m JOIN user_account u ON u.id = m.user_id WHERE m.tenant_id = %s AND u.email = %s""", (branches[0], tenant, people["WAITER"]))

            # Past orders, straight into the tables: about orders-per-day a branch, busier at lunch, dinner and weekends.
            # updated_at stays "now", so the API's summary job notices the days and works them out.
            db.execute("ALTER TABLE orders DISABLE TRIGGER USER")
            try:
                with db.transaction():
                    db.execute("SELECT set_config('app.tenant_id', %s, true)", (str(tenant),))
                    for b in branches:
                        db.execute("""
                            WITH slots AS (
                              SELECT d, h, (%(per_day)s * CASE WHEN h IN (13, 14, 20, 21) THEN 0.16 WHEN h IN (12, 15, 19, 22) THEN 0.08 ELSE 0.02 END
                                            * CASE WHEN extract(isodow FROM d) IN (6, 7) THEN 1.4 ELSE 1.0 END)::int AS n
                                FROM generate_series(current_date - %(days)s, current_date - 1, interval '1 day') d, generate_series(11, 23) h)
                            INSERT INTO orders (id, tenant_id, branch_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key, status, created_at)
                            SELECT gen_random_uuid(), %(tenant)s, %(branch)s, 'L' || to_char(d, 'YYMMDD') || '-' || h || '-' || k, 'DINE_IN', 'WAITER', 'RESTAURANT_PAYS', 0, 0,
                                   gen_random_uuid()::text, CASE WHEN k %% 40 = 0 THEN 'CANCELLED' ELSE 'COMPLETED' END,
                                   (d + make_interval(hours => h, mins => (k * 7) %% 60)) AT TIME ZONE 'Asia/Kolkata'
                              FROM slots, generate_series(1, greatest(n, 1)) k""",
                                   {"per_day": args.orders_per_day, "days": args.days, "tenant": tenant, "branch": b})
                    db.execute("""
                        INSERT INTO order_item (tenant_id, order_id, menu_item_id, name, quantity, unit_paise, tax_bps)
                        SELECT o.tenant_id, o.id, d.id, m.name, 1 + (abs(hashtext(o.id::text || d.n)) %% 2), d.price, 500
                          FROM orders o
                          CROSS JOIN LATERAL (SELECT n, (%(ids)s::uuid[])[1 + abs(hashtext(o.id::text || n)) %% %(count)s] AS id,
                                                    (%(prices)s::bigint[])[1 + abs(hashtext(o.id::text || n)) %% %(count)s] AS price
                                                FROM generate_series(1, 1 + abs(hashtext(o.id::text)) %% 3) n) d
                          JOIN menu_item m ON m.tenant_id = o.tenant_id AND m.id = d.id
                         WHERE o.tenant_id = %(tenant)s AND o.number LIKE 'L%%'""",
                               {"tenant": tenant, "ids": [x for x, _ in dishes], "prices": [p for _, p in dishes], "count": len(dishes)})
                    db.execute("ANALYZE order_item")  # fresh statistics, or the update below plans badly on a newly filled table
                    db.execute("""UPDATE orders o SET subtotal_paise = s.total, tax_paise = round(s.total * 0.05)
                                    FROM (SELECT order_id, sum(line_paise) AS total FROM order_item WHERE tenant_id = %s GROUP BY 1) s
                                   WHERE o.tenant_id = %s AND o.id = s.order_id""", (tenant, tenant))
            finally:
                db.execute("ALTER TABLE orders ENABLE TRIGGER USER")
            count = db.execute("SELECT count(*) FROM orders WHERE tenant_id = %s", (tenant,)).fetchone()[0]
            print(f"Restaurant {i + 1}: {count} past orders", flush=True)
        # Every seeded restaurant whose past orders are in, including ones from earlier runs.
        accounts = [dict(zip(("owner", "waiter", "branch", "table", "dishA", "dishB", "dishC"), row)) for row in db.execute("""
            SELECT (SELECT u.email FROM membership m JOIN user_account u ON u.id = m.user_id JOIN role r ON r.id = m.role_id WHERE m.tenant_id = t.id AND r.code = 'OWNER'),
                   (SELECT u.email FROM membership m JOIN user_account u ON u.id = m.user_id JOIN role r ON r.id = m.role_id WHERE m.tenant_id = t.id AND r.code = 'WAITER'),
                   b.id, (SELECT id FROM dining_table WHERE tenant_id = t.id AND branch_id = b.id ORDER BY label LIMIT 1),
                   (SELECT id FROM menu_item WHERE tenant_id = t.id ORDER BY name LIMIT 1),
                   (SELECT id FROM menu_item WHERE tenant_id = t.id ORDER BY name OFFSET 7 LIMIT 1),
                   (SELECT id FROM menu_item WHERE tenant_id = t.id ORDER BY name OFFSET 13 LIMIT 1)
              FROM tenant t JOIN LATERAL (SELECT id FROM branch WHERE tenant_id = t.id ORDER BY name LIMIT 1) b ON true
             WHERE t.slug LIKE 'load-%%' AND EXISTS (SELECT 1 FROM orders o WHERE o.tenant_id = t.id AND o.subtotal_paise > 0)
             ORDER BY t.slug""").fetchall()]
        Path(args.out).parent.mkdir(parents=True, exist_ok=True)
        with open(args.out, "w", newline="") as f:
            writer = csv.DictWriter(f, fieldnames=list(accounts[0]))
            writer.writeheader()
            writer.writerows(accounts)
        # The API's summary job reworks every changed day within a minute or two; reports are read only after that.
        # A run of that job which started after the last order was written has finished once its mark passes this moment.
        seeded = db.execute("SELECT now()").fetchone()[0]
        start = time.time()
        while time.time() - start < 900:
            if db.execute("SELECT read_until > %s FROM rollup_state", (seeded,)).fetchone()[0]:
                break
            time.sleep(5)
        print(f"Wrote {args.out}; summaries caught up in {time.time() - start:.0f}s", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
