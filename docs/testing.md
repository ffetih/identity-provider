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
- Coverage: `./mvnw verify` writes the combined unit + integration JaCoCo report to `target/site/jacoco/index.html`.
  CI uploads it as the `jacoco-report` artifact and adds a summary table to the run page.

## Conventions

- Every test class has a short Javadoc naming the ADR or invariant it protects, and a `@DisplayName`.
- Every test method has a `@DisplayName` that states the behaviour and its observable result, not the
  implementation (e.g. "Missing or malformed realm_access yields no authorities (fail closed)").
  Security tests also name the defence layer that rejects the request.
- The "Proves" column below uses the same sentences as the display names.
- IntelliJ, the JUnit XML reports and the CI "Test results" check show display names
  (surefire and failsafe use the phrased JUnit 5 reporter); the Maven console shows class and method names.
- Characterization tests pin Keycloak behaviour we rely on; see [keycloak-behaviour.md](keycloak-behaviour.md).

## Verification matrix

"(expected)" in the last column is a prediction: make that change, run the test, and replace
"(expected)" with "confirmed" when the test turns red. Undo the change afterwards.

| Requirement | Test | Proves | Breaks when (mutation check) |
|---|---|---|---|
| ADR-0002 step 1 | `MasterTokenClientIT#obtainsJwtForValidBootstrapCredentials` | Valid bootstrap credentials yield a JWT access token | (expected) sending a wrong `client_id` in `MasterTokenClient` |
| I10 | `MasterTokenClientIT#rejectsWrongPasswordWithoutLeakingIt` | Wrong password fails with `invalid_grant` and the password never appears in the error | (expected) adding the request form to the `KeycloakTokenException` message |
| ADR-0002 step 2 | `KeycloakAdminApiIT#ensuresServiceAccountClientAndIsIdempotent` | Ensures the master service-account client; a second run changes nothing | (expected) setting `directAccessGrantsEnabled` to `true` in the client payload |
| Secret rotation | `KeycloakAdminApiIT#updatesExistingClientSecretInPlace` | Secret rotation: the new secret works, the old one fails without leaking it | (expected) leaving the secret out of the update payload |
| ADR-0002 step 3, least privilege | `KeycloakAdminApiIT#grantsCreateRealmAsLeastPrivilegeRole` | `create-realm` is enough to administer own realms; `master` and other realms give 403 | (expected) granting `admin` instead of `create-realm` |
| ADR-0002 step 4 | `KeycloakAdminApiIT#ensuresPlatformRealmOperatorRoleAndUserIdempotently` | Ensures platform realm, operator role and user; a re-run never resets the operator's password | (expected) always setting the password in `ensureUserWithTemporaryPassword` |
| ADR-0002 step 4 | `KeycloakAdminApiIT#matchesExistingUserCaseInsensitively` | Finds an existing user case-insensitively (Keycloak stores usernames in lowercase) | (expected) `equals` instead of `equalsIgnoreCase` when matching usernames |
| ADR-0003 (#23) | `KeycloakAdminApiIT#cachedTokenCanAdministerNewlyCreatedRealmWithoutRefresh` | A cached token can administer a realm it just created; no token refresh is needed | n/a: characterization test, fails only if Keycloak's behaviour changes |
| ADR-0004 (#27) | `KeycloakAdminApiIT#serviceAccountListsOnlyRealmsItCreatedIncludingDisabledAndAttributes` | Service account lists only realms it created, including disabled ones, with attributes | n/a: characterization test, fails only if Keycloak's behaviour changes |
| ADR-0003, ADR-0001 | `KeycloakAdminApiIT#ensuresOperatorCliDeviceClientWithAudienceMapperAndRefusesPasswordGrant` | Ensures the operator-cli device client and audience mapper; the password grant is refused | (expected) enabling `directAccessGrantsEnabled` or dropping the device-grant attribute |
| ADR-0002 steps 1-6, I4 | `KeycloakBootstrapIT#bootstrapsKeycloakEnforcesI4AndSecondRunIsAlreadyBootstrapped` | End state reached, no human user left in `master` (I4); second run is `ALREADY_BOOTSTRAPPED` | (expected) skipping the bootstrap admin deletion in step 6 |
| ADR-0002, I10 | `KeycloakBootstrapIT#failsClearlyWhenNeitherBootstrapAdminNorServiceAccountCanAuthenticate` | Fails clearly without leaking secrets when neither admin nor service account can sign in | (expected) adding a secret to the `KeycloakBootstrapException` message |
| I10 | `KeycloakBootstrapIT#credentialsToStringDoesNotLeakSecrets` | `BootstrapCredentials.toString()` never contains secrets | (expected) removing the `toString()` override in `BootstrapCredentials` |
| ADR-0002 (profile isolation) | `BootstrapProfileTest#defaultProfileDoesNotLoadBootstrapBeans` | Default profile loads no bootstrap configuration, properties or runner | (expected) removing `@Profile("bootstrap")` from `BootstrapConfiguration` |
| I10 | `BootstrapProfileTest#propertiesToStringHidesSecrets` | `BootstrapProperties.toString()` never contains secrets | (expected) removing the `toString()` override in `BootstrapProperties` |
| ADR-0002 (runner) | `BootstrapProfileIT#bootstrapsKeycloakWithoutWebServerAndSecondRunSucceeds` | Bootstraps without a web server; a second run exits cleanly as already bootstrapped | (expected) removing `web-application-type: none` from `application-bootstrap.yaml` |
| Fail fast on config | `BootstrapProfileIT#failsFastWhenOperatorUsernameIsBlank` | Fails fast at startup when a required bootstrap property is blank | (expected) removing `@Validated` from `BootstrapProperties` |
| Runtime service-account token | `KeycloakAdminConfigurationIT#createsAndListsRealmsWhileReusingCachedServiceAccountToken` | Creates and lists realms while reusing one cached service-account token | (expected) removing `setClockSkew(10s)` (token not reused) or the 403-to-empty mapping (fresh Keycloak) |
| Least privilege at runtime | `KeycloakAdminConfigurationIT#cannotReadMasterOrPlatformRealms` | Runtime service account cannot read `master` or `platform` realms (403) | (expected) granting the service account `admin` in bootstrap |
| ADR-0003 (role mapping) | `KeycloakRealmRolesConverterTest#returnsEmptyWhenRealmAccessIsMissingOrMalformed` | Missing or malformed `realm_access` yields no authorities (fail closed) | (expected) replacing the `instanceof` checks with plain casts (ClassCastException) |
| ADR-0003 (role mapping) | `KeycloakRealmRolesConverterTest#ignoresNonStringAndBlankRoles` | Non-string and blank roles are ignored; valid roles get the `ROLE_` prefix | (expected) removing `.filter(role -> !role.isBlank())` |
| ADR-0003 (URL rules) | `OperatorSecurityTest#operatorEndpointWithoutTokenReturns401` | Operator endpoint without a token is unauthorized (401) | (expected) `permitAll()` in the operator chain |
| ADR-0003 (role check) | `OperatorSecurityTest#operatorEndpointWithoutOperatorRoleReturns403` | Operator endpoint without the operator role is forbidden (403) | (expected) `authenticated()` instead of `hasRole("operator")` |
| ADR-0003 | `OperatorSecurityTest#operatorEndpointWithOperatorRoleReturns200AndSubjectAndRoles` | whoami with the operator role returns the subject and sorted roles (200) | (expected) removing `.sorted()` in `OperatorWhoAmIController` |
| ADR-0003 (probes) | `OperatorSecurityTest#actuatorHealthIsPublic` | Health endpoint is public for probes and reports UP | (expected) removing the `permitAll()` for `/actuator/health` |
| ADR-0003 (deny by default) | `OperatorSecurityTest#unmatchedPathIsDeniedWithoutToken` | Any other path is denied without a token (403) | (expected) `anyRequest().permitAll()` in the fallback chain |
| ADR-0003 (deny by default) | `OperatorSecurityTest#unmatchedPathIsDeniedEvenWithOperatorRole` | Any other path is denied even with the operator role (403) | (expected) `anyRequest().authenticated()` in the fallback chain |
| ADR-0003 (issuer, audience) | `OperatorSecurityTest#operatorJwtValidatorEnforcesIssuerAndAudience` | Token validator rejects a wrong issuer, a wrong audience and a missing audience | (expected) dropping the audience validator from `DelegatingOAuth2TokenValidator` |
| ADR-0003 (wiring) | `OperatorSecurityIT#validPlatformTokenReturns200` | Valid platform operator token is accepted (200) | (expected) removing `setJwtGrantedAuthoritiesConverter(...)`: 403 here, MockMvc tests stay green |
| ADR-0003 (signature) | `OperatorSecurityIT#masterRealmTokenReturns401` | Master token is rejected at signature verification: no matching key (401) | (expected) pointing `jwk-set-uri` at master's JWKS (rejection reason changes) |
| ADR-0003 (signature) | `OperatorSecurityIT#tenantRealmTokenReturns401` | Tenant token is rejected at signature verification, even with operator role and audience (401) | (expected) pointing `jwk-set-uri` at the tenant realm's JWKS |
| ADR-0003 (audience) | `OperatorSecurityIT#platformTokenWithoutAudienceReturns401` | Platform token without the operator-api audience is rejected by the audience check (401) | (expected) dropping the audience validator |
| ADR-0003 (role check) | `OperatorSecurityIT#platformTokenWithAudienceButWithoutOperatorRoleReturns403` | Platform token with audience but without the operator role is forbidden (403) | (expected) `authenticated()` instead of `hasRole("operator")` |
| RFC 9457 validation | `ApiExceptionHandlerTest#validationErrorReturns400WithFieldErrors` | Validation failure returns 400 ProblemDetail with sorted field errors | (expected) removing `handleMethodArgumentNotValid` override |
| RFC 9457 (404) | `ApiExceptionHandlerTest#tenantNotFoundReturns404ProblemDetail` | Missing tenant returns 404 ProblemDetail with tenant-not-found type | (expected) removing `handleTenantNotFound` |
| RFC 9457 (409) | `ApiExceptionHandlerTest#tenantAlreadyExistsReturns409ProblemDetail` | Duplicate tenant returns 409 ProblemDetail with tenant-already-exists type | (expected) removing `handleTenantAlreadyExists` |
| I11 (502) | `ApiExceptionHandlerTest#keycloakAdminExceptionReturns502WithoutLeakingEngineTerms` | Keycloak admin error returns 502 ProblemDetail with correlationId and hides engine terms (I11) | (expected) passing `ex.getMessage()` as detail in `handleIdentityBackendError` |
| I11 (502) | `ApiExceptionHandlerTest#keycloakTokenExceptionReturns502WithoutLeakingEngineTerms` | Keycloak token error returns 502 ProblemDetail with correlationId and hides engine terms (I11) | (expected) removing `extends IdentityBackendException` from `KeycloakTokenException` |
| RFC 9457 security (401) | `ApiExceptionHandlerTest#security401ReturnsProblemDetailAndPreservesWwwAuthenticate` | Security filter 401 returns ProblemDetail and preserves WWW-Authenticate header | (expected) removing `bearerAuthenticationEntryPoint` from the operator chain |
| RFC 9457 security (403) | `ApiExceptionHandlerTest#security403ReturnsProblemDetail` | Security filter 403 returns ProblemDetail on operator and fallback chains | (expected) removing `accessDeniedHandler` from the chains |
| RFC 9457 MVC (405) | `ApiExceptionHandlerTest#methodNotAllowedReturns405ProblemDetail` | Unsupported HTTP method returns 405 ProblemDetail via Spring MVC handler | (expected) removing `extends ResponseEntityExceptionHandler` |
| RFC 9457 security (403) | `ApiExceptionHandlerTest#accessDeniedInsideControllerReturns403Not500` | AccessDeniedException thrown inside MVC is rethrown to Spring Security as 403 ProblemDetail | (expected) removing the security exception rethrow in `handleUnexpected` (returns 500) |
| Smoke | `KeycloakContainerIT#masterRealmPublishesDiscoveryDocument` | Master realm publishes an OIDC discovery document with the expected issuer | n/a: smoke test for the test container |
| Smoke | `IdentityProviderApplicationTest#contextLoads` | Default (facade) profile starts with the test configuration | n/a: smoke test |
| Plan §3.4 (slug) | `TenantDomainTest#acceptsValidTenantIds` | Accepts valid lowercase alphanumeric slugs | (expected) tightening the regex to reject hyphens |
| Plan §3.4 (slug) | `TenantDomainTest#rejectsInvalidTenantIds` | Rejects invalid tenant slugs | (expected) removing the regex check in `TenantId` |
| Plan §3.4 (reserved) | `TenantDomainTest#rejectsReservedTenantIds` | Rejects reserved platform names (plan §3.4) | (expected) removing `RESERVED_NAMES` check in `TenantId` |
| ADR-0005 (status) | `TenantDomainTest#mapsStatusAndFailsClosed` | Maps ADR-0005 enabled/state combinations and fails closed to PROVISIONING | (expected) returning `ACTIVE` when `enabled=true` and `state=PROVISIONING` |
| I10 | `TenantDomainTest#toStringHidesManagementSecret` | ManagementCredential and OnboardingResult toString() never expose the secret (I10) | (expected) removing `toString()` override in `ManagementCredential` |
| ADR-0005 (happy path) | `TenantOnboardingServiceTest#onboardsNewTenantInOrder` | Onboards a new tenant through createProvisioning -> configure -> markReady and returns ACTIVE | (expected) skipping `markReady` in `TenantOnboardingService` |
| ADR-0005 (409 active) | `TenantOnboardingServiceTest#rejectsAlreadyActiveTenant` | Rejects onboarding for an already ACTIVE tenant with 409 and changes nothing | (expected) resuming `ACTIVE` tenants instead of throwing `TenantAlreadyExistsException` |
| ADR-0005 (409 suspended) | `TenantOnboardingServiceTest#rejectsSuspendedTenant` | Rejects onboarding for a SUSPENDED tenant with 409 and leaves it SUSPENDED | (expected) checking `status == ACTIVE` instead of `status != PROVISIONING` |
| ADR-0005 (resume) | `TenantOnboardingServiceTest#resumesAfterConfigureFailureWithNewSecret` | Resumes a PROVISIONING tenant after configure fails and rotates to a new secret | (expected) throwing `TenantAlreadyExistsException` when `existing.isPresent()` |
| ADR-0005 (resume) | `TenantOnboardingServiceTest#resumesAfterMarkReadyFailureWithNewSecret` | Resumes a PROVISIONING tenant after markReady fails and rotates to a new secret | (expected) calling `createProvisioning` again on resume |
| Input guard | `TenantOnboardingServiceTest#rejectsBlankDisplayNameWithoutCallingStore` | Rejects null or blank displayName before touching the store | (expected) removing the `displayName` blank check in `TenantOnboardingService#onboard` |
| Input guard | `TenantOnboardingServiceTest#rejectsBlankOrSlashOnlyBaseUrl` | Rejects null, blank or slash-only issuer base URL | (expected) checking for blank before stripping trailing slashes |
| ADR-0004 (issuer) | `TenantOnboardingServiceTest#stripsTrailingSlashesFromIssuerBaseUrl` | Strips trailing slashes from issuer base URL so issuer has no `//` | (expected) removing `stripTrailingSlashes` in `TenantOnboardingService` |
| Keycloak behaviour | `KeycloakAdminApiIT#realmPutAttributesReplacesCustomAttributes` | `PUT /admin/realms/{realm}` replaces unspecified custom attributes (requires read-modify-write) | n/a: characterization test |
| ADR-0004, ADR-0005 | `KeycloakTenantStoreIT#onboardsTenantWithPoliciesAudienceAndWorkingManagementToken` | Onboards a tenant in Keycloak with policies, preserved attributes, issuer and audience token claims | (expected) omitting `ensureAudienceMapper` in `KeycloakTenantStore#configure` |
| ADR-0005 (gate, resume) | `KeycloakTenantStoreIT#resumesAfterMidOnboardingFailureAndRotatesSecret` | `PROVISIONING` round trip and disabled realm return 403 (`Realm not enabled`); retry activates, preserves `displayName`/`createdAt`, and old secret gets 401 `unauthorized_client` | (expected) creating the realm with `enabled=true` in `createProvisioning` |
| ADR-0004 (marker) | `KeycloakTenantStoreIT#findReturnsEmptyForRealmWithoutTenantMarker` | `find()` ignores realms that lack the `identity-provider.tenant` marker | (expected) removing the `ATTR_TENANT` filter in `KeycloakTenantStore#find` |
| ADR-0005 (409) | `KeycloakTenantStoreIT#rejectsOnboardingForAlreadyReadyTenantWithoutChangingCredential` | Rejects onboarding for a `READY` tenant with 409 without rotating its credential | (expected) calling `configure` before checking existing tenant status |
| ADR-0004 (list) | `KeycloakTenantStoreIT#findAllListsManagedTenantsAndExcludesUnmarkedRealms` | `findAll()` lists managed tenants and excludes realms without `identity-provider.tenant=true` | (expected) removing the `ATTR_TENANT` filter in `KeycloakTenantStore#findAll` |
| Plan §5.1 (onboard) | `OperatorTenantControllerTest#onboardsTenantAndReturns201WithLocationAndBody` | `POST /v1/operator/tenants` returns 201 with `Location`, issuer, and management credential | (expected) returning `200 OK` instead of `201 Created` in `OperatorTenantController` |
| Plan §3.4 (400) | `OperatorTenantControllerTest#rejectsInvalidSlugAndReservedNameWith400` | Rejects invalid slugs and reserved platform names with 400 `ProblemDetail` | (expected) removing `handleInvalidTenantId` from `ApiExceptionHandler` |
| Validation (400) | `OperatorTenantControllerTest#rejectsBlankRequestFieldsWith400` | Rejects blank `tenantId` and `displayName` with 400 `ProblemDetail` field errors | (expected) removing `@Valid` on `OperatorTenantController#onboard` |
| I10 | `OperatorTenantControllerTest#returns409WhenTenantAlreadyExistsAndNeverRepeatsOrLogsSecret` | Returns management secret once on 201; later 409 and application logs never contain it (I10) | (expected) logging `credential.clientSecret()` in `OperatorTenantController#onboard` |
| I11 | `OperatorTenantControllerTest#successResponseContainsNoKeycloakOrRealmOutsideIssuer` | 201 response never contains `realm` or `keycloak` outside the OIDC `issuer` URL (I11) | (expected) renaming `tenantId` field to `realmName` in `OnboardTenantResponse` |
| I11 (502) | `OperatorTenantControllerTest#returns502WithCorrelationIdAndHidesBackendDetails` | Backend failure during onboarding returns 502 with `correlationId` and hides engine details (I11) | (expected) passing `ex.getMessage()` into 502 `ProblemDetail` |
| ADR-0003 (security) | `OperatorTenantControllerTest#requiresAuthenticationAndOperatorRole` | `POST /v1/operator/tenants` requires authentication (401) and `operator` role (403) | (expected) opening `/v1/operator/tenants` with `permitAll()` |
| Plan §5.1, I10, I11 | `OperatorTenantControllerTest#getsTenantByIdWithoutManagementSecret` | `GET /v1/operator/tenants/{id}` returns tenant metadata without management secret or engine terms | (expected) including `managementClient` in `TenantResponse` |
| Plan §5.1 (404) | `OperatorTenantControllerTest#getMissingTenantReturns404` | `GET /v1/operator/tenants/{id}` returns 404 `ProblemDetail` when tenant does not exist | (expected) returning `200` with `null` instead of throwing `TenantNotFoundException` |
| Plan §3.4 (400) | `OperatorTenantControllerTest#getInvalidTenantIdReturns400` | `GET /v1/operator/tenants/{id}` rejects invalid or reserved tenant IDs with 400 `ProblemDetail` | (expected) passing raw `String` to `TenantStore` without `new TenantId(...)` |
| Plan §5.1, I10 | `OperatorTenantControllerTest#listsTenantsSortedByIdWithoutSecrets` | `GET /v1/operator/tenants` returns empty list initially, then tenants sorted by `tenantId` without secrets | (expected) removing `.sorted(...)` in `TenantQueryService#list` |
| ADR-0003 (security) | `OperatorTenantControllerTest#getAndListRequireAuthenticationAndOperatorRole` | `GET` list and inspect endpoints require authentication (401) and `operator` role (403) | (expected) permitting `GET /v1/operator/tenants/**` without `ROLE_operator` |
| ADR-0005 (lifecycle) | `TenantLifecycleServiceTest#suspendsAndActivatesReadyTenant` | Suspends an `ACTIVE` tenant and reactivates a `SUSPENDED` tenant | (expected) passing `true` instead of `false` in `suspend` |
| ADR-0005 (idempotency) | `TenantLifecycleServiceTest#suspendAndActivateAreIdempotent` | Suspend on `SUSPENDED` and activate on `ACTIVE` are idempotent no-ops | (expected) calling `store.setEnabled` unconditionally |
| ADR-0005 (gate) | `TenantLifecycleServiceTest#refusesProvisioningTenant` | Refuses suspend and activate for a `PROVISIONING` tenant with 409 without touching enabled | (expected) removing the `PROVISIONING` check in `TenantLifecycleService` |
| Plan §5.1 (404) | `TenantLifecycleServiceTest#rejectsMissingTenant` | Rejects suspend and activate for a missing tenant with 404 | (expected) creating the tenant instead of throwing `TenantNotFoundException` |
| I9 | `KeycloakTenantStoreIT#suspendRefusesManagementAndEndUserAuthAndActivateRestoresBoth` | Suspended tenant refuses management tokens (403) and end-user device auth (400); activate restores both | (expected) not setting `enabled=false` in `KeycloakAdminApi#updateRealmEnabled` |
| ADR-0005 (gate) | `KeycloakTenantStoreIT#suspendAndActivateRejectProvisioningRealm` | Suspend and activate return 409 for a `PROVISIONING` realm and leave it disabled | (expected) allowing `activate` to enable a `PROVISIONING` realm |
| Plan §5.1, I10 | `OperatorTenantControllerTest#suspendsAndActivatesTenant` | `POST .../suspend` and `.../activate` toggle tenant status and return 200 without secret | (expected) swapping suspend/activate mappings in `OperatorTenantController` |
| ADR-0005 (409) | `OperatorTenantControllerTest#suspendAndActivateReturn409ForProvisioningTenant` | `POST .../suspend` and `.../activate` return 409 `ProblemDetail` (`tenant-not-ready`) for `PROVISIONING` | (expected) removing `handleTenantNotReady` in `ApiExceptionHandler` |
| Plan §5.1 (404, 400) | `OperatorTenantControllerTest#suspendAndActivateReturn404And400` | `POST .../suspend` and `.../activate` return 404 for missing tenant and 400 for invalid ID | (expected) omitting `new TenantId(...)` on the path variable |
| ADR-0003 (security) | `OperatorTenantControllerTest#suspendAndActivateRequireAuthenticationAndOperatorRole` | `POST .../suspend` and `.../activate` require authentication (401) and `operator` role (403) | (expected) permitting `/v1/operator/tenants/**` without `ROLE_operator` |
| Plan §5.1 (rotate) | `TenantLifecycleServiceTest#rotatesCredentialsForActiveAndSuspendedTenants` | Rotates management credentials for `ACTIVE` and `SUSPENDED` tenants | (expected) refusing rotation when `status == SUSPENDED` |
| ADR-0005 (rotate) | `TenantLifecycleServiceTest#refusesRotationForProvisioningAndMissingTenants` | Refuses credential rotation for `PROVISIONING` (409) and missing (404) tenants | (expected) removing the `PROVISIONING` check in `rotateCredentials` |
| Plan §5.1, I10 | `KeycloakTenantStoreIT#rotateCredentialsIssuesWorkingSecretAndInvalidatesOldSecret` | Rotates management credentials in Keycloak: new secret works with `aud`, old secret gets 401 `unauthorized_client` | (expected) returning a new secret without calling `ensureServiceAccountClient` |
| Plan §5.1, I10, I11 | `OperatorTenantControllerTest#rotatesCredentialsLogsOperatorSubjectAndHidesSecret` | `POST .../credentials/rotate` returns new secret, logs operator subject, and hides secrets and engine terms | (expected) logging `credential.clientSecret()` in `rotateCredentials` |
| Plan §5.1 (409, 404, 400) | `OperatorTenantControllerTest#rotateReturns409And404And400` | `POST .../credentials/rotate` returns 409 for `PROVISIONING`, 404 for missing, and 400 for invalid ID | (expected) omitting `new TenantId(...)` on the path variable |
| ADR-0003 (security) | `OperatorTenantControllerTest#rotateRequiresAuthenticationAndOperatorRole` | `POST .../credentials/rotate` requires authentication (401) and `operator` role (403) | (expected) permitting `/v1/operator/tenants/**` without `ROLE_operator` |
| ADR-0004 (resilience) | `KeycloakTenantStoreIT#findAllSkipsMalformedTenantRealm` | `findAll()` skips a malformed tenant realm with a warning instead of failing healthy tenants | (expected) removing the `try/catch` in `KeycloakTenantStore#toTenantOrSkip` |
| I11 (schemas) | `OpenApiSnapshotTest#operatorApiSpecMatchesSnapshotAndEnforcesI11` | Generated Operator API OpenAPI spec matches `docs/api/operator-api.yaml` and contains no `realm` or `keycloak` terms | (expected) renaming `tenantId` to `realmId` in a DTO or drifting from snapshot |
| I11 (schemas) | `OpenApiSnapshotTest#tenantApiSpecMatchesSnapshotAndEnforcesI11` | Generated Tenant API OpenAPI spec matches `docs/api/tenant-api.yaml` and contains no `realm` or `keycloak` terms | (expected) adding a `realm` field to `TenantConfigurationResponse` or drifting from snapshot |
| OpenAPI isolation | `OpenApiSnapshotTest#groupCustomizersDoNotShareMutableState` | Requesting tenant spec before operator spec does not corrupt operator title or security scheme | (expected) mutating shared `Info`/`Components` on the global `OpenAPI` bean |
| OpenAPI off by default | `OpenApiDisabledByDefaultTest#apiDocsEndpointsReturn404ByDefault` | `GET /v3/api-docs` and group YAML endpoints return 404 with default configuration | (expected) setting `springdoc.api-docs.enabled: true` in `application.yaml` |
| ADR-0006, I5 (binding) | `AuthenticatedTenantArgumentResolverTest#resolvesMatchingAuthenticatedTenant` | Injects the authenticated `Tenant` when it matches the `{tenantId}` path variable | (expected) returning `null` in `AuthenticatedTenantArgumentResolver` |
| ADR-0006, I5 (binding) | `AuthenticatedTenantArgumentResolverTest#rejectsMismatchedPathTenant` | Fails loudly with `AccessDeniedException` when authenticated tenant does not match `{tenantId}` | (expected) removing the `pathTenantId.equals(...)` check in `AuthenticatedTenantArgumentResolver` |
| ADR-0006, I5 (binding) | `AuthenticatedTenantArgumentResolverTest#rejectsMissingTenantAuthentication` | Rejects requests without a `TenantAuthentication` | (expected) skipping the `instanceof TenantAuthentication` check |
| Keycloak behaviour | `KeycloakTenantStoreIT#managementTokenClaimsAndDisabledRealmJwksBehaviour` | `client_credentials` tokens carry `typ=Bearer` & `azp`; disabled realms still serve JWKS | n/a: characterization test |
| ADR-0006 (validator) | `TenantSecurityTest#tenantJwtValidatorEnforcesAllRequiredClaims` | Tenant JWT validator enforces `iss`, `aud`, `azp=tenant-management`, and `typ=Bearer` | (expected) removing `withTyp` or `withAzp` from `tenantJwtValidator` |
| ADR-0006 (pre-filter) | `TenantSecurityTest#rejectsInvalidOrReservedTenantPathWithoutStoreLookup` | Invalid or reserved tenant path segments return 401 before any `TenantStore` lookup | (expected) skipping `TenantId` parsing in `extractTenantId` |
| ADR-0006 (pre-filter) | `TenantSecurityTest#preFilterRejectsGarbageAndWrongIssuerBeforeStoreLookup` | Non-JWT tokens and wrong unverified `iss` return 401 with zero `TenantStore` calls | (expected) removing `parseUnverifiedIssuer` check in `authenticateTenant` |
| ADR-0006 (lookup, I9) | `TenantSecurityTest#singleLookupHandlesActiveSuspendedAndProvisioning` | Makes one `TenantStore.find` per request: `ACTIVE` → `tenant_management`, `SUSPENDED` → `tenant_suspended`, `PROVISIONING` → 401 | (expected) calling `tenantStore.find` twice or allowing `PROVISIONING` |
| Plan §5.2, ADR-0006 | `TenantSecurityIT#validTenantTokenReturns200` | Valid `tenant-a` management token accesses `/v1/tenants/tenant-a/configuration` (200) | (expected) removing `tenantSecurityFilterChain` |
| I5 | `TenantSecurityIT#crossTenantTokenReturns401` | Cross-tenant token (`tenant-b`) is rejected on `tenant-a` with 401 (I5) | (expected) resolving `JwtDecoder` from unverified `iss` without matching path `{tenantId}` |
| ADR-0006 (401) | `TenantSecurityIT#unknownProvisioningAndReservedTenantPathsReturn401` | Unknown, `PROVISIONING`, and reserved platform tenant paths all return 401 | (expected) returning `404` for unknown tenants or allowing `PROVISIONING` |
| ADR-0006 (plane/client) | `TenantSecurityIT#nonManagementTokensReturn401` | Operator, `master`, wrong-audience, and wrong-`azp` tokens are rejected with 401 | (expected) removing `withAudience` or `withAzp` from `tenantJwtValidator` |
| I9 (Tenant API) | `TenantSecurityIT#suspendedTenantRefusesStillValidTokenImmediatelyAndActivateRestoresAccess` | Suspended tenant refuses a still-valid management token immediately with 403 `tenant-suspended`; activate restores 200 | (expected) granting `ROLE_tenant_management` without checking `tenant.status() == ACTIVE` |
| Plan §4.4 (clientId) | `TenantClientDomainTest#acceptsValidClientIds` | Accepts valid lowercase client ID slugs | (expected) tightening regex to reject hyphens |
| Plan §4.4 (clientId) | `TenantClientDomainTest#rejectsInvalidClientIds` | Rejects invalid client IDs with `InvalidClientIdException` | (expected) removing regex check in `ClientId` |
| Plan §4.4 (redirectUri) | `TenantClientDomainTest#acceptsValidRedirectUris` | Accepts absolute HTTPS redirect URIs and `localhost`/`127.0.0.1` HTTP URIs | (expected) rejecting `http://localhost` in `RedirectUri` |
| Plan §4.4 (redirectUri) | `TenantClientDomainTest#rejectsInvalidRedirectUris` | Rejects non-HTTPS, relative, fragment, and wildcard redirect URIs | (expected) allowing `http://` for non-localhost hosts |
| I10 | `TenantClientDomainTest#toStringHidesClientSecret` | `ClientSecret` and `CreatedTenantClient` `toString()` never expose the secret | (expected) removing `toString()` override in `ClientSecret` |
| Plan §5.2 (clients) | `TenantClientServiceTest#fullCrudAndSorting` | Creates, lists (sorted), updates, rotates, and deletes managed clients | (expected) removing `.sorted(...)` in `TenantClientService#list` |
| I7 | `TenantClientServiceTest#protectsTenantManagementClientOnEveryOperation` | Protects `tenant-management` against read, create, update, rotate, delete, and list | (expected) removing `guardNotProtected` in `TenantClientService` |
| Plan §4.4, §5.2 | `TenantClientServiceTest#enforcesRedirectUriRulesAndPublicClientRotation` | Enforces `redirectUri` rules per client type and rejects secret rotation for `PUBLIC_PKCE` | (expected) allowing secret rotation on `PUBLIC_PKCE` |
| Input guard | `TenantClientServiceTest#rejectsBlankDisplayNameWithInvalidClientException` | Rejects blank `displayName` with `InvalidClientException` | (expected) throwing generic `IllegalArgumentException` instead of `InvalidClientException` |
| Plan §5.2, I10 | `KeycloakTenantClientStoreIT#m2mClientLifecyclePreservesSecretOnUpdateAndRotatesCleanly` | `SERVICE_M2M` CRUD: update preserves secret, rotate invalidates old secret (`401 unauthorized_client`) | (expected) sending `secret=""` on `update` in `KeycloakTenantClientStore` |
| I7, I11 | `KeycloakTenantClientStoreIT#hidesBuiltInsAndProtectsTenantManagementClient` | Hides `tenant-management` and Keycloak built-ins (`realm-management`, `admin-cli`, `account`) and refuses all writes/reads to `tenant-management` | (expected) removing `ATTR_MANAGED` filter in `KeycloakTenantClientStore` |
| I8 | `KeycloakTenantClientStoreIT#allClientTypesEnforceI8AndPublicPkceEnforcesS256` | All 3 client types forbid password grant (`unauthorized_client`) and implicit flow; `PUBLIC_PKCE` enforces `S256` | (expected) setting `directAccessGrantsEnabled=true` in `KeycloakTenantClientStore#buildPayload` |
| Plan §5.2 (409) | `KeycloakTenantClientStoreIT#builtInClientIdCollisionReturns409Not502` | Creating a client colliding with a Keycloak built-in ID maps 409 to `ClientAlreadyExistsException` instead of 502 | (expected) letting `POST /clients` 409 fall through to `KeycloakAdminException` |
| Plan §5.2, I10, I11 | `TenantClientControllerTest#fullCrudWithNoStoreAndSecretProtection` | Full `/clients` CRUD with `Cache-Control: no-store`, one-time secrets never logged, and no engine terms | (expected) logging `created.clientSecret()` in `TenantClientController#create` |
| Plan §5.2 (PKCE) | `TenantClientControllerTest#publicPkceHasNoSecretAndRefusesRotation` | `PUBLIC_PKCE` omits `clientSecret` and returns 409 `public-client-secret` on rotate | (expected) removing `handlePublicClientSecret` in `ApiExceptionHandler` |
| I7 (HTTP 403) | `TenantClientControllerTest#refusesEveryOperationOnTenantManagementWith403` | Every operation on `tenant-management` returns 403 `protected-client` | (expected) removing `handleProtectedClient` in `ApiExceptionHandler` |
| Plan §4.4, §5.2 (errors) | `TenantClientControllerTest#maps400And404And409ProblemDetails` | Maps invalid redirect URI/client ID and missing `enabled` on PUT to 400 (leaving client enabled), missing client to 404, and duplicate client to 409 | (expected) using primitive `boolean enabled` in `UpdateClientRequest` |
| ADR-0006, I5 | `TenantClientControllerTest#enforcesAuthenticationAndTenantPathBinding` | `/v1/tenants/{id}/clients` requires auth (401) and rejects mismatched tenant path (403) | (expected) removing `@AuthenticatedTenant` from `TenantClientController#list` |
| Architecture (package review) | `ArchitectureTest#topLevelPackagesAreFreeOfCycles` | Top-level packages are free of dependency cycles | (expected) importing `api.ProblemTypes` into a `tenant` class |
| Architecture (package review) | `ArchitectureTest#domainPackagesDoNotDependOnOuterPackages` | Domain packages (tenant, client, user) do not depend on web, security, adapter, or bootstrap packages | (expected) moving an exception base class back into `api` |
| Architecture (package review) | `ArchitectureTest#sharedPackageDependsOnNoOtherApplicationPackage` | The shared package depends on no other application package | (expected) importing `api.ProblemTypes` into a `shared` base class |
| Plan §4.4 (username) | `TenantUserServiceTest#acceptsValidUsernames` | Accepts valid lowercase usernames | (expected) tightening regex to reject dots |
| Plan §4.4 (username) | `TenantUserServiceTest#rejectsInvalidUsernames` | Rejects invalid usernames, including the reserved `service-account-` prefix, with `InvalidUserException` | (expected) removing regex check in `Username` |
| Plan §5.2 (users) | `TenantUserServiceTest#fullUserCrudAndSorting` | Creates, lists (sorted), updates, resets temporary password, and deletes users | (expected) removing `.sorted(...)` in `TenantUserService#list` |
| Plan §4.4 (password) | `TenantUserServiceTest#rejectsBlankTemporaryPassword` | Rejects blank temporary passwords on create and reset before calling the store | (expected) removing `requireNonBlank` in `TenantUserService#setTemporaryPassword` |
| Plan §5.2 (409, 404) | `TenantUserServiceTest#rejectsDuplicateAndMissingUsers` | Rejects duplicate usernames (409) and missing users (404) | (expected) returning `null` instead of throwing `UserNotFoundException` |
| Plan §4.4, §5.2 | `KeycloakTenantUserStoreIT#fullUserLifecycleAndTemporaryPasswordEnforcement` | User CRUD, search, service-account exclusion, and `UPDATE_PASSWORD` on create, after a profile update, and on reset in real Keycloak | (expected) passing `temporary=false` in `KeycloakAdminApi#resetUserPassword` |
| Plan §5.2 (409) | `KeycloakTenantUserStoreIT#duplicateUserMaps409ToUserAlreadyExists` | Duplicate username or email maps Keycloak 409 to `UserAlreadyExistsException` | (expected) letting `POST /users` 409 fall through to `KeycloakAdminException` |
| Plan §5.2 (404) | `KeycloakTenantUserStoreIT#missingUserThrowsUserNotFound` | Getting or updating a missing user throws `UserNotFoundException` | (expected) letting 404 fall through to `KeycloakAdminException` |
| I7 (users) | `KeycloakTenantUserStoreIT#serviceAccountUsersAreInvisibleToEveryOperation` | The `tenant-management` service-account user is not found by get, update, password reset or delete, and is absent from search; it stays enabled | (expected) removing the `isServiceAccount()` filter in `KeycloakTenantUserStore#find` |
| I10 | `KeycloakAdminApiPayloadTest#credentialPayloadToStringHidesPassword` | `CredentialPayload.toString()` never contains the temporary password | (expected) removing the `toString()` override in `KeycloakAdminApi.CredentialPayload` |
| ADR-0007 (update) | `KeycloakTenantUserStoreIT#updateWithNullProfileFieldsKeepsCurrentValues` | An update with `null` email and names keeps their current values in real Keycloak | (expected) sending empty strings for omitted fields in `KeycloakAdminApi#updateUser` |
| I5 (users) | `KeycloakTenantUserStoreIT#userIdsAndUsernamesAreIsolatedPerTenant` | A user ID from another tenant is not found by get, update, password reset or delete; the same username and email are free in another tenant | (expected) resolving users across realms in `KeycloakTenantUserStore#find` |
| Plan §5.2, §4.4, I10, I11 | `TenantUserControllerTest#fullCrudWithoutLeakingPasswordsOrEngineTerms` | Full `/users` CRUD and temporary password with `Cache-Control: no-store`; passwords never returned or logged, emails never logged, no engine terms | (expected) logging `request.temporaryPassword()` in `TenantUserController#setTemporaryPassword` |
| Plan §5.2 (errors), ADR-0007 | `TenantUserControllerTest#maps400And404And409ProblemDetails` | Invalid or reserved username, malformed email and missing temporary password are 400; missing user is 404; duplicate user is 409 | (expected) removing `@Email` from `CreateUserRequest` |
| ADR-0007 (update) | `TenantUserControllerTest#rejectsIncompleteUpdatesWithoutSideEffects` | `PUT` without `enabled` and a blank temporary password are 400 and leave the user unchanged | (expected) using primitive `boolean enabled` in `UpdateUserRequest` |
| I5 (users, HTTP) | `TenantUserControllerTest#userIdFromAnotherTenantIsNotFound` | Another tenant's user ID is 404 on get, update, password and delete, and that user is untouched | (expected) looking users up without the path tenant in `TenantUserService` |
| ADR-0006, I5 | `TenantUserControllerTest#enforcesAuthenticationAndTenantPathBinding` | `/v1/tenants/{id}/users` requires auth (401) and rejects mismatched tenant path (403) | (expected) removing `@AuthenticatedTenant` from `TenantUserController#list` |

## Not yet covered

| Invariant | Planned in |
|---|---|
| I1, I2, I3 (no public route to Keycloak admin, `master`/`platform`, Operator API) | Phase 5 (Kubernetes, Ingress allowlist) |
| I6 (tenant A's token rejected by tenant B's resource server) | Phase 4 |
| I7 (preventing admin role grants via Tenant Roles API; management client protection covered) | Phase 3, roles issue |
