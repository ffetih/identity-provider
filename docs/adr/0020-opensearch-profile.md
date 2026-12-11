# ADR-0020: A second observability profile: OpenSearch, Fluent Bit and Jaeger

Status: Accepted
Date: 2026-12-10
Updated: 2026-12-11 (retention and replicas, §6; Loki's volume and pruned data sources, §5)

## Context

ADR-0018 §8 split `deploy/monitoring` into a base, components and profiles, so
that the log and trace backends can be swapped by one line in Git. ADR-0019
put one OpenTelemetry Collector behind the `otlp` Service, so that the facade
and Keycloak never name a traces backend. Phase 6c adds the second profile and
switches the local cluster to it, to prove that the facade's contract (JSON on
stdout, Prometheus metrics on the management port, OTLP traces to `otlp`) is
really all a backend needs.

## Decision

### 1. The `opensearch` profile

```
profiles/opensearch/   # base + storage-opensearch + logs-fluentbit-opensearch + otel-collector + traces-jaeger
```

Prometheus, Grafana, the dashboard and the alerts stay in the base: metrics
are the same in both profiles. Only logs and traces move. The profile is
chosen in `deploy/monitoring/kustomization.yaml`; the local cluster runs it
from #141.

### 2. OpenSearch with its security plugin on

The `storage-opensearch` component installs OpenSearch (chart `opensearch`
3.11.0, OpenSearch 3.10) as a single node with a 1 GiB heap and a 5 Gi volume,
and OpenSearch Dashboards (chart 3.10.0) next to it.

- **Security on, as in production.** The image's demo security configuration
  is installed when `OPENSEARCH_INITIAL_ADMIN_PASSWORD` is set. The `admin`
  password, and the cookie secret Dashboards needs, are in the SOPS-encrypted
  secret `opensearch-admin` (ADR-0015), like Grafana's.
- **The demo certificate is not trusted.** It is issued for
  `node-0.example.com`, so Fluent Bit and Jaeger skip TLS verification inside
  the cluster. A real certificate (cert-manager) is the step before anything
  leaves the laptop.
- **One copy of each shard.** A single node cannot hold replicas, so the
  indices Jaeger creates have `replicas: 0`.

### 3. Fluent Bit for logs

The `logs-fluentbit-opensearch` component installs Fluent Bit (chart
`fluent-bit` 0.59.0, Fluent Bit 5.2) as a DaemonSet. Like Alloy (ADR-0018 §5)
it reads only the `identity-provider` namespace's container logs. It parses
the JSON into the `json` field (the ECS fields stay nested, e.g.
`json.log.level`) and writes one index a day, `identity-provider-YYYY.MM.DD`.
`Replace_Dots` turns the dots in label names into underscores: without it,
`app` and `app.kubernetes.io/name` clash in OpenSearch's mapping.

Audit lines are found in Dashboards → Discover with `json.audit:true`, by
tenant (`json.tenantId`), action (`json.auditAction`) or trace id
(`json.traceId`).

### 4. Jaeger for traces, read in its own UI

The `traces-jaeger` component installs Jaeger v2 (chart `jaeger` 4.21.0,
Jaeger 2.23, built on the OpenTelemetry Collector) as one all-in-one process
that stores spans in OpenSearch (`jaeger-span-*`, `jaeger-service-*`). The
component points the `traces-backend` Service at Jaeger's OTLP gRPC port, so
the shared Collector (ADR-0019 §2) and its masking rule (ADR-0019 §5) are
unchanged.

Traces are read in Jaeger's UI (`port-forward svc/jaeger 16686`), not in
Grafana. Grafana's Jaeger plugin reads Jaeger's internal `/api`, which Jaeger
2.23 no longer answers (`GET /api/services` is 404; only the documented
`/api/v3` answers). Grafana's gRPC mode for Jaeger (`jaegerEnableGrpcEndpoint`)
is a public preview; this is reconsidered when it is stable (#142).

### 5. Switching profiles

Switching is a pull request that changes the profile line. Argo CD installs
the new profile's Applications and prunes the old ones (ADR-0018 §8).

- **Data stays where it was written, if the chart keeps the volume.** Each
  backend is a StatefulSet; whether its PVC outlives it is the chart's choice.
  Tempo's did (its PVC is from before #141). Loki's chart deletes it by default
  (`whenDeleted: Delete`): the first switch (#141) lost Loki's logs, found in
  drill D1 (#152), and its values now say `whenDeleted: Retain`. OpenSearch's
  chart sets no policy, so Kubernetes keeps it (`Retain`). D1 switched there
  and back: all three volumes stayed, OpenSearch came back with its indices.
- **Data sources leave with their component.** Each component's data source
  file says `prune: true`, so Grafana deletes its data sources when a switch
  removes the file. Without it Grafana kept them until its pod restarted
  (seen after #141 and #144). D1: Loki and Tempo left without a restart.
- **The switch is not seamless.** Argo CD removes the old profile before the
  new one is ready, so for a few minutes no backend receives anything. Spans
  sent then are lost after the Collector's retries. Logs mostly survive: both
  collectors read the pods' log files, Alloy from their start (it keeps no
  position across a switch), Fluent Bit from the offset it keeps on the node.
  Lines of pods deleted meanwhile, or rotated out of the files, are lost.
- **A switch reruns the setup Job.** Its log then shows the policies updated
  and `add` refused for indices already managed (`failures: true`), which is
  expected; `change_policy` moves them to the policy's latest version.

### 6. Retention and replicas, from Git

- **Retention like the Grafana profile.** Two ISM policies delete daily
  indices by age: `logs-7d` (`identity-provider-*`, `security-auditlog-*`)
  and `traces-3d` (`jaeger-span-*`, `jaeger-service-*`), as Loki and Tempo
  keep them. A policy's `ism_template` attaches it to indices created later.
- **No replica for Fluent Bit's indices.** An index template sets
  `number_of_replicas: 0` for `identity-provider-*`; Jaeger sets it for its own.
- **Applied by a Job.** The files are in `components/storage-opensearch/setup/`;
  the `opensearch-setup` Job (an Argo CD PostSync hook) applies them after every
  sync, waits for OpenSearch first, and also attaches the policies to existing
  indices and moves them to a policy's latest version. Every call is
  idempotent, so Git stays the source.
- **Data is deleted by hand, once.** Indices no policy matches, like the
  `jaeger-jaeger-*` ones from before #143, are deleted with one documented
  call, not by the Job.

## Alternatives considered

1. **Zipkin instead of Jaeger.** Grafana's Zipkin plugin uses Zipkin's
   documented API, so traces would show in Grafana. But Zipkin supports
   OpenSearch only up to 2.x (we run 3.10), it is not a CNCF project and its
   recent releases are mostly maintenance, and OpenTelemetry deprecated its
   Zipkin exporter specification in December 2025. Jaeger is a graduated CNCF
   project that receives OTLP directly.
2. **A Grafana datasource for Jaeger through the `/jaeger` path or another
   proxy.** Tried in #143: the path serves the UI's HTML for unknown routes,
   not the internal API. We found no setting in Jaeger 2.23 that brings it back.
3. **OpenSearch's own trace analytics (Data Prepper).** One more pipeline
   component next to the Collector, for a feature Jaeger's UI already has.
4. **Elasticsearch instead of OpenSearch.** Jaeger and Fluent Bit support
   both. OpenSearch is Apache 2.0 under the Linux Foundation, so there is no
   licence choice to explain in a public example.
5. **Security plugin off.** Simpler (plain HTTP, no secret), but the profile
   would show a setup nobody should copy.
6. **Keeping Loki and Tempo in the OpenSearch profile.** It would keep
   Grafana's log ↔ trace links, but two agents would read the same logs, the
   Collector would need one exporter per backend (it would have to know the
   profile, against ADR-0019 §2), and it would cost about 0.5 GiB more. Switching
   back to the Grafana profile gives those links, with its old data (§5).
7. **Jaeger's index cleaner** (a CronJob in its chart). It covers Jaeger's
   indices only; ISM covers every index in one place, inside OpenSearch.
8. **The OpenSearch Kubernetes operator**, which has resources for ISM
   policies and templates. A second way to run OpenSearch, for two files.

## Consequences

**Good:**

- The profile switch worked as ADR-0018 §8 promised: no change in the facade,
  Keycloak or the Collector, and the masking rule kept working.
- Full-text search over the logs, and Jaeger's own trace search and trace
  comparison.

**Bad / costs:**

- About 1.7 GiB more memory than the Grafana profile (requests: OpenSearch
  1.5 GiB, Dashboards 512 MiB, Fluent Bit 64 MiB, Jaeger 128 MiB, against
  about 512 MiB for Loki, Alloy and Tempo).
- No log ↔ trace links: logs are in Dashboards, traces in Jaeger, Grafana has
  neither. A trace id is copied by hand from `json.traceId` to Jaeger's search.
- Retention is by index age, a day at a time, and ISM checks every few
  minutes: an index lives a little longer than its policy says (§6).
- One more Job on every sync of the monitoring Application (§6).
- The demo certificate is skipped, not verified (§2).
