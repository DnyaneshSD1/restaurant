# Security

How the platform meets section 15 of the brief, how it is tested, and what still needs a person's review before a pilot.

## Controls

| Requirement | How | Where it is tested |
|---|---|---|
| Tenant isolation | PostgreSQL row-level security on every restaurant table, keyed on a transaction setting the API cannot forget (`TenantTransactions`); separate database roles for requests, the outbox relay, Super Admin and the forecast job | `db/tests/rules_test.sql` (167 rules), tenant tests in every backend module, `InsightsTest` for the assistant's tools |
| Short-lived tokens, refresh rotation | HS256 access tokens of a few minutes; refresh tokens rotated on every use, and a reused one ends the whole session | `SessionTest` |
| Forged, unsigned or edited tokens | Only HS256 with the server's key is accepted; `alg: none`, other keys and edited claims are refused | `ProductionReadinessTest` |
| Browser tokens | HttpOnly, Secure, SameSite cookies; a CSRF token for changes from the browser | `SessionTest` |
| Passwords | Argon2id; length and common-password checks; a wrong password and an unknown address look the same | `RulesTest`, `SignInTest` |
| Brute force and rate limits | Redis counters per address and per account (sign-in, codes, resets, QR); AWS WAF limits per address on sign-in, QR and all traffic; nginx limits locally | `SignInTest`, WAF rules in `modules/app/waf.tf` |
| OTP and two-step sign-in | Six-digit codes that work once and lock after five wrong guesses; TOTP for Super Admin and on request | `SignInTest`, `RulesTest` |
| Roles and permissions | Permission checks on every operation, matching the contract's `x-access`; plan checks matching `x-feature` | `ContractTest`, waiter and manager tests across modules |
| CORS and CSRF | No cross-origin access at all (the website and API share one address) | `ProductionReadinessTest` |
| Secure headers | `nosniff`, `X-Frame-Options: DENY`, `no-store` on the API; HSTS at the edge | `ProductionReadinessTest` |
| Input validation, SQL injection, XSS | Bean validation on every input; parameterised SQL only; React escapes output; no HTML from users is rendered; AWS WAF's SQL-injection and common rule sets in front | Validation tests across modules; CodeQL |
| Errors | One error shape with a correlation ID, never a stack trace or SQL message | `ProductionReadinessTest`, `ApplicationTest` |
| File uploads | Size and type checked, images re-encoded and stripped of location data, stored privately and served through CloudFront | storage tests |
| Webhooks | Provider signatures verified before anything is read; each event processed once | payment, delivery-app and Borzo tests |
| Audit log | Super Admin actions and sensitive changes recorded with who, before and after | audit tests |
| Sensitive data | Personal data sealed at rest with `DATA_KEY`; logs carry none; card details never reach the platform (Razorpay's checkout takes them) | `PersonalDataTest` |
| Metrics and health | Health and metrics only on a private port; the load balancer answers 404 for `/actuator` | `ProductionReadinessTest`, deploy smoke test |
| AI | The assistant reads only through tenant-scoped tools returning totals; no customer or payment data leaves for a model | `InsightsTest` |
| Secrets | None in the repository; Secrets Manager in AWS; database roles never see each other's passwords; only the migration task holds the owner's | `.gitignore`, `deploy-environment.yml` |
| Infrastructure | Private subnets for tasks, no route out for data stores, encryption at rest (KMS) and in transit (TLS to RDS, Redis, MSK and the load balancer, TLS 1.2+), S3 blocked from the public, VPC flow logs of rejected traffic, load balancer access logs | Trivy configuration scan |

## Automated security testing

| What | When | Blocks a merge? |
|---|---|---|
| Backend security tests (tokens, headers, CORS, errors, metrics privacy, isolation) | Every CI run | Yes |
| Database rules (`db/tests`) | Every CI run | Yes |
| `npm audit` for the website's production dependencies (high and above) | Every CI run | Yes |
| CodeQL (Java, TypeScript, Python, security-extended queries) | Push, pull request, weekly | No; findings in the Security tab |
| Trivy: known vulnerabilities in Maven, npm, pub and pip dependencies | Push, pull request, weekly | No; findings in the Security tab |
| Trivy: misconfigurations in Terraform and Dockerfiles | Push, pull request, weekly | No; findings in the Security tab |
| OWASP ZAP baseline against the running website and API | Push, pull request, weekly | No; the report is attached to the run |
| ECR image scanning | Every image pushed | No; in the ECR console |

The scans report rather than block because their first runs will have findings to sort into real issues and accepted ones. Once the backlog is clear, make the Trivy steps fail on `CRITICAL` (`exit-code: "1"`) and add ZAP rules that must pass to `infra/zap/rules.tsv`.

## Before a pilot

These need a person, not a test:

1. **An external penetration test** of staging, covering sign-in, tenant isolation through the API, payments and file uploads.
2. **Review of the first CodeQL, Trivy and ZAP results**, fixing or recording each.
3. **Privacy review** against India's DPDP Act: consent text, retention periods, the data export and erasure flows, and where data is processed (all in Mumbai, backups in Hyderabad).
4. **Razorpay's own checklist** for partners before live keys are issued.
5. **An incident drill**: someone follows `operations.md` for one alarm on staging, end to end.
6. **Narrow the deploy roles** (`deploy_policy_arns`) to what Terraform needs, if your account rules ask for it; the permissions boundary already applies.
