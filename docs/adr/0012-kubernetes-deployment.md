# ADR-0012: Kubernetes deployment — images, manifests, and GitOps

Status: Accepted
Date: 2026-12-07

## Context

Phase 5 (plan §6.2) moves the platform from Docker Compose to a local k3d
cluster delivered by Argo CD, with SOPS-encrypted secrets and an Ingress
allowlist (I1–I3). Before writing manifests, four questions need an answer:
where the manifests live, how Keycloak runs, where images come from, and how
the login theme (ADR-0010) reaches the cluster.

## Decision

### 1. Manifests live in this repository, under `deploy/`

One product, one repository: a pull request that changes code can change its
deployment in the same review. Argo CD watches `deploy/` on `main`. A separate
GitOps repository is the usual choice when many teams deploy many services;
that isn't this project's situation.

### 2. Plain manifests and Kustomize, no Helm chart or operator for Keycloak

Postgres, Keycloak, and the facade are plain Kubernetes manifests (Deployments
or a StatefulSet, Services, ConfigMaps, Secrets, Ingress), composed with
Kustomize. Every setting stays visible in Git, which matters for a project whose
point is to understand each piece. The Keycloak Operator or a Helm chart would
save YAML but hide most of the configuration that ADR-0001, ADR-0006, and
ADR-0010 depend on (hostname, issuer, health, theme).

### 3. Two images, built by CI and published to GHCR

| Image | Built from | Contents |
|---|---|---|
| `ghcr.io/ffetih/identity-provider` | `Dockerfile` | The facade: Spring Boot layers on a Java 25 JRE, non-root |
| `ghcr.io/ffetih/identity-provider-keycloak` | `docker/keycloak/Dockerfile` | Keycloak 26.8.2 with the login theme, pre-built (`kc.sh build`) for `start --optimized` |

The `images` job in `ci.yml` builds both on every pull request (without
pushing) and pushes them only from `main` and `v*` tags, and only after the
build and test job passed. Tags: the short commit SHA (what manifests pin), the
branch name, and the release version for tags.

The facade image packages the jar that the build job just tested (passed on as
a workflow artifact) instead of compiling it again inside Docker. The image
then holds exactly the tested bytes, and the image build needs no Maven Central,
which rate-limits busy CI runners (HTTP 429).

Baking the theme into the Keycloak image answers ADR-0010's open question for
Kubernetes: no volume or ConfigMap is needed, and the theme version always
matches the image.

### 4. Public issuer, internal Admin API

Keycloak is reached two ways. Tenants and browsers use the public hostname
through the Ingress, which is what the `issuer` claim must contain. The facade
calls Keycloak's Admin API and JWKS through the cluster-internal Service, never
through the Ingress. The facade already separates these
(`identity-provider.issuer-base-url` versus `identity-provider.keycloak.base-url`,
ADR-0006), so the manifests only need to set both.

## Consequences

**Good:**

- The manifests that Argo CD applies are exactly what reviewers see in pull requests.
- The images are reproducible from Git, and every deployed version maps to a commit.
- The login theme can't drift from the Keycloak version it was written for.

**Bad / costs:**

- No Helm chart for others to reuse. This is a product deployment, not a
  distributable package.
- GHCR packages are private by default. For k3d to pull without credentials,
  the two packages are set to public once in GitHub's package settings;
  otherwise the cluster needs an image pull secret.
- Rebuilding the Keycloak image is the only way to change the theme in the
  cluster. That's intended.
