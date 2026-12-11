# ADR-0002: Bootstrap Keycloak with a Java bootstrap command

Status: Accepted
Date: 2026-12-02

## Context

A fresh Keycloak starts with a temporary bootstrap admin in `master`. Plan §4.1
requires a different end state: a confidential service-account client in `master`
for the facade, a `platform` realm for the human operator, and no human account
left in `master` (invariant I4). This setup must be repeatable on a laptop, in CI
and in Kubernetes, and its result must be verifiable by automated tests. The
running facade must never hold the bootstrap admin credentials.

## Decision

Bootstrap is a separate entry point of the same Spring Boot application, enabled
by the `bootstrap` profile. It runs without a web server, performs its steps, and
exits. Locally it is started with `--spring.profiles.active=bootstrap`; in
Kubernetes it runs as a Job from the same image, with its own Secret.

It calls the Keycloak Admin REST API through the same internal adapter the facade
uses, and every step is idempotent ("ensure", not "create").

**Inputs** (environment variables or Secret, never committed): Keycloak URL,
bootstrap admin username and password, service-account client secret, operator
username and temporary password.

1. Sign in to `master` with the bootstrap admin. This is the only password-based
   sign-in in the platform: the operator's own one-time credential, used once
   against `master` on the internal network, never an end-user flow (ADR-0001
   still applies to all tenant sign-in).
2. Ensure the confidential client `identity-provider-admin` in `master`:
   service account on; standard flow, password grant and implicit flow off.
   Its secret is an input, provided by the operator, never generated or printed.
3. Grant the service account the smallest role set the facade needs
   (starting point: `create-realm`; verified by tests).
4. Ensure the `platform` realm, its `operator` role, and an operator user with a
   temporary password that must be changed at first sign-in.
5. Verify that the service account can obtain a token.
6. Only then delete the bootstrap admin from `master`.

On a later run, if the bootstrap admin can no longer sign in but the service
account can, the command reports "already bootstrapped" and exits successfully.

## Alternatives considered

1. **Shell script with `kcadm.sh`:** official tool and no Java code, but
   idempotency must be hand-written in Bash, and the result is hard to test.
2. **Realm import for `platform` plus a script:** declarative, but imports run
   only at startup, skip realms that already exist, cannot configure `master`,
   and put secrets into JSON files.
3. **The facade bootstraps itself at startup:** rejected, because the facade
   would need the bootstrap admin credentials at runtime.

## Consequences

**Good:**

- The Admin API adapter is written once and used by both the facade and bootstrap.
- The end state is tested against a real Keycloak (Testcontainers), including I4.
- Verify-before-delete (step 5 before step 6) prevents locking ourselves out.

**Bad / costs:**

- More Java code than a script.
- Bootstrap code ships in the facade image; the `bootstrap` profile and a
  separate Secret must keep it inactive and credential-free in the facade.
- Changing bootstrap-managed settings after the first run requires the
  break-glass procedure (temporary admin via `kc.sh bootstrap-admin`), written
  down in the [Recovery and Rotation Runbook](../modules/operations/pages/recovery-runbook.adoc).
