# Kubernetes Deployment (`deploy/`)

Plain Kubernetes manifests composed with Kustomize (see [ADR-0012](../docs/adr/0012-kubernetes-deployment.md)).

## Local `k3d` quickstart

1. Create the local cluster:
   ```bash
   k3d cluster create --config deploy/k3d-config.yaml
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

4. Wait for Postgres, Keycloak, the idempotent bootstrap Job, and the facade to become ready:
   ```bash
   kubectl -n identity-provider get pods -w
   kubectl -n identity-provider wait --for=condition=complete job/identity-provider-bootstrap --timeout=3m
   kubectl -n identity-provider rollout status deployment/identity-provider --timeout=3m
   ```

5. Reach the facade health endpoint via port-forward (Operator API and Keycloak Admin stay internal-only):
   ```bash
   kubectl -n identity-provider port-forward svc/identity-provider 18080:8080
   curl -fsS http://localhost:18080/actuator/health
   ```

## Clean up

```bash
k3d cluster delete identity-provider
```
