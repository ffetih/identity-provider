# ADR-0015: SOPS + age encrypted secrets and Argo CD GitOps delivery

Status: Accepted
Date: 2026-12-07

## Context

Up through ADR-0014, `deploy/overlays/local` was applied manually with
`kubectl apply -k`, and `identity-provider-secrets` lived in a gitignored
plaintext `secret.yaml`. That had two gaps called out in plan §6.2:

1. **No GitOps reconciliation:** cluster state could drift from `main`, and
   bumping the facade image required manually deleting the immutable
   `identity-provider-bootstrap` Job before re-applying.
2. **No encrypted secrets in Git:** secrets had to be copied and applied out of
   band, so Git was not the single source of truth.

We need a lightweight, self-contained GitOps setup for local `k3d` (and future
clusters) without introducing a heavyweight secret server like Vault in v1.

## Decision

### 1. SOPS + `age` for secrets in Git

- `.sops.yaml` pins the `age` public key and encrypts only `^(data|stringData)$`
  in `deploy/.*\.enc\.yaml$`. Kubernetes metadata (`kind`, `metadata.name`,
  `namespace`) stays readable in Git diffs while secret values are encrypted.
- The `age` private key (`keys.txt`) is never committed to Git; it lives on the
  operator's workstation (`~/.config/sops/age/keys.txt`) and is loaded once into
  the `argocd` namespace as a Secret named `sops-age`.
- `deploy/overlays/local/secret.enc.yaml` replaces the manual `secret.yaml`
  workflow.

### 2. KSOPS inside Argo CD's `repo-server`

- `deploy/argocd/` installs pinned upstream Argo CD (`v2.14.11`) patched with:
  - `argocd-cm`: `kustomize.buildOptions: --enable-alpha-plugins --enable-exec`
  - `argocd-repo-server`: an init container (`viaductoss/ksops:v4.3.2`) that
    copies `ksops` and `kustomize` into `/custom-tools`, and mounts the
    `sops-age` Secret read-only at `SOPS_AGE_KEY_FILE=/sops-age/keys.txt`.
- `deploy/overlays/local/kustomization.yaml` declares
  `generators: [ksops-generator.yaml]`, which decrypts `secret.enc.yaml` in
  memory during `kustomize build` so the decrypted `Secret` is applied directly
  to the `identity-provider` namespace without ever touching disk in Git.

### 3. Bootstrap Job as an Argo CD `PostSync` hook

- `deploy/base/bootstrap-job.yaml` carries:
  - `argocd.argoproj.io/hook: PostSync`
  - `argocd.argoproj.io/hook-delete-policy: BeforeHookCreation`
- On every Argo CD sync (including image bumps), Argo CD deletes the previous
  bootstrap Job and runs a fresh one after Postgres and Keycloak are synced.
  Because bootstrap is idempotent (ADR-0002) and its `wait-for-keycloak` init
  container waits for `:9000/health/ready`, re-runs are safe and clean.

### 4. Automated sync with prune & self-heal

- `deploy/argocd/application.yaml` defines the `identity-provider` `Application`
  watching `deploy/overlays/local` on `main` with `prune: true`,
  `selfHeal: true`, and `CreateNamespace=true`.

## Consequences

**Good:**
- Git is the single source of truth for both manifests and encrypted secrets.
- Zero extra stateful secret infrastructure (no Vault cluster or unsealing).
- Image bumps no longer fail on the immutable bootstrap Job.

**Bad / costs:**
- Plain `kubectl apply -k deploy/overlays/local` without KSOPS installed locally
  cannot execute the `ksops-generator.yaml` plugin; Argo CD (or `kustomize build
  --enable-alpha-plugins --enable-exec` with `ksops` on `PATH`) is the intended
  renderer.
- Rotating the `age` key requires re-encrypting `secret.enc.yaml` (`sops
  updatekeys`) and updating the `sops-age` Secret in the `argocd` namespace.
