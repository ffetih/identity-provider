# Daily Access (local k3d cluster)

The commands used every day on the local cluster, in one place. Details and
background live in the [Operator Runbook](operator-runbook.md), the
[Tenant API Guide](tenant-api-guide.md) and [deploy/README.md](../deploy/README.md).
This page is a cheat sheet; it will move to the documentation site.

Two rules hold for everything below:

- **Secrets never reach the screen.** Passwords go to the clipboard, secrets and
  tokens into shell variables; print only their length.
- **No `!` inside double quotes.** Bash history expansion rewrites it
  (`"Aa1!$(…)"` silently became a different, guessable string).

## 1. Port-forwards (the operator doors)

```bash
kubectl -n argocd port-forward svc/argocd-server 8443:443 >/dev/null 2>&1 &                       # https://localhost:8443
kubectl -n monitoring port-forward svc/kube-prometheus-stack-grafana 3000:80 >/dev/null 2>&1 &   # http://localhost:3000
kubectl -n monitoring port-forward svc/kube-prometheus-stack-prometheus 9090:9090 >/dev/null 2>&1 &
kubectl -n identity-provider port-forward svc/keycloak 8180:8080 >/dev/null 2>&1 &                # platform realm
kubectl -n identity-provider port-forward svc/identity-provider 8081:8080 >/dev/null 2>&1 &      # facade
```

In the OpenSearch profile (deploy/monitoring/kustomization.yaml), logs and traces have their own
UIs instead of Grafana's Loki and Tempo:

```bash
kubectl -n monitoring port-forward svc/opensearch-dashboards 5601:5601 >/dev/null 2>&1 &         # http://localhost:5601 (admin)
kubectl -n monitoring port-forward svc/jaeger 16686:16686 >/dev/null 2>&1 &                        # http://localhost:16686
kubectl -n monitoring get secret opensearch-admin -o jsonpath='{.data.password}' | base64 -d | clip.exe
```

A forward to a Service is bound to one pod. When that pod is replaced (rollout,
restart, a new image) the forward stops working without saying so: restart it.

```bash
pgrep -af port-forward                                  # which forwards are alive
pkill -f 'port-forward svc/keycloak'                    # stop one, by its Service name
```

The public door needs no forward: `http://id.localtest.me:8080` (Tenant API,
tenant OIDC endpoints).

## 2. Passwords into the clipboard

```bash
kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d | clip.exe
kubectl -n monitoring get secret grafana-admin -o jsonpath='{.data.admin-password}' | base64 -d | clip.exe
```

Argo CD's user is `admin`, Grafana's `admin`. The operator account's password is
your own; until you change it, the temporary one is in the cluster:

```bash
kubectl -n identity-provider get secret identity-provider-secrets \
  -o jsonpath='{.data.BOOTSTRAP_OPERATOR_TEMPORARY_PASSWORD}' | base64 -d | clip.exe
```

## 3. Tokens

**Operator** (device flow; needs the `8180` and `8081` forwards):

```bash
DEVICE_JSON=$(curl -fsS -X POST http://localhost:8180/realms/platform/protocol/openid-connect/auth/device \
  -d 'client_id=operator-cli')
echo "$DEVICE_JSON" | jq -r .verification_uri_complete     # open it, sign in
DEVICE_CODE=$(echo "$DEVICE_JSON" | jq -r .device_code)

OPERATOR_TOKEN=$(curl -fsS -X POST http://localhost:8180/realms/platform/protocol/openid-connect/token \
  -d 'grant_type=urn:ietf:params:oauth:grant-type:device_code' -d 'client_id=operator-cli' \
  -d "device_code=$DEVICE_CODE" | jq -r .access_token)
curl -fsS http://localhost:8081/v1/operator/whoami -H "Authorization: Bearer $OPERATOR_TOKEN" | jq .
```

**A tenant's management secret** is shown once, at onboarding. Lost it (a closed
terminal tab is enough)? Rotate: the old one stops working at once.

```bash
TENANT_SECRET=$(curl -fsS -X POST http://localhost:8081/v1/operator/tenants/acme/credentials/rotate \
  -H "Authorization: Bearer $OPERATOR_TOKEN" | jq -r .clientSecret)
echo "secret length: ${#TENANT_SECRET}"                    # 43; 4 means "null"
```

**Tenant** (public door):

```bash
TENANT_TOKEN=$(curl -fsS -X POST http://id.localtest.me:8080/realms/acme/protocol/openid-connect/token \
  -d 'grant_type=client_credentials' -d 'client_id=tenant-management' \
  --data-urlencode "client_secret=$TENANT_SECRET" | jq -r .access_token)
echo "token length: ${#TENANT_TOKEN}"
curl -fsS 'http://id.localtest.me:8080/v1/tenants/acme/users?search=ali' \
  -H "Authorization: Bearer $TENANT_TOKEN" | jq '.users[] | {id, username, email}'
```

Operator and tenant tokens live 5 minutes. A `401` later on means: get a new one.

**Traffic without a token**, for traces and dashboards:

```bash
curl -s -o /dev/null -w 'facade   %{http_code}\n' -H 'Authorization: Bearer not-a-jwt' \
  http://id.localtest.me:8080/v1/tenants/acme/users                          # 401
curl -s -o /dev/null -w 'keycloak %{http_code}\n' \
  http://id.localtest.me:8080/realms/acme/.well-known/openid-configuration  # 200
```

The first request after a new pod can return `000` (cold start): run it again.

## 4. What is deployed

```bash
kubectl -n argocd get applications
kubectl -n identity-provider get deploy \
  -o custom-columns='NAME:.metadata.name,IMAGE:.spec.template.spec.containers[*].image'
kubectl -n identity-provider get pods
kubectl -n identity-provider rollout status deploy/keycloak --timeout=5m
kubectl -n identity-provider exec deploy/identity-provider -- env | grep -E '^(OTEL|MANAGEMENT)_'
```

Argo CD polls Git about every three minutes. To pick up a merge now:

```bash
kubectl -n argocd annotate application monitoring argocd.argoproj.io/refresh=hard --overwrite
```

A child Application whose values come from Git (`otel-collector`, `tempo`, …)
syncs on its own card: the parent's *Last Sync* doesn't move.

A sync stuck on a failing deploy retries with backoff; its state is in
`kubectl -n argocd get application <name> -o jsonpath='{.status.operationState.message}'`.
Fix it in Git (selfHeal undoes manual changes); if the retries are still
waiting, **Terminate** and **Sync** in the UI.

Restart a workload with `kubectl rollout restart deploy/<name>` or by deleting
its pod; neither changes what Argo CD compares. Keycloak uses `Recreate`: it
answers `503` until the new pod is ready.

## 5. Traces, logs, counters

Grafana → Explore. Tempo, TraceQL:

```
{ name = "GET /admin/realms/{realm}/users" }                  # by span name: fast
{ resource.service.name = "identity-provider" }               # attribute filters: slower
{ span.url.query =~ ".*=[^*&].*" }                            # unmasked query values: expect none
```

The **Search** tab's limit of 20 returns 20 traces, not the newest 20: narrow
the time range or the query.

Loki:

```
{app="identity-provider"} | json
{app="identity-provider", audit="true"} | json | tenantId="acme"
```

The Collector's counters (accepted spans should equal sent spans):

```bash
IP=$(kubectl -n monitoring get pod -l app.kubernetes.io/instance=otel-collector -o jsonpath='{.items[0].status.podIP}')
kubectl run otel-metrics --rm -i --restart=Never --image=curlimages/curl --command -- \
  sh -c "curl -s http://$IP:8888/metrics" | grep -E '^otelcol_(receiver_(accepted|refused)|exporter_(sent|send_failed))_spans'
```

## 6. When something doesn't answer

| Symptom | Look at |
|---|---|
| A `localhost` page doesn't load | `pgrep -af port-forward`; restart the forward |
| Grafana `503` | `curl -s localhost:3000/api/health`; `kubectl -n monitoring get pods -l app.kubernetes.io/name=grafana` (3/3?) |
| `000` / `Resolving timed out` inside the cluster | the CoreDNS add-on: `kubectl apply -k deploy/k3d` |
| An app stays `OutOfSync` or `Progressing` | its `operationState` (section 4) and `kubectl get pods` |
| A trace is missing in Tempo | sampling, then the Collector's counters (section 5) |
