# Module 06: Admin and audit
**Status:** Done · B2 delivered RBAC, the audit log and its read API. B4 adds customer management and monitoring.

**Done.** Roles CUSTOMER, ADMIN and AUDITOR; a URL-level role matrix; object-level checks;
an append-only `audit_logs` table (who, what, when, before and after JSON, correlation ID)
written in the same transaction as every account, beneficiary, limit and payment change;
and `GET /api/admin/audit-logs`, keyset-paginated and filterable by entity.

**Failure policy.** Fail-closed (ADR-005): no audit row means no change.

**Planned (B4).** Customer search, suspend and unsuspend (audited); a transaction monitoring
view; staff accounts created only by the env-var bootstrap or by an ADMIN.
