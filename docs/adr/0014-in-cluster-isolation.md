# ADR-0014: In-cluster isolation — NetworkPolicies, pod security, bootstrap ordering

Status: Accepted
Date: 2026-12-07

## Context

ADR-0013 built the outer wall: the Ingress allowlist decides what the internet
reaches. Inside the cluster, every pod could still open a connection to every
other pod. A compromised or simply misconfigured workload could talk to
Postgres directly, call Keycloak's Admin API, or reach the Operator API on the
facade, without ever crossing the Ingress. Two smaller issues remained from
ADR-0012:

- The facade and bootstrap containers run as a non-root user, but nothing in
  the pod spec enforces it or drops Linux capabilities.
- The bootstrap Job raced Keycloak's startup and needed several restarts
  before it succeeded.

## Decision

### 1. NetworkPolicies: default-deny ingress, then one allow rule per edge

`deploy/base/networkpolicies.yaml` starts with a policy that selects every pod
in the namespace and allows no ingress. Each allowed connection is then listed
explicitly:

| Destination | Port | Allowed sources |
|---|---|---|
| `postgres` | 5432 | `keycloak` |
| `keycloak` | 8080 | `identity-provider`, `identity-provider-bootstrap`, Traefik (`kube-system`) |
| `keycloak` | 9000 | `identity-provider-bootstrap` (readiness wait) |
| `identity-provider` | 8080 | Traefik (`kube-system`) |

- Traefik is matched by namespace **and** pod label in one peer, so other
  `kube-system` pods are not trusted.
- Kubelet probes come from the node, which Kubernetes always allows, so they
  need no rule. `kubectl port-forward` connects from inside the pod's own
  network namespace, so the operator door (ADR-0013 §3) is not affected.
- Only ingress is restricted. Egress rules (DNS, Keycloak to Postgres, image
  pulls) add more YAML for little gain while every workload here is ours.
- k3s enforces NetworkPolicies with its embedded kube-router controller; no
  extra CNI is needed.

The policies trust the `app` label. Anyone who can create pods in the
namespace can create a pod labelled `app=keycloak` and reach Postgres. That is
the normal NetworkPolicy model: RBAC decides who can create pods, and the
policies decide which pods can talk.

### 2. Pod security for the facade and the bootstrap Job

Both pods set `runAsNonRoot: true`, `seccompProfile: RuntimeDefault`, and in
each container `allowPrivilegeEscalation: false` and `capabilities.drop:
["ALL"]`. The image's user is the name `app`, which the kubelet cannot verify
as non-root, so the pods also pin its numeric id (`runAsUser`/`runAsGroup`
999). A later image change can switch the Dockerfile to a numeric `USER`.

`readOnlyRootFilesystem` is left out for now: Spring Boot writes to `/tmp`,
so it needs an `emptyDir` mount and a test first.

Postgres and Keycloak keep their upstream images' defaults in this step.

### 3. Bootstrap waits for Keycloak's readiness

The bootstrap Job gets an init container (`busybox`) that polls
`http://keycloak:9000/health/ready` every 2 seconds for up to 5 minutes. The
bootstrap container starts only after Keycloak reports ready, so a fresh
cluster completes bootstrap in one run with no restarts. The Job's
`backoffLimit` stays as a safety net. Port 9000 is opened to the bootstrap pod
only, for this check.

### 4. Labels

Every resource and pod template carries `app.kubernetes.io/part-of:
identity-provider` (Kustomize `labels` with `includeSelectors: false`), and
each manifest sets `app.kubernetes.io/name` and `app.kubernetes.io/component`.
Selectors keep the existing `app` label, because a Deployment's selector
cannot be changed in place.

### 5. Verification

`deploy/verify-networkpolicies.sh` starts throwaway pods with and without the
allowed labels and records whether each connection opens or times out. Each
`BLOCKED` case has an `OPEN` positive control next to it, so a broken probe
can't pass as a working policy.

## Consequences

**Good:**

- A pod that is not on the list can't reach the database, the Admin API, or
  the Operator API, even from inside the namespace.
- The facade and bootstrap containers can't gain privileges or use Linux
  capabilities.
- Fresh clusters bootstrap in one clean run, which Argo CD's sync status will
  show as healthy instead of retrying.

**Bad / costs:**

- Each new connection between components now needs a policy change, and a
  missing rule shows up as a timeout, not an error message.
- The numeric user id is duplicated between the image and the manifests until
  the Dockerfile pins it.
- Kustomize also puts the shared label on Postgres's `volumeClaimTemplates`,
  a field that can't be changed on an existing StatefulSet. Changing that label
  later means recreating the StatefulSet (the data volume survives).
- A pod that starts and immediately makes a request can fail its first DNS
  lookup while its network is still being set up. `verify-ingress.sh` waits for
  the entry point before its checks; applications should retry at start-up.
