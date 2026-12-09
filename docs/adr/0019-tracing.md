# ADR-0019: Traces with OpenTelemetry and Tempo

Status: Accepted
Date: 2026-12-08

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
Every observability profile provides that Service; in the Grafana profile it
selects Tempo's pods. Applications are configured with the standard
OpenTelemetry environment variables (`OTEL_EXPORTER_OTLP_ENDPOINT`, …) and never
name a backend, so switching profiles (Phase 6c) changes nothing in them.

### 2. Tempo, one process, receiving directly

The `traces-tempo` component installs Tempo from its Helm chart (`tempo`
3.2.1, Tempo 3.1.1) as one process with a 5 Gi local volume and 3 days of
retention, plus its Grafana datasource. The chart comes from the
`grafana-community` repository: Grafana moved it there, and the copy in
`grafana/helm-charts` is deprecated. Tempo 3 needs no Kafka in this
monolithic mode. Tempo's own OTLP receivers take the
traces; Alloy is not in between.

That keeps each component self-contained: the logs component's Alloy config
doesn't need to know whether a traces backend exists. The OpenTelemetry SDKs
already batch and retry. A collector in front (for tail sampling, or to add
attributes) can be put behind the same `otlp` Service later without touching
the applications.

### 3. From a log line to its trace, and back

- **Trace → logs:** Tempo's datasource maps a span's `service.name` to Loki's
  `app` label and filters by trace id.
- **Log → trace:** Loki's datasource has a derived field that finds a trace id
  in a JSON log line and links it to the datasource with uid `tempo`.

Both rely on the facade writing the trace id into its log lines (§4).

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
  and response bodies are never recorded.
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
- **Sampling.** Keycloak keeps its default sampler (`traceidratio`, ratio
  1.0): every request, like the facade on the local cluster. The sampler
  *type* is a build-time option: set at runtime, `start --optimized` refused
  to start. Following the facade's decision (`parentbased_traceidratio`, so a
  trace is complete or absent) means setting it in the image; needed once the
  facade samples a fraction.

## Alternatives considered

1. **Alloy as the collector for traces too.** One agent for all signals, but it
   ties the logs component's configuration to the presence of a traces
   backend. Possible later behind the `otlp` Service.
2. **Jaeger.** Its own UI and storage; it fits the second profile (Phase 6c),
   where the same `otlp` Service points at it.
3. **Applications pointing at Tempo directly.** Simplest, but then a profile
   switch means a change in every application.

## Consequences

**Good:**

- "Where did the time go?" gets an answer per request, across the facade and
  Keycloak.
- Logs, metrics and traces are linked in one Grafana.
- The backend is a profile choice; applications only know `otlp`.

**Bad / costs:**

- About 150–500 MB more memory, and one more volume.
- Traces contain URL paths and route templates. Keeping personal data out
  depends on the query rule in §4: a new Keycloak call that puts personal data
  in the path, not the query, would leak it into spans.
