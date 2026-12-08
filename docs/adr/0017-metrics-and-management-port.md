# ADR-0017: Metrics and a separate management port

Status: Accepted
Date: 2026-12-08

## Context

Phase 6 (plan §6.2) adds metrics, logs, and a dashboard. Until now the
facade exposed one Actuator endpoint, `/actuator/health`, on the application
port 8080, open to anyone who could reach that port so the kubelet's probes
work. Keycloak already keeps its health and metrics on a separate management
port, 9000 (ADR-0012), which the NetworkPolicies open only to the bootstrap
Job (ADR-0014).

A Prometheus scrape endpoint lists the facade's internals: request rates per
endpoint, error counts, JVM state. It must not be public, and it must not
depend on the Ingress allowlist (ADR-0013) staying correct forever.

The platform is rented to tenants, so the number of tenants, users and
clients has no fixed upper bound. Metric labels must stay bounded.

## Decision

### 1. Actuator moves to a management port: 9000

`management.server.port: 9000`. The application port 8080 serves the Operator
and Tenant APIs only; `/actuator/**` doesn't exist there. Port 9000 is the
same number Keycloak uses, so both workloads read alike: **8080 traffic, 9000
management**.

- No Ingress route points at 9000. Even a mistake in the allowlist can't
  expose it, because the route targets the Service's 8080 port.
- The NetworkPolicies open 9000 only to Prometheus: pods labelled
  `app.kubernetes.io/name: prometheus` **in** the `monitoring` namespace. The
  label alone, in any other namespace, is not enough.
- The kubelet's probes come from the node and need no rule. They move to the
  named port `management` in the same change that deploys the image serving
  it: an older image doesn't listen on 9000, and probes pointing there would
  keep the new pods from ever becoming ready.
- Exposed: `health` (with the `liveness` and `readiness` groups) and
  `prometheus`. Both are unauthenticated: the protection is the network, the
  same model as Keycloak's 9000. The fallback security chain permits exactly
  these paths and still denies everything else.

### 2. What the facade measures

Through Micrometer, with `micrometer-registry-prometheus`:

| Metric | Source | Labels worth knowing |
|---|---|---|
| `http_server_requests_seconds` | Spring MVC, built in | `uri` is the **template**, e.g. `/v1/tenants/{tenantId}/users`, never the tenant itself |
| `http_client_requests_seconds` | the Admin API and token clients (new) | `uri` is the template, e.g. `/admin/realms/{realm}/users`; `status`, `outcome` |
| `identity_provider_audit_events_total` | `AuditLog` (new) | `action`, `outcome` only |
| JVM, Tomcat, process | built in | — |

The engine-client metric answers "is Keycloak slow or failing?" without
reading logs: a rise in `outcome="SERVER_ERROR"` or in latency shows up before
clients start receiving `503`s (ADR-0009). The JWKS fetches are not
instrumented yet; they are cached and rare.

The audit counter turns ADR-0016's audit log into something a dashboard and an
alert can use, for example a burst of `auth.rejected`. The details (which
tenant, which actor, which correlation id) stay in the log line.

### 3. Label rule: no tenant, user, or client identifiers

A label value creates a new time series. Tenant ids in labels would grow
Prometheus's memory with every onboarding and would publish the tenant list to
anyone who can read the dashboards. So labels hold only bounded values:
templates, actions, outcomes, status codes. Per-tenant questions are answered
from the logs (Loki), where the tenant id is a field, not a series.

### 4. Keycloak

Keycloak's metrics are already built in (`KC_METRICS_ENABLED=true` in
`docker/keycloak/Dockerfile`) and served on its port 9000 at `/metrics`. The
Keycloak NetworkPolicy now also admits Prometheus on 9000.

### 5. The monitoring stack (next step)

Prometheus, Grafana, Loki and Alloy are installed from their upstream Helm
charts (`kube-prometheus-stack`, `loki`, `alloy`), each as an Argo CD
Application, into the `monitoring` namespace. The facade's own manifests stay
plain Kustomize (ADR-0012): third-party stacks with operators and CRDs are what
Helm charts are for, and Argo CD renders them without a Helm client in the
cluster. Prometheus finds the facade and Keycloak through `ServiceMonitor`s on
the Services' `management` ports.

Traces (OpenTelemetry, Tempo) are left to an optional Phase 6b.

### 6. Latency histograms with fixed buckets (amendment, PR 3 of Phase 6)

Micrometer publishes only a count, a sum and a max per timer by default: an
average, but no percentile. Its built-in histogram adds about 70 buckets per
series, multiplied by every route, method and status. Instead,
`http.server.requests` and `http.client.requests` get eight fixed buckets
(`management.metrics.distribution.slo`): 50 ms, 100 ms, 250 ms, 500 ms, 1 s,
2.5 s, 5 s, 10 s, plus `+Inf`.

That is enough for a coarse p95 (`histogram_quantile`) and for exact "share of
requests under 1 s" alerts, at nine series per route. The buckets match the
engine timeouts (ADR-0009 §5): 2 s to connect, 30 s to read.

## Alternatives considered

1. **Keep Actuator on 8080 and protect `/actuator/prometheus` with a token or
   Basic auth.** Prometheus supports it, but it adds a credential to rotate and
   keeps the endpoint one Ingress mistake away from the internet.
2. **Tenant id as a metric label.** Convenient per-tenant graphs, at the cost
   of unbounded series and of the tenant list in every dashboard (§ 3).
3. **Push metrics (OTLP, Pushgateway).** Pull with Prometheus is the default
   for long-running services in Kubernetes; push fits short jobs. The bootstrap
   Job has nothing worth pushing.

## Consequences

**Good:**

- Metrics are reachable only from the monitoring namespace, by policy, not by
  convention.
- Engine trouble becomes visible as numbers before it becomes `503`s.
- Audit events can be graphed and alerted on without parsing logs.

**Bad / costs:**

- Two ports per facade pod; local runs answer health on
  `http://localhost:9000/actuator/health`, not on 8080.
- MockMvc tests can't reach a separate management server, so the health and
  metrics tests start the application on real random ports
  (`ManagementPortTest`).
- Adding a label is a review question: does its value set have an upper bound?
