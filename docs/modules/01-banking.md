# Module 01: Customer banking
**Status:** Done (B2) · **Package:** `com.fincore.banking`, `com.fincore.identity`

**Scope.** Registration and login (JWT plus rotating refresh tokens), multiple SAVINGS or CURRENT
accounts per customer, balance, keyset-paginated ledger history, beneficiaries (masked
account numbers), and per-account daily and per-transaction limits.

**Data.** `customers`, `refresh_tokens`, `accounts`, `account_limits`, `beneficiaries`, and `ledger_entries` (read).

**Endpoints.**
`POST /api/auth/register|login|refresh` ·
`GET|POST /api/accounts` · `GET /api/accounts/{id}` · `GET /api/accounts/{id}/entries?before=&size=` ·
`GET|PUT /api/accounts/{id}/limits` · `GET|POST /api/beneficiaries` · `DELETE /api/beneficiaries/{id}`

**Failure modes handled.** Enumeration (other customers' accounts return 404); brute force
(lockout after 5 failures, with the counter committed despite the failed request); refresh
token theft (reuse revokes the token family); timing oracle on unknown e-mails (dummy bcrypt).

**Tests.** `ApiSecurityTest` covers 401 problem+json, object-level 404, RBAC 403, lockout,
refresh rotation and reuse, and sub-paise rejection.
