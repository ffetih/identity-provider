# Recovery and Rotation Runbook

What to do when access is lost or a platform secret must change. Day-to-day
tenant work (onboarding, suspension, tenant credential rotation) is in the
[Operator Runbook](operator-runbook.md); alerts are answered there too.

All commands assume the local k3d cluster (ADR-0012) and a terminal in the
repository. `NS=identity-provider` is set once:

```bash
NS=identity-provider
```

## Ground rules

- **Nobody holds a master admin.** After bootstrap, `master` has no human
  account (I4, ADR-0002): only the facade's service account
  `identity-provider-admin`, which may create realms and nothing more. Changing
  anything in `master` or in the `platform` realm therefore starts with a
  **temporary admin** (section 1) and ends with deleting it (section 4).
- **The temporary admin lives for minutes,** inside the cluster only. There is
  no Ingress route to the Admin Console (ADR-0013); everything goes through
  `kcadm.sh` inside the Keycloak pod.
- **Secrets change in Git first.** The values the cluster uses come from the
  SOPS files (ADR-0015). A value changed only in Keycloak or only in the
  cluster is undone by the next sync, or breaks the next bootstrap run.
- **Type passwords, don't paste them into commands.** `read -rs` keeps them out
  of the shell history and off the screen.

| Situation | Sections |
|---|---|
| The operator forgot the `platform` password | 1 → 2 → 4 |
| Rotate the facade's service-account secret (leaked, or scheduled) | 3.1 → 1 → 3.2, 3.3 → 4 |
| Rotate Grafana's admin password | 5 |
| The `age` private key is lost | 6 |

## 1. Create a temporary master admin

Keycloak's `kc.sh bootstrap-admin` adds an admin user to `master` directly in
the database. Keycloak's documentation asks for all Keycloak nodes to be
stopped first, so the platform's sign-ins and the facade's engine calls are
down for the next few minutes (the facade answers `503`, ADR-0009).

```bash
# 0. Pause Argo CD's auto-sync for the application: its self-heal would scale
#    Keycloak back to 1 within seconds, while bootstrap-admin needs it stopped
kubectl -n argocd patch application identity-provider --type merge \
  -p '{"spec":{"syncPolicy":{"automated":null}}}'

# 1. Stop Keycloak
kubectl -n $NS scale deploy/keycloak --replicas=0
kubectl -n $NS wait --for=delete pod -l app=keycloak --timeout=120s

# 2. The temporary password, as a short-lived Secret
read -rs -p "Temporary admin password: " TMP_PW; echo
kubectl -n $NS create secret generic kc-recovery --from-literal=password="$TMP_PW"

# 3. A one-off pod with Keycloak's own pod spec (image, database settings, labels),
#    running bootstrap-admin instead of the server. The app=keycloak label is what
#    the Postgres NetworkPolicy admits (ADR-0014).
kubectl -n $NS get deploy keycloak -o json | jq '
  {apiVersion: "v1", kind: "Pod",
   metadata: {name: "kc-recovery", namespace: .metadata.namespace, labels: {app: "keycloak"}},
   spec: (.spec.template.spec + {restartPolicy: "Never"})}
  | .spec.containers[0].args = ["bootstrap-admin", "user", "--username", "tmpadm",
                                "--password:env", "TMP_ADMIN_PASSWORD", "--no-prompt", "--optimized"]
  | .spec.containers[0].env += [{name: "TMP_ADMIN_PASSWORD",
                                 valueFrom: {secretKeyRef: {name: "kc-recovery", key: "password"}}}]
  | del(.spec.containers[0].startupProbe, .spec.containers[0].readinessProbe, .spec.containers[0].livenessProbe)
' | kubectl apply -f -

# 4. Wait for "KC-SERVICES0077: Created temporary admin user with username tmpadm"
kubectl -n $NS logs -f kc-recovery

# 5. Clean up and start Keycloak again
kubectl -n $NS delete pod kc-recovery
kubectl -n $NS delete secret kc-recovery
kubectl -n $NS scale deploy/keycloak --replicas=1
kubectl -n $NS rollout status deploy/keycloak --timeout=5m

# 6. Turn auto-sync back on (the Application as it is in Git)
kubectl apply -f deploy/argocd/application.yaml
```

Don't skip step 6: without auto-sync, merged changes (section 3) never reach
the cluster.

Then sign in with `kcadm.sh` inside the Keycloak pod. Its config goes to
`/tmp`, so nothing is left in the image's home directory. `kcadm.sh` accepts
`--config` only after the subcommand (`kcadm.sh get users --config …`), so a
shell function appends it:

```bash
kubectl -n $NS exec -it deploy/keycloak -- bash
# inside the pod:
kcadm() { /opt/keycloak/bin/kcadm.sh "$@" --config /tmp/kcadm.config; }
kcadm config credentials --server http://localhost:8080 --realm master --user tmpadm   # prompts for the password
kcadm get users -r master --fields username        # only tmpadm
```

The facade's service account doesn't show up: Keycloak leaves service-account
users out of user searches. So this list is exactly the humans in `master`,
which I4 says must be empty outside a recovery.

Keep this shell open for sections 2 to 4. If a pause gets long, `kcadm`
answers "Session has expired": `master`'s session ends after 30 minutes without
use. Run `kcadm config credentials …` again; the temporary admin is still there.

## 2. Reset the operator's password

Inside the pod (section 1). The new password is temporary: the operator must
replace it at the next sign-in, at `http://localhost:8180/realms/platform/account`.

```bash
kcadm set-password -r platform --username operator --temporary   # prompts for the new password
```

The operator's username is `BOOTSTRAP_OPERATOR_USERNAME` in
`deploy/base/configmap.yaml` (`operator`).

## 3. Rotate the facade's service-account secret

The secret lives in two places that must agree: Keycloak's client
`identity-provider-admin` in `master`, and `IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET`
in `deploy/overlays/local/secret.enc.yaml`, which both the facade and the
bootstrap Job read. Change Git first, then Keycloak, then restart the facade.
Do 3.1 before section 1, so the temporary admin exists only for 3.2.

**3.1 In Git.** Generate the new value and put it into the encrypted file:

```bash
openssl rand -base64 32                                  # the new secret; copy it
sops deploy/overlays/local/secret.enc.yaml               # replace IDENTITY_PROVIDER_SERVICE_ACCOUNT_SECRET
deploy/check-secrets-encrypted.sh
git switch -c rotate-service-account-secret
git commit -am "Rotate the facade's service-account secret" && git push -u origin HEAD
gh pr create --fill                                       # merge it
```

After the merge Argo CD updates the Secret, and the facade keeps working: it
read the old value at startup. The PostSync bootstrap Job fails until step 3.2,
because neither the deleted bootstrap admin nor the new secret can sign in to
`master` yet; Argo CD retries it. That failure is expected.

**3.2 In Keycloak,** inside the pod (section 1), with the same new value:

```bash
ID=$(kcadm get clients -r master -q clientId=identity-provider-admin --fields id --format csv --noquotes)
read -rs -p "New service-account secret: " NEW_SECRET; echo
kcadm update "clients/$ID" -r master -s "secret=$NEW_SECRET"
```

From here the facade's cached service-account token works until it expires
(Keycloak's default is 60 s); its next token request uses the old secret and
fails, so restart the facade right away:

**3.3 Restart the facade** (outside the pod):

```bash
kubectl -n $NS rollout restart deploy/identity-provider
kubectl -n $NS rollout status deploy/identity-provider --timeout=180s
```

Then run the bootstrap Job once more: in the Argo CD UI, `identity-provider` →
**SYNC** → **SYNCHRONIZE**. Automated sync doesn't retry a sync that already
failed for the same commit, so the failed PostSync from 3.1 stays failed until
this manual sync. This time the Job reports "already bootstrapped".

Check that the facade reaches Keycloak: the
"Keycloak calls by outcome" panel shows `SUCCESS` for the token endpoint, or
call any Operator API endpoint.

## 4. Delete the temporary admin and check I4

Inside the pod:

```bash
TMP_ID=$(kcadm get users -r master -q username=tmpadm -q exact=true --fields id --format csv --noquotes)
kcadm delete "users/$TMP_ID" -r master
rm -f /tmp/kcadm.config
exit
```

Check that `tmpadm` is really gone: signing in with it must now fail.

```bash
kubectl -n $NS exec -it deploy/keycloak -- /opt/keycloak/bin/kcadm.sh config credentials \
  --config /tmp/check.config --server http://localhost:8080 --realm master --user tmpadm
# expected: "Invalid user credentials"
```

## 5. Rotate Grafana's admin password

Grafana keeps its users in a database on the pod's own disk (no persistent
volume), so a restarted pod creates the admin from the Secret again.

```bash
sops deploy/monitoring/base/grafana-admin.enc.yaml            # change admin-password
deploy/check-secrets-encrypted.sh
# commit, push, pull request, merge; then after Argo CD has synced the Secret:
kubectl -n monitoring rollout restart deploy/kube-prometheus-stack-grafana
```

Dashboards come back from their ConfigMaps (ADR-0018 §7); anything changed by
hand in Grafana's UI is lost, as on every restart.

## 6. The age private key is lost

Without the private key nobody can decrypt the `*.enc.yaml` files: KSOPS
fails, and Argo CD can no longer sync `identity-provider` or `monitoring`. The
workloads keep running, because their Secrets already exist in the cluster.
Recover from those live Secrets:

```bash
# 1. A new key pair; keep a copy of keys.txt in your password manager this time
age-keygen -o ~/.config/sops/age/keys.txt                # prints the new public key
#    Put the new public key into .sops.yaml (creation_rules[0].age)

# 2. Re-encrypt each secret from its live value, plaintext only in /tmp
for s in "$NS identity-provider-secrets deploy/overlays/local/secret.enc.yaml" \
         "monitoring grafana-admin deploy/monitoring/base/grafana-admin.enc.yaml"; do
  set -- $s
  kubectl -n "$1" get secret "$2" -o json \
    | jq '{apiVersion, kind, type, metadata: {name: .metadata.name, namespace: .metadata.namespace},
           stringData: (.data | map_values(@base64d))}' > /tmp/plain.json
  sops encrypt --filename-override "$3" --input-type json --output-type yaml /tmp/plain.json > "$3"
  shred -u /tmp/plain.json
done
deploy/check-secrets-encrypted.sh

# 3. Give Argo CD the new key, then commit and merge the re-encrypted files
kubectl -n argocd delete secret sops-age
kubectl -n argocd create secret generic sops-age --from-file=keys.txt="$HOME/.config/sops/age/keys.txt"
kubectl -n argocd rollout restart deployment/argocd-repo-server
```

Annotations such as Grafana's sync wave are not part of the live Secret; add
them back to `grafana-admin.enc.yaml` with `sops` before committing (compare
with `grafana-admin.example.yaml`).

The old encrypted files stay readable in Git history to anyone who still has
the old key. If the key was lost because it leaked, rotate the secret values
too (sections 3 and 5), not only the key.

## Docker Compose (local development)

The same procedure without Kubernetes: stop Keycloak, run `bootstrap-admin`
from the same service definition, start Keycloak again.

```bash
docker compose stop keycloak
read -rs -p "Temporary admin password: " TMP_PW; echo
docker compose run --rm -e TMP_ADMIN_PASSWORD="$TMP_PW" keycloak \
  bootstrap-admin user --username tmpadm --password:env TMP_ADMIN_PASSWORD --no-prompt
docker compose start keycloak
docker compose exec keycloak bash    # then sections 2 to 4, as above
```
