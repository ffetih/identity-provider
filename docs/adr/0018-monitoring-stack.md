# ADR-0018: The monitoring stack and log collection

Status: Accepted
Date: 2026-12-08
Updated: 2026-12-10 (§8: the second profile, ADR-0020)

## Context

ADR-0017 put the facade's health and metrics on a management port and decided
the stack: Prometheus, Grafana, Loki and Alloy from their Helm charts, as Argo
CD Applications, in a `monitoring` namespace. ADR-0016 left the audit log on
the node, where it disappears with the pod, and named Loki as the next step.

This ADR records how the stack is wired: how Argo CD installs it, what is
scraped, which logs are collected, and which log fields become labels.

## Decision

### 1. One parent Application, one child per chart

`deploy/argocd/monitoring.yaml` registers an Application named `monitoring`
that syncs `deploy/monitoring` (the "app of apps" pattern). That folder holds:

| Wave | What | Why this wave |
|---|---|---|
| -2 | the `monitoring` namespace | everything else lands in it |
| -1 | `grafana-admin`, decrypted by KSOPS from `grafana-admin.enc.yaml` | Grafana reads it at startup |
| 0 | three child Applications: `kube-prometheus-stack` 94.5.0, `loki` 7.7.0, `alloy` 1.16.0 | each installs one upstream chart |
| 1 | two `ServiceMonitor`s | their CRD comes with wave 0 |

Each child Application has two sources: the chart from its upstream Helm
repository, pinned to a version, and this repository as `$values`, so the
values sit next to each Application (`values/` in `base` or in a component, §8) and are reviewed like code. Charts are
synced server-side, because the Prometheus Operator's CRDs are too large for
client-side apply. Argo CD doesn't wait for a child Application to be healthy,
so on a fresh cluster the ServiceMonitors fail until the CRD exists; the parent
retries with backoff.

The facade's own Application (`identity-provider`) knows nothing about the
stack: it still syncs on a cluster without monitoring.

### 2. Small on purpose

A single-node k3d cluster on a laptop: Prometheus keeps 2 days (at most 2 GB),
Loki keeps 7 days on a 5 Gi volume, and every component has a memory limit.
k3s runs the controller manager, scheduler, proxy and datastore inside one
process, so their scrape jobs and alert rules are turned off; they would only
report "target down". The operator's admission webhook is off too: its
certificates are regenerated on every Helm render, which Argo CD would show as
a permanent diff.

### 3. Grafana's admin password is a SOPS secret

The chart's default (`admin` / `prom-operator`) is public knowledge. The
password lives encrypted in `deploy/monitoring/grafana-admin.enc.yaml`, the same
way as the facade's secrets (ADR-0015), and the chart reads it through
`admin.existingSecret`.

### 4. What Prometheus scrapes

Two ServiceMonitors in `monitoring` select Services in `identity-provider` by
`app.kubernetes.io/name` and scrape their `management` port: the facade at
`/actuator/prometheus`, Keycloak at `/metrics`. The NetworkPolicies of ADR-0017
admit exactly these scrapes. Prometheus is told to select ServiceMonitors in
any namespace, not only those carrying its Helm release label.

### 5. Which logs Alloy collects, and how

Alloy runs as one Deployment replica and reads container logs **through the
Kubernetes API** (`loki.source.kubernetes`), for the `identity-provider`
namespace only. No `hostPath` mounts, no privileged pod; one reader means no
duplicate lines. A DaemonSet reading `/var/log/pods` on every node is the
alternative for large clusters.

### 6. Labels: bounded values only

The rule of ADR-0017 §3 applies to Loki too: a label value creates a stream,
and streams must stay few. Labels are `namespace`, `pod`, `container`, `app`,
and from the facade's JSON two more:

- `audit` = `"true"` on audit lines, so `{app="identity-provider", audit="true"}`
  selects the audit trail without scanning everything;
- `level`, the log level.

`tenantId`, `actor`, `auditAction` and `correlationId` stay inside the line and
are queried with LogQL's `| json`:

```logql
{app="identity-provider", audit="true"} | json | tenantId="acme"
```

### 7. Dashboard and alerts as code (PR 3 of Phase 6)

Both live in `deploy/monitoring` and reach the cluster through the same parent
Application:

- **Dashboard:** `dashboards/identity-provider.json`, turned into a ConfigMap
  labelled `grafana_dashboard: "1"`, which Grafana's sidecar loads. Rows: an
  overview of stats, the API (rate, errors, duration), the identity engine
  (Keycloak calls by outcome and duration), the audit (counter and Loki log
  panel), and the runtime (heap, pod memory against its limit, CPU). Edits
  made in Grafana's UI are lost on the next sync: change the JSON instead.
- **Alerts:** a `PrometheusRule` (`alerts.yaml`, wave 1). Each alert has a
  `runbook_url` that points to its section in the Operator Runbook, so the
  person who gets the alert gets the first steps with it. Alerts: facade or
  Keycloak down; engine calls failing; API 5xx ratio; slow responses;
  bursts of `auth.rejected` and of `access.denied`; memory near the limit.

No notification channel is configured locally; Alertmanager collects the
alerts and Prometheus and Grafana show them.

### 8. Profiles: base, components, and one line to choose (Phase 6b)

`deploy/monitoring` is split so that a backend can be swapped without touching
the facade or the shared parts:

```
deploy/monitoring/
  kustomization.yaml          # resources: [profiles/opensearch]   <- the one line that picks the profile
  base/                       # every profile: namespace, Grafana's secret, kube-prometheus-stack,
                              #   ServiceMonitors, alerts, dashboard
  components/
    logs-alloy-loki/          # Alloy + Loki, and Loki's Grafana datasource
    logs-fluentbit-opensearch/ # Fluent Bit into OpenSearch (ADR-0020)
    otel-collector/           # the OpenTelemetry Collector and the "otlp" Service, in every profile (ADR-0019)
    storage-opensearch/       # OpenSearch + Dashboards and their SOPS secret (ADR-0020)
    traces-jaeger/            # Jaeger on OpenSearch, the "traces-backend" Service (ADR-0020)
    traces-tempo/             # Tempo, the "traces-backend" Service, Tempo's datasource (ADR-0019)
  profiles/
    grafana/                  # base + logs-alloy-loki + otel-collector + traces-tempo
    opensearch/               # base + storage-opensearch + logs-fluentbit-opensearch + otel-collector + traces-jaeger
```

A component is a Kustomize `Component`: it brings its child Applications,
their values, and the Grafana datasource for its backend, as a ConfigMap that
Grafana's datasource sidecar loads by its `grafana_datasource` label. So a
profile without Loki leaves no "Loki" datasource behind, and kube-prometheus-stack's
values no longer list other backends.

The parent Application keeps syncing `deploy/monitoring`; switching profiles is
a pull request that changes the line in `deploy/monitoring/kustomization.yaml`.
Argo CD installs the new profile's Applications and prunes the old ones, whose
finalizers delete what they installed. Data does not move between backends.
The second profile, and what switching to it showed, is ADR-0020.

The facade's contract stays the same in every profile: JSON logs on stdout,
Prometheus metrics on the management port (ADR-0017), and, from Phase 6b,
OTLP traces to one stable collector address that each profile provides.

## Alternatives considered

1. **The Prometheus Operator alone, plus hand-written manifests.** Fewer
   objects, but Grafana, the dashboards and the alert rules would be ours to
   maintain. The chart is the community's maintained bundle.
2. **Promtail.** Deprecated in favour of Alloy, which also collects metrics
   and traces when Phase 6b needs it.
3. **Elasticsearch / OpenSearch.** Full-text indexing of every line costs far
   more memory than Loki's label index; the audit queries here are by label
   and field, not by free text. Kept as the second profile instead (ADR-0020).

## Consequences

**Good:**

- The audit log survives pod restarts and rescheduling (7 days locally), and
  can be queried by tenant, action and correlation id in Grafana.
- One `kubectl apply` installs the whole stack; versions and values change by
  pull request.

**Bad / costs:**

- Still not an archive: Loki's local volume is in the cluster it audits, and
  anyone with cluster-admin can delete it. A production audit trail needs an
  object store with retention locks outside the cluster.
- ~2–2.5 GB of memory on the laptop.
- Prometheus keeps its data on an `emptyDir`: a Prometheus pod restart loses
  the last two days of metrics. Acceptable locally.
