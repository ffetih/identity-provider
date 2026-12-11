# Kubernetes Deployment (`deploy/`)

Plain Kubernetes manifests composed with Kustomize (see [ADR-0012](https://ffetih.github.io/identity-provider/architecture/0012-kubernetes-deployment.html)).

## Local `k3d` quickstart (GitOps with Argo CD + SOPS)

See [ADR-0015](https://ffetih.github.io/identity-provider/architecture/0015-sops-and-argocd-gitops.html) for the SOPS + `age` + KSOPS design.

1. Create the local cluster and its add-ons (in-cluster DNS for `id.localtest.me`, ADR-0013):
   ```bash
   k3d cluster create --config deploy/k3d-config.yaml
   kubectl apply -k deploy/k3d
   # k3s installs Traefik (and its IngressRoute CRD) a minute after the cluster starts
   until kubectl get crd ingressroutes.traefik.io >/dev/null 2>&1; do sleep 3; done
   kubectl wait --for=condition=established crd/ingressroutes.traefik.io --timeout=60s
   ```

2. Install Argo CD (patched with KSOPS) and load your `age` private key into the `argocd` namespace:
   ```bash
   kubectl create namespace argocd
   kubectl -n argocd create secret generic sops-age \
     --from-file=keys.txt="${HOME}/.config/sops/age/keys.txt"
   # Server-side apply: Argo CD 3.x CRDs are too large for client-side apply's annotation
   kubectl apply -k deploy/argocd --server-side --force-conflicts
   kubectl -n argocd rollout status deployment/argocd-repo-server --timeout=5m
   kubectl -n argocd rollout status deployment/argocd-server --timeout=5m
   ```

3. Register the GitOps `Application` (Argo CD decrypts `deploy/overlays/local/secret.enc.yaml`, syncs all manifests, and runs the `PostSync` bootstrap Job):
   ```bash
   kubectl apply -f deploy/argocd/application.yaml
   ```
   The Application tracks `main`. To try a pull request's branch before merging, point it there temporarily
   (and back afterwards):
   ```bash
   kubectl -n argocd patch application identity-provider --type merge \
     -p '{"spec":{"source":{"targetRevision":"<branch>"}}}'
   ```

4. Watch Argo CD sync and wait for Postgres, Keycloak, the `PostSync` bootstrap Job, and the facade to become ready:
   ```bash
   kubectl -n argocd get application identity-provider -w
   kubectl -n identity-provider get pods -w
   kubectl -n identity-provider wait --for=condition=complete job/identity-provider-bootstrap --timeout=5m
   kubectl -n identity-provider rollout status deployment/identity-provider --timeout=3m
   ```

5. Verify the inner wall (NetworkPolicies, [ADR-0014](https://ffetih.github.io/identity-provider/architecture/0014-in-cluster-isolation.html)):
   ```bash
   deploy/verify-networkpolicies.sh
   ```

6. Verify the public Ingress allowlist (I1–I3, [ADR-0013](https://ffetih.github.io/identity-provider/architecture/0013-ingress-allowlist.html)), from the host and from inside the cluster:
   ```bash
   deploy/verify-ingress.sh
   kubectl run ingress-probe --rm -i --restart=Never --image=curlimages/curl \
     --command -- sh -s < deploy/verify-ingress.sh
   ```

7. Use the two doors:
   - Public (Ingress): `http://id.localtest.me:8080` — Tenant API (`/v1/tenants/**`) and tenant OIDC endpoints, e.g.
     `curl -s http://id.localtest.me:8080/realms/acme/.well-known/openid-configuration`.
   - Operator (port-forward): the `platform` realm on `localhost:8180` and the facade on `localhost:8081`; see the
     [Operator Runbook](https://ffetih.github.io/identity-provider/operations/operator-runbook.html#on-the-local-k3d-cluster).
     ```bash
     kubectl -n identity-provider port-forward svc/keycloak 8180:8080 &
     kubectl -n identity-provider port-forward svc/identity-provider 8081:8080 9000:9000
     curl -fsS http://localhost:9000/actuator/health
     ```

The `platform` realm's frontend URL (`http://localhost:8180`) is set only by a fresh bootstrap. A cluster
bootstrapped before ADR-0013 keeps its old issuer; recreate it (`k3d cluster delete identity-provider`).

## Monitoring (Prometheus, Grafana, and a logs and traces profile)

See [ADR-0017](https://ffetih.github.io/identity-provider/architecture/0017-metrics-and-management-port.html),
[ADR-0018](https://ffetih.github.io/identity-provider/architecture/0018-monitoring-stack.html) and
[ADR-0020](https://ffetih.github.io/identity-provider/architecture/0020-opensearch-profile.html). Prometheus and Grafana are in every profile;
logs and traces come from the profile chosen in `deploy/monitoring/kustomization.yaml`:
`profiles/grafana` (Alloy, Loki, Tempo; about 2–2.5 GB of memory) or `profiles/opensearch`
(Fluent Bit, OpenSearch, Jaeger; about 1.7 GB more). The OpenSearch profile needs step 7 first.

1. Create Grafana's admin secret once (plaintext outside the repository, see
   [Encrypting or editing secrets](#encrypting-or-editing-secrets)):
   ```bash
   cp deploy/monitoring/base/grafana-admin.example.yaml /tmp/grafana-admin.yaml   # set admin-password
   sops encrypt --filename-override deploy/monitoring/base/grafana-admin.enc.yaml /tmp/grafana-admin.yaml \
     > deploy/monitoring/base/grafana-admin.enc.yaml
   shred -u /tmp/grafana-admin.yaml
   deploy/check-secrets-encrypted.sh
   ```

2. Register the parent Application; it installs the charts and the ServiceMonitors:
   ```bash
   kubectl apply -f deploy/argocd/monitoring.yaml
   kubectl -n argocd get applications
   # every profile:     monitoring, kube-prometheus-stack, otel-collector
   # profiles/grafana:  loki, alloy, tempo
   # profiles/opensearch: opensearch, opensearch-dashboards, fluent-bit, jaeger
   kubectl -n monitoring get pods
   ```
   On a fresh cluster the parent shows a failed sync for a minute or two: the ServiceMonitors wait
   for the CRD that `kube-prometheus-stack` installs, and the parent retries.

3. Open Grafana and Prometheus (operator door, like Argo CD):
   ```bash
   kubectl -n monitoring port-forward svc/kube-prometheus-stack-grafana 3000:80 &
   kubectl -n monitoring port-forward svc/kube-prometheus-stack-prometheus 9090:9090 &
   ```
   Grafana: `http://localhost:3000` with the user and password from the secret. Prometheus:
   `http://localhost:9090/targets` should list `serviceMonitor/monitoring/identity-provider` and
   `serviceMonitor/monitoring/keycloak` as UP.

4. Dashboard and alerts: Grafana → Dashboards → `identity-provider`; Prometheus →
   `http://localhost:9090/alerts` lists the `identity-provider.*` rule groups. Check the rules
   before a pull request with `promtool` (from the Prometheus image):
   ```bash
   docker run --rm -i mikefarah/yq '.spec' < deploy/monitoring/base/alerts.yaml > /tmp/rules.yaml
   docker run --rm -v /tmp/rules.yaml:/rules.yaml --entrypoint promtool prom/prometheus check rules /rules.yaml
   ```

5. Traces (ADR-0019): send a test span to the `otlp` Service and find it by its trace id, in
   Grafana → Explore → Tempo (Grafana profile) or in Jaeger's UI (OpenSearch profile, step 7):
   ```bash
   TRACE_ID=$(openssl rand -hex 16); NOW=$(date +%s%N)
   kubectl run otlp-test --rm -i --restart=Never --image=curlimages/curl -- \
     -s -o /dev/null -w '%{http_code}\n' -X POST http://otlp.monitoring.svc.cluster.local:4318/v1/traces \
     -H 'Content-Type: application/json' -d '{"resourceSpans":[{"resource":{"attributes":[
       {"key":"service.name","value":{"stringValue":"otlp-test"}}]},"scopeSpans":[{"spans":[{
       "traceId":"'"$TRACE_ID"'","spanId":"'"$(openssl rand -hex 8)"'","name":"hello","kind":1,
       "startTimeUnixNano":"'"$NOW"'","endTimeUnixNano":"'"$((NOW+50000000))"'"}]}]}]}'
   echo "$TRACE_ID"
   ```
   `200` means the Collector took it (it forwards to the profile's backend). `000` with
   `Resolving timed out` means the CoreDNS add-on from `deploy/k3d` is missing
   (`kubectl apply -k deploy/k3d`).

   The facade sends its own spans to the same Service (`OTEL_EXPORTER_OTLP_ENDPOINT` in its
   ConfigMap). In Grafana → Explore → Loki, a facade log line written during a request has a
   `traceId` field and a **View trace** link. Without the monitoring stack the facade keeps
   working; its exporter only logs the batches it couldn't send.

   Query-string values are masked in the Collector (ADR-0019 §5). Check it in Explore → Tempo →
   TraceQL; empty is the expected result (in Jaeger, open a Keycloak span: `url.query` shows
   `search=***`):
   ```
   { span.url.query =~ ".*=[^*&].*" }
   ```
   The Collector's own counters are served on its pod IP, port 8888 (not on localhost, so
   `port-forward` doesn't reach them). Accepted spans should equal sent spans:
   ```bash
   IP=$(kubectl -n monitoring get pod -l app.kubernetes.io/instance=otel-collector -o jsonpath='{.items[0].status.podIP}')
   kubectl run otel-metrics --rm -i --restart=Never --image=curlimages/curl --command -- \
     sh -c "curl -s http://$IP:8888/metrics" | grep -E '^otelcol_(receiver_(accepted|refused)|exporter_(sent|send_failed))_spans'
   ```
   The public door removes incoming trace context (ADR-0019 §6). A trace id chosen by the caller
   must not be found:
   ```bash
   TID=$(openssl rand -hex 16)
   curl -s -o /dev/null -w '%{http_code}\n' -H "traceparent: 00-$TID-$(openssl rand -hex 8)-01" \
     -H 'Authorization: Bearer not-a-jwt' http://id.localtest.me:8080/v1/tenants/acme/users   # 401
   echo "$TID"   # search it in Tempo or Jaeger after ~10 s: nothing
   ```
   When the `otlp` Service moves to another backend while the old one keeps running (as when the
   Collector was put in front of Tempo), restart Keycloak and the facade: their open connections
   keep going to the old target.

6. Re-run `deploy/verify-networkpolicies.sh`: with the `monitoring` namespace present it adds the
   positive controls (Prometheus reaches both management ports; an unlabelled pod there does not).

7. OpenSearch (Phase 6c, `components/storage-opensearch`). Create its admin secret once, like
   Grafana's; the password needs upper and lower case, a digit and a special character:
   ```bash
   C=deploy/monitoring/components/storage-opensearch
   cp $C/opensearch-admin.example.yaml /tmp/opensearch-admin.yaml
   PW="$(openssl rand -hex 12)Aa1-"; sed -i "s/change-me-password/$PW/" /tmp/opensearch-admin.yaml; unset PW
   sed -i "s/change-me-cookie/$(openssl rand -hex 32)/" /tmp/opensearch-admin.yaml
   sops encrypt --filename-override $C/opensearch-admin.enc.yaml /tmp/opensearch-admin.yaml > $C/opensearch-admin.enc.yaml
   shred -u /tmp/opensearch-admin.yaml
   deploy/check-secrets-encrypted.sh
   ```
   Dashboards (user `admin`, password into the clipboard):
   ```bash
   kubectl -n monitoring get secret opensearch-admin -o jsonpath='{.data.password}' | base64 -d | clip.exe
   kubectl -n monitoring port-forward svc/opensearch-dashboards 5601:5601 >/dev/null 2>&1 &   # http://localhost:5601
   kubectl -n monitoring port-forward svc/jaeger 16686:16686 >/dev/null 2>&1 &                 # http://localhost:16686
   ```
   Logs: Dashboards → Discover, an index pattern `identity-provider-*`; audit lines with
   `json.audit:true`. Traces: Jaeger's UI, service `identity-provider` or `keycloak`, or a trace id.

   Retention and replicas (ADR-0020 §6) are applied by the `opensearch-setup` Job after every sync.
   Check them through the API (the port-forward on its own line):
   ```bash
   kubectl -n monitoring port-forward svc/opensearch-cluster-master 9200:9200 >/dev/null 2>&1 &
   ```
   ```bash
   kubectl -n monitoring logs job/opensearch-setup               # what the last run applied
   OS_PW=$(kubectl -n monitoring get secret opensearch-admin -o jsonpath='{.data.password}' | base64 -d)
   # os PATH [curl options...]: the path first, then any extra curl options (-X, -d, ...)
   os() { p=$1; shift; curl -sk -u "admin:$OS_PW" -H 'Content-Type: application/json' "$@" "https://localhost:9200/$p"; }
   os '_cat/indices?v&s=index&h=health,index,rep,docs.count,store.size'   # all green
   os '_plugins/_ism/explain/identity-provider-*,jaeger-*?pretty' | grep -E '"index"|policy_id"'
   ```
   An index that no policy matches stays until it is deleted by hand, e.g. Jaeger's indices from
   before #143: `os 'jaeger-jaeger-*' -X DELETE`. Which operations fill the span indices:
   ```bash
   os 'jaeger-span-*/_search?size=0' -d '{"aggs":{"svc":{"terms":{"field":"process.serviceName","size":5},
     "aggs":{"ops":{"terms":{"field":"operationName","size":5}}}}}}' | grep -oE '"key":"[^"]*","doc_count":[0-9]+'
   ```
   `_cat/indices` counts nested documents too (Jaeger keeps tags as nested documents); the number of
   spans is `os 'jaeger-span-*/_count'`. `_cat/allocation` shows the node's disk, not the PVC's size: k3d's `local-path` volumes are
   directories on the node and don't enforce their `5Gi`.

8. Switch profiles (and back). Change the one line, check which Applications it brings, and
   merge it as a pull request; Argo CD installs the new profile and prunes the old one:
   ```bash
   # deploy/monitoring/kustomization.yaml:  resources: [profiles/grafana]  or  [profiles/opensearch]
   # the Applications the chosen profile brings, read from Git (no ksops or age key needed)
   M=deploy/monitoring; P=$(awk '/^ *- *profiles\//{print $2}' $M/kustomization.yaml)
   for d in base $(sed -n 's#.*\.\./\.\./\(components/[a-z-]*\).*#\1#p' $M/$P/kustomization.yaml); do
     awk '/^kind: Application$/{a=1} a && /^  name:/{print $2; a=0}' $M/$d/applications/*.yaml
   done
   # after the merge:
   kubectl -n argocd get applications            # the old profile's Applications are gone (step 2)
   kubectl -n monitoring get pods
   kubectl -n monitoring get pvc                 # the old profile's volumes stay
   ```
   - **Data stays if the chart keeps the volume.** Tempo's PVC is kept, and Loki's with
     `whenDeleted: Retain` in its values (the chart's default deletes it, ADR-0020 §5); switching
     back reattaches them. Check `kubectl -n monitoring get pvc` after a switch. Delete a PVC only
     to drop that backend's data.
   - **Data sources follow the profile.** The components' data source files say `prune: true`,
     so Grafana deletes Loki's and Tempo's when they leave. A data source provisioned without it
     (Jaeger's, before #144) stays until Grafana restarts; then restart the port-forward:
     ```bash
     kubectl -n monitoring delete pod -l app.kubernetes.io/name=grafana
     ```
   - **Check traces end to end** with the test span from step 5 and the Collector's counters:
     `sent` grows and `send_failed` stays 0. If it doesn't, restart the Collector
     (`kubectl -n monitoring rollout restart deploy/otel-collector`).

## Encrypting or editing secrets

Plaintext secret values never live under a `*.enc.yaml` name, not even for a minute: one early `git add`
would publish them. `deploy/check-secrets-encrypted.sh` (also run in CI) fails if a committed `*.enc.yaml`
contains a plaintext value.

```bash
# Edit the existing encrypted secret in place (needs ~/.config/sops/age/keys.txt).
# sops decrypts into a temporary file, opens $EDITOR, and re-encrypts on save.
sops deploy/overlays/local/secret.enc.yaml

# Create it from scratch: write the plaintext outside the repository, then encrypt into place.
cp deploy/overlays/local/secret.example.yaml /tmp/secret.yaml   # edit the passwords in /tmp/secret.yaml
sops encrypt --filename-override deploy/overlays/local/secret.enc.yaml /tmp/secret.yaml \
  > deploy/overlays/local/secret.enc.yaml
shred -u /tmp/secret.yaml

# Check before committing
deploy/check-secrets-encrypted.sh
```

## Clean up

```bash
k3d cluster delete identity-provider
```
