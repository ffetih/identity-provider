# Testing

## Strategy

| Level | Tools | Speed | Example |
|---|---|---|---|
| Unit | JUnit 5, AssertJ | ms | `KeycloakRealmRolesConverterTest` |
| Web slice | MockMvc, `jwt()` | seconds | `OperatorSecurityTest` |
| Integration | Testcontainers, real Keycloak 26.8.2 | 20–60 s | `OperatorSecurityIT` |

Note: MockMvc's `jwt()` skips the real `JwtDecoder` and the chain's converter.
Wiring is proven only by integration tests with real tokens.

## How to run

- All: `./mvnw verify`
- One unit test: `./mvnw test -Dtest='Class#method'`
- One integration test: `./mvnw verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='Class#method'`

## Verification matrix

| Requirement | Test | Proves | Breaks when (mutation check) |
|---|---|---|---|
