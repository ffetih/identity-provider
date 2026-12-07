# Kubernetes Deployment (`deploy/`)

Plain Kubernetes manifests composed with Kustomize (see [ADR-0012](../docs/adr/0012-kubernetes-deployment.md)).

## Local `k3d` quickstart

1. Create the local cluster and its add-ons (in-cluster DNS for `id.localtest.me`, ADR-0013):
   ```bash
   k3d cluster create --config deploy/k3d-config.yaml
   kubectl apply -k deploy/k3d
   # k3s installs Traefik (and its IngressRoute CRD) a minute after the cluster starts
   until kubectl get crd ingressroutes.traefik.io >/dev/null 2>&1; do sleep 3; done
   kubectl wait --for=condition=established crd/ingressroutes.traefik.io --timeout=60s
   ```

2. Create the local secret (kept out of Git until SOPS + age is added):
   ```bash
   cp deploy/overlays/local/secret.example.yaml deploy/overlays/local/secret.yaml
   # Replace placeholder passwords in deploy/overlays/local/secret.yaml
   kubectl apply -f deploy/base/namespace.yaml
   kubectl apply -f deploy/overlays/local/secret.yaml
   ```

3. Apply the Kustomize overlay (when updating image tags, delete the immutable bootstrap Job first — bootstrap is idempotent per ADR-0002):
   ```bash
   kubectl -n identity-provider delete job identity-provider-bootstrap --ignore-not-found
   kubectl apply -k deploy/overlays/local
   ```

4. Wait for Postgres, Keycloak, the idempotent bootstrap Job, and the facade to become ready (the Job's init container waits for Keycloak, so on a fresh cluster the bootstrap pod shows `0` restarts):
   ```bash
   kubectl -n identity-provider get pods -w
   kubectl -n identity-provider wait --for=condition=complete job/identity-provider-bootstrap --timeout=3m
   kubectl -n identity-provider rollout status deployment/identity-provider --timeout=3m
   ```

5. Verify the inner wall (NetworkPolicies, [ADR-0014](../docs/adr/0014-in-cluster-isolation.md)):
   ```bash
   deploy/verify-networkpolicies.sh
   ```

6. Verify the public Ingress allowlist (I1–I3, [ADR-0013](../docs/adr/0013-ingress-allowlist.md)), from the host and from inside the cluster:
   ```bash
   deploy/verify-ingress.sh
   kubectl run ingress-probe --rm -i --restart=Never --image=curlimages/curl \
     --command -- sh -s < deploy/verify-ingress.sh
   ```

7. Use the two doors:
   - Public (Ingress): `http://id.localtest.me:8080` — Tenant API (`/v1/tenants/**`) and tenant OIDC endpoints, e.g.
     `curl -s http://id.localtest.me:8080/realms/acme/.well-known/openid-configuration`.
   - Operator (port-forward): the `platform` realm on `localhost:8180` and the facade on `localhost:8081`; see the
     [Operator Runbook](../docs/operator-runbook.md#on-the-local-k3d-cluster).
     ```bash
     kubectl -n identity-provider port-forward svc/keycloak 8180:8080 &
     kubectl -n identity-provider port-forward svc/identity-provider 8081:8080
     curl -fsS http://localhost:8081/actuator/health
     ```

The `platform` realm's frontend URL (`http://localhost:8180`) is set only by a fresh bootstrap. A cluster
bootstrapped before ADR-0013 keeps its old issuer; recreate it (`k3d cluster delete identity-provider`).

## Clean up

```bash
k3d cluster delete identity-provider
```
