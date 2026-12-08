# Kubernetes Deployment (`deploy/`)

Plain Kubernetes manifests composed with Kustomize (see [ADR-0012](../docs/adr/0012-kubernetes-deployment.md)).

## Local `k3d` quickstart (GitOps with Argo CD + SOPS)

See [ADR-0015](../docs/adr/0015-sops-and-argocd-gitops.md) for the SOPS + `age` + KSOPS design.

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
     kubectl -n identity-provider port-forward svc/identity-provider 8081:8080 9000:9000
     curl -fsS http://localhost:9000/actuator/health
     ```

The `platform` realm's frontend URL (`http://localhost:8180`) is set only by a fresh bootstrap. A cluster
bootstrapped before ADR-0013 keeps its old issuer; recreate it (`k3d cluster delete identity-provider`).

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
