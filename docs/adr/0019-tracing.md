# ADR-0019: Traces with OpenTelemetry and Tempo

Status: Accepted
Date: 2026-12-08
Updated: 2026-12-09 (Collector in front of Tempo, masking of query strings: §2, §5)
Updated: 2026-12-10 (Jaeger in the OpenSearch profile, ADR-0020: §1, §3)
Updated: 2026-12-11 (trace context stops at the edge, ids for callers: §6)

## Context

Metrics say that something is slow or failing, and logs say what happened to
one request (ADR-0016, ADR-0017). Neither says *where* the time of a request
went: in the facade, in one of its Keycloak calls, or inside Keycloak's own
database work. A trace does: one request as a tree of timed spans, across the
facade and Keycloak.

ADR-0018 §8 split the monitoring stack into profiles so that a backend can be
swapped without touching the applications. Traces must follow the same rule.

## Decision

### 1. One address for traces, whatever the backend

Applications send OTLP to a Service named `otlp` in the `monitoring` namespace:
`http://otlp.monitoring.svc.cluster.local:4318` (HTTP) or port `4317` (gRPC).
Every observability profile provides that Service; it selects one
OpenTelemetry Collector (§2), which forwards to Tempo in the Grafana profile
and to Jaeger in the OpenSearch profile (ADR-0020).
Applications are configured with the standard OpenTelemetry environment
variables (`OTEL_EXPORTER_OTLP_ENDPOINT`, …) and never name a backend, so
switching profiles (Phase 6c) changes nothing in them.

### 2. Tempo, behind one OpenTelemetry Collector

The `traces-tempo` component installs Tempo from its Helm chart (`tempo`
3.2.1, Tempo 3.1.1) as one process with a 5 Gi local volume and 3 days of
retention, plus its Grafana datasource. The chart comes from the
`grafana-community` repository: Grafana moved it there, and the copy in
`grafana/helm-charts` is deprecated. Tempo 3 needs no Kafka in this
monolithic mode.

Between the applications and Tempo sits one OpenTelemetry Collector (chart
`opentelemetry-collector` 0.184.3, the `contrib` image 0.166.0, one
Deployment). The `otlp` Service selects it; it takes OTLP over gRPC and HTTP
and forwards to the Service `traces-backend`, which the traces component points
at Tempo's OTLP gRPC port. Beyond batching, its only job is the masking rule in
§5. The Collector and `otlp` are their own component (`otel-collector`), part
of every profile, so switching the backend (Phase 6c) keeps the masking. Alloy is not in between: the logs component's Alloy config
doesn't need to know whether a traces backend exists.

The first version had Tempo receive directly and left a collector for later.
Keycloak's spans changed that (§5): Keycloak records query strings, and spans
from a program we don't build can only be cleaned after they are sent. The one
place every span passes covers the facade, Keycloak and anything added later.

### 3. From a log line to its trace, and back

- **Trace → logs:** Tempo's datasource maps a span's `service.name` to Loki's
  `app` label and filters by trace id.
- **Log → trace:** Loki's datasource has a derived field that finds a trace id
  in a JSON log line and links it to the datasource with uid `tempo`.

Both rely on the facade writing the trace id into its log lines (§4). They
exist in the Grafana profile only: in the OpenSearch profile logs are in
OpenSearch Dashboards and traces in Jaeger's UI (ADR-0020 §4).

### 4. What gets traced

**The facade** uses Spring Boot's OpenTelemetry starter
(`spring-boot-starter-opentelemetry`). The observations that already time its
HTTP server requests and its Keycloak calls (ADR-0017) become spans, so no
tracing code is added. Every log line written while a request is handled
carries its `traceId` and `spanId` (MDC), which the Loki derived field (§3)
turns into a link.

- **Off unless configured.** Spans are exported only when an OTLP endpoint is
  set. The cluster sets `OTEL_EXPORTER_OTLP_ENDPOINT` to the `otlp` Service
  (§1); Compose, the IDE and the tests export nothing. Spring Boot maps the
  standard variables to its own properties.
- **Metrics stay pull-based.** The starter also brings Micrometer's OTLP
  registry; it is switched off (`management.otlp.metrics.export.enabled:
  false`). Prometheus keeps scraping the management port (ADR-0017).
- **No personal data in spans** (ADR-0016 §4). Incoming requests: Spring puts
  the request path in `http.url`, never the query string (where `search` goes),
  and paths carry ids and role names only. Keycloak calls: some carry a
  username or a search term in the query (`users?username=…`), so the engine
  `RestClient`s use a convention that drops the query from `http.url`. Request
  and response bodies are never recorded. The rule stays although the
  Collector masks query values too (§5): the facade doesn't rely on it.
- **Requests only, not probes.** The management port (ADR-0017) has no
  request observation, so each probe and Prometheus scrape used to start a
  trace of its own made of `security filterchain` spans, several a second.
  Spring Security's observations are now kept only inside a request
  observation; on the management port they aren't created (no span, no timer).
- **Sampling.** Spring Boot samples 10% by default; the local cluster sets
  `MANAGEMENT_TRACING_SAMPLING_PROBABILITY=1.0` to keep every request. (The
  OpenTelemetry variable `OTEL_TRACES_SAMPLER_ARG=1.0` left it at 10%: most
  requests had a trace id in their log line but no trace in Tempo.) A
  production setting would keep a fraction.

**Keycloak** uses its built-in OpenTelemetry support, so that a facade span
continues inside Keycloak: the facade's `RestClient` sends the W3C
`traceparent` header on every call, and Keycloak adds spans for the incoming
request and its database calls.

- **Image and deployment.** `tracing-enabled` is a build-time option, so the
  Keycloak image is built with it (`docker/keycloak/Dockerfile`). The endpoint
  is a runtime option: `KC_TRACING_ENDPOINT` points at the `otlp` Service on
  port 4317 (gRPC, Keycloak's default protocol).
- **Query strings.** Keycloak's HTTP server spans record `url.path` and
  `url.query`, so a user search carried `search=alice@acme.com`. Keycloak has
  no switch for it; the Collector masks the values (§5). Its database spans use
  `?` placeholders, and span names are route templates.
- **Sampling.** Keycloak keeps its default sampler (`traceidratio`, ratio
  1.0): every request, like the facade on the local cluster. The sampler
  *type* is a build-time option: set at runtime, `start --optimized` refused
  to start. Following the facade's decision (`parentbased_traceidratio`, so a
  trace is complete or absent) means setting it in the image; needed once the
  facade samples a fraction.

### 5. Query-string values are masked in the Collector

A `transform` processor runs before batching and replaces every query value
with `***`, keeping the names: `search=alice@acme.com&max=20` becomes
`search=***&max=***`. It covers `url.query`, `url.full`, `http.url` and
`http.target`; paths and fragments are untouched.

- **A full mask, not a partial one.** Troubleshooting uses the route, path,
  status, duration, size and error events. A query value, whole, partial,
  hashed or reduced to its shape, adds nothing there and can still identify
  someone. The names stay: they show which call it was.
- **Checked by a query.** In Tempo, `{ span.url.query =~ ".*=[^*&].*" }` lists
  any span with an unmasked value; empty is the expected result (deploy
  README, Monitoring step 5).
- **Not retroactive.** Spans stored before the rule keep their values until
  Tempo's retention (3 days) removes them.

### 6. Trace context stops at the edge; callers get an id, not a link

- **Incoming trace context is removed.** The public door (Traefik, ADR-0013)
  removes `traceparent`, `tracestate` and `baggage` from every request, so the
  facade and Keycloak start a new trace. Without it a caller chose the trace id
  and the sampling decision: a refused request sent with `sampled=00` was not
  traced at all (checked on 2026-12-11, before the change), and in production,
  where not every request is sampled, `sampled=01` would force recording. Calls
  inside the cluster (facade → Keycloak) keep propagating.
- **Callers get a reference, not a link.** The monitoring stack is reached only
  through the operator door; traces hold every tenant's requests. A tenant's
  application, such as acme-portal, shows the `X-Correlation-Id` the facade
  returns (and `correlationId` in 5xx responses, ADR-0009). An operator goes
  from that id to the log line, which carries the `traceId`, and from there to
  the trace. A caller's own traces stay in its own system; the two meet at
  that id.
- **Checked by a request.** Send a request through the door with a chosen
  trace id; searching that id in Tempo or Jaeger must find nothing, and the
  request's own trace (by the `traceId` in its log line) must exist.

## Alternatives considered

1. **Alloy as the collector for traces too.** One agent for all signals, but it
   ties the logs component's configuration to the presence of a traces
   backend. The Collector (§2) does this job for traces only.
2. **Jaeger.** Its own UI and storage; it became the traces backend of the
   second profile (ADR-0020), behind the same Collector.
3. **Applications pointing at Tempo directly.** Simplest, but then a profile
   switch means a change in every application.
4. **Masking in each application.** The facade drops its own query strings
   (§4), but Keycloak has no such option; only a step after the senders covers
   all of them.
5. **Partial masking or hashing of values.** No troubleshooting value (§5),
   and more rules to get wrong.
6. **Keeping the caller's trace context as a span link.** It would connect a
   caller's trace to ours without trusting it, but needs code in the facade
   and has no equivalent in Keycloak. The correlation id does that job (§6).
7. **A trace link for callers.** It would open the monitoring stack to
   tenants, or need a per-tenant view of it. Not needed while an operator
   answers support requests (§6).

## Consequences

**Good:**

- "Where did the time go?" gets an answer per request, across the facade and
  Keycloak.
- Logs, metrics and traces are linked in one Grafana.
- The backend is a profile choice; applications only know `otlp`.
- Query-string values are removed in one place, for every sender.
- Callers cannot choose trace ids or sampling (§6).

**Bad / costs:**

- About 150–500 MB more memory, and one more volume; the Collector adds one
  pod (64 Mi requested, 256 Mi limit).
- Traces contain URL paths, route templates and exception messages. Query
  values are masked (§5), but personal data in a path or an error message
  would still reach Tempo.
- Keycloak sends many spans outside requests (database and transaction work,
  about 800 a minute on the local cluster). They fill Tempo and its searches;
  a filter in the Collector can drop them later.
