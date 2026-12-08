# syntax=docker/dockerfile:1
# Keycloak image with the identity-provider login theme baked in (ADR-0010, ADR-0012).
# Build from the repository root: docker build -f docker/keycloak/Dockerfile .
# The build stage runs `kc.sh build` so the cluster can start with `start --optimized`.

ARG KEYCLOAK_VERSION=26.8.2

FROM quay.io/keycloak/keycloak:${KEYCLOAK_VERSION} AS build
ENV KC_DB=postgres
ENV KC_HEALTH_ENABLED=true
ENV KC_METRICS_ENABLED=true
# Traces (ADR-0019 §4): a build-time option. Where spans go and how many are kept are runtime
# options (KC_TRACING_ENDPOINT, KC_TRACING_SAMPLER_*), set by the deployment.
ENV KC_TRACING_ENABLED=true
COPY themes/identity-provider/ /opt/keycloak/themes/identity-provider/
RUN /opt/keycloak/bin/kc.sh build

FROM quay.io/keycloak/keycloak:${KEYCLOAK_VERSION}
COPY --from=build /opt/keycloak/ /opt/keycloak/
ENTRYPOINT ["/opt/keycloak/bin/kc.sh"]
