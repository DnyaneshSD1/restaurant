# Sign-in flows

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

Someone already signed in goes from the scan to the menu. The session ends when the bill closes, so a saved link cannot order from home.

## Staff

Mobile and password opens the right screen at once: the role comes from the employee's membership. A person employed by two restaurants picks the restaurant, never a role. After a one-time code, the chooser lists only what the account really has.

## Tokens

- Access tokens last 10 minutes and name one restaurant membership.
- Refresh tokens are swapped on each use and stored only as hashes. Reuse of an old one ends that session.
- Browsers use HttpOnly cookies and a CSRF header. Phones use the system keystore.
- New owners and employees set their own password from a single-use invitation. Nobody ever knows another person's password, so the brief's "initial admin credentials" became an invitation.
