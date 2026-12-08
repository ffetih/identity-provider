# ADR-0016: Structured logging and an audit log

Status: Accepted
Date: 2026-12-07

## Context

Phase 5 (plan §6.2) ends with "structured audit logging". In the cluster the
facade's log is free text: fine for a developer reading a terminal, but hard
to filter by tenant or request, and there was no single place that answers
"who changed what for which tenant, and did it work". A few controllers wrote
ad-hoc `info` lines on success; failures and refused requests left no trace.

The facade has no database of its own (all state lives in Keycloak,
ADR-0004), so entity-history tools such as Hibernate Envers don't apply: the
audit is about API actions, including refused ones that change nothing.

## Decision

### 1. JSON logs in the cluster, readable logs everywhere else

Spring Boot's built-in structured logging writes one JSON object per line
when `logging.structured.format.console` is set. The Kubernetes ConfigMap sets
it to `ecs` (Elastic Common Schema); Compose and the IDE leave it unset and
keep the human-readable format. No extra dependency.

ECS is chosen because every candidate log store reads it: Elasticsearch
natively, Loki with its `json` parser, Graylog through a JSON input.

### 2. A correlation id on every request

`CorrelationIdFilter` runs before Spring Security and gives each request an
id: the caller's `X-Correlation-Id` header if it is a short, safe token
(`[A-Za-z0-9._-]{1,64}`), otherwise a new UUID. The id is

- put in the MDC, so every log line of the request carries `correlationId`,
- returned in the `X-Correlation-Id` response header,
- used as the `correlationId` of 5xx problem responses (ADR-0009), which so
  far had their own random id.

A tenant who quotes the id from an error response points straight at the
matching log lines. A caller such as a tenant portal can send its own id and
follow a request across both systems.

### 3. One audit line per state-changing action

Controller methods that change state carry `@Audited("<action>")`. An
`AuditInterceptor` writes one line after every such call, whatever the
outcome, so the status is final, including errors mapped by the exception
handler:

| Plane | Actions |
|---|---|
| Operator API | `tenant.onboard`, `tenant.suspend`, `tenant.activate`, `tenant.credentials.rotate` |
| Tenant API | `client.create`, `client.update`, `client.delete`, `client.secret.rotate`, `role.create`, `role.delete`, `user.create`, `user.update`, `user.password.set`, `user.delete`, `user.role.assign`, `user.role.unassign` |
| Security (filter chain) | `auth.rejected` (401 for a presented token: expired, forged, another tenant's, I5), `access.denied` and `access.denied.tenant-suspended` (403) |

Reads are not audited. A request with no token at all gets its 401 without an
audit line: that is mostly scanners, and it would bury the real events.

Each line has the same fields, as SLF4J key-value pairs (separate JSON fields)
and repeated in the message for the readable format:

| Field | Example |
|---|---|
| `audit` | `true`: tells audit lines from application lines |
| `auditAction` | `tenant.suspend` |
| `auditOutcome` | `success` (2xx/3xx), `denied` (401/403), `failure` (anything else) |
| `httpStatus` | `200` |
| `actorType`, `actor` | `operator` / `alice` (`preferred_username`, else `sub`); `tenant-client` / `tenant-management` (`azp`); `anonymous` / `-` |
| `tenantId` | `acme` (from the path; for onboarding, from the new tenant's location) |
| `resource` | `/v1/tenants/acme/users/1f2e…` (for creations: the new resource's location) |
| `correlationId` | from the MDC |

Audit lines go to the `AUDIT` logger. They hold identifiers only: never
request bodies, tokens, passwords, or client secrets (I10). Path values arrive
URL-decoded, so control characters are replaced before logging; a crafted path
can't forge an extra line in the readable format.

### 4. Personal data: minimise at the source

The facade's logs identify people and clients by opaque IDs, not by what they
typed. Usernames (often e-mail addresses), e-mails, and names are never
logged, and engine error messages keep the HTTP status and Keycloak's error
key (`invalidEmailMessage`) but not the response body, because Keycloak
echoes rejected values in its error parameters. `TenantUserControllerTest`
and `KeycloakAdminApiErrorMappingTest` check both.

The audit log does name the acting operator (`preferred_username`) and tenant
client (`azp`): "who did it" is the purpose of an audit trail. How long those
lines are kept is decided where they are stored (Phase 6).

### 5. Where the lines go

To stdout, like all application logs. In Kubernetes the container runtime
writes stdout to a file on the node, which `kubectl logs` reads:

```bash
kubectl -n identity-provider logs deploy/identity-provider | jq -cR 'fromjson? | select(.audit)'
```

## Alternatives considered

1. **Hibernate / Spring Data Envers:** records row history of JPA entities.
   The facade has no entities, and refused attempts change no data at all.
2. **Explicit audit calls in each controller method:** visible, but every
   method needs a success path and a failure path. The annotation plus one
   interceptor sees the final status of every call, including mapped errors.
3. **A separate audit file or a database table:** a container's filesystem is
   temporary, and a table needs persistence the facade doesn't have. Shipping
   stdout is the platform's job (§ Consequences).
4. **Log4j2 or logstash-logback-encoder:** Spring Boot's built-in structured
   logging covers the need on the default Logback.

## Consequences

**Good:**

- Logs can be filtered by tenant, action, outcome, or request, with `jq` today
  and with a log store later, without changing the application.
- Refused requests, including cross-tenant attempts, leave a trace.
- Support cases start from the correlation id in the error response.

**Bad / costs:**

- **Not durable yet.** Node log files are rotated (about 10 MB × 5 per
  container) and disappear with the pod or node. A real audit trail needs a
  log collector and a central, append-only store outside the reach of the
  audited system. That is the next step: Grafana Loki with Grafana (next to
  Prometheus), delivered by Argo CD in Phase 6 (plan §6.2). Done in ADR-0018,
  with 7 days of local retention; the archive outside the cluster remains open.
- **No central masking layer.** Personal data stays out of the logs because
  the code doesn't write it (§ 4), not because a filter removes it. A new log
  statement that prints a username would get through until a test or a
  reviewer catches it. A pattern-based masking layer on all output
  (`StructuredLoggingJsonMembersCustomizer` for JSON, a Logback converter for
  plain text) is out of scope for v1.
- A new state-changing endpoint is audited only if someone adds `@Audited`.
  The tests cover today's endpoints; a reviewer has to check new ones.
- Keycloak's own events (sign-ins, failed logins, admin events) are separate
  and not enabled yet.
