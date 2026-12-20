# Decisions

Agreed on 20 December 2026. Change one by adding a new entry that names the old one.

| # | Question | Decision | What it means in the build |
|---|---|---|---|
| 1 | Marketplace or ordering tool? | QR and restaurant links first. Discovery waits for a CA's written opinion | `GET /public/restaurants` sits behind the `discovery.enabled` flag |
| 2 | Who receives payment? | Each restaurant's own Razorpay account | `gateway_account` per restaurant; each has its own webhook address. We never hold their money |
| 3 | Branch and staff limits? | Charge per branch | Plan price x active branches (`subscription_branch`). No branch or staff cap |
| 4 | Unassigned features? | Kitchen, waiter and roles in every plan; own delivery from Pro | See `generated/feature-matrix.md` |
| 5 | Payment tracking on Basic and Pro? | They mark a bill settled, nothing more | `bill.settled_offline`; payments, refunds and registers need Elite |
| 6 | When does a QR customer verify? | Before the menu | `GET /qr/{id}` names the restaurant only; the menu needs a verified phone |
| 7 | Public page rendering? | React Router framework mode, server-rendered | `web/` |
| 8 | Split the order status? | One status field | `orders.status` holds all 11 values, including `REFUNDED` |
| 9 | Kafka or RabbitMQ? | Kafka from the start | See `events.md`. The outbox table stays, so an order is never saved without its event |
| 10 | Zomato and Swiggy? | Apply directly now; middleware if approval is slow | One adapter interface, three providers |
| 11 | Python forecasting? | Yes, one nightly job | Reads `item_daily`, writes `forecast` |
| 12 | Elite annual price? | ₹6,799 | `plan_price` |

## How I read three of them

- **Per branch (3).** The full plan price applies to each active branch, and all branches share one plan. The limits offered in the first option, including staff limits, are gone. The AI question limit (300 a month per restaurant) is kept because each question has a running cost.
- **One status (8).** Your brief also lists a payment status on the order and lets chefs mark single dishes, so `payment_status` and `order_item.prep` exist beside the one order status. `REFUNDED` means a full refund; the earlier path stays in `order_event`.
- **Delivery that fails.** A rider may be unable to deliver, so `OUT_FOR_DELIVERY` can move to `CANCELLED` with a reason.
