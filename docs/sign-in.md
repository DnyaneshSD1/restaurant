# Sign-in and access

## Ways in

| Way | For | Leads to |
|---|---|---|
| Mobile number and one-time code | Anyone | Customer view, plus any jobs the person has |
| Email and password | Owners, admins, Super Admin | Their restaurant, or the Super Admin portal |
| Mobile number and password | Staff | Their job's screen, with no role question |
| Invitation link | New owners and employees | Their restaurant, after choosing a password |

One match opens at once; several show a chooser that lists only real ones. If two-step sign-in is on, every way into a restaurant asks for it, including the one-time code. Super Admin opens only with email, password and two-step sign-in, which must be set up at the first sign-in.

## A customer scanning a table

```mermaid
sequenceDiagram
  actor Customer
  participant App as App or website
  participant API
  Customer->>App: scan QR
  App->>API: GET /qr/{publicId}
  API-->>App: restaurant name and logo, no menu
  App->>API: POST /auth/codes, then /auth/codes/verify
  API-->>App: signed in
  App->>API: POST /qr/{publicId}/sessions
  API-->>App: table session and this restaurant's menu
```

## Sessions

- Access tokens last 10 minutes and name one place: customer, one restaurant, or Super Admin.
- The refresh token is swapped on each use; only its hash is stored. Using an old one ends the session. Two tabs refreshing within 10 seconds are not treated as theft.
- Signing out, suspending a restaurant, changing a password and erasing an account end tokens at once through Redis. If Redis is down they end within 10 minutes instead.
- A changed role takes effect at the next refresh.

## Limits

| What | Limit |
|---|---|
| One-time codes | 1 in 30 seconds, 6 an hour for a number, 300 an hour from an address, because guests on one Wi-Fi share it |
| Wrong guesses of a code | 5, then it is cancelled |
| Passwords | 10 tries in 15 minutes for an account, 60 from an address |
| Two-step codes | 10 in 15 minutes; each code works once |

## Pending, suspended, expired

| State | Owner | Staff |
|---|---|---|
| Registration pending | Can look in; only `subscription.manage` | None yet |
| Suspended | Same, so the subscription can be settled | Cannot sign in |
| Subscription expired | Can read everything and finish open work | Same; new work answers 402 |
