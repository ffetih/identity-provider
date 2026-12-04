package io.tech.siose.identityprovider.tenant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public enum TenantStatus {
    PROVISIONING,
    ACTIVE,
    SUSPENDED;

    public static final String STATE_PROVISIONING = "PROVISIONING";
    public static final String STATE_READY = "READY";

    private static final Logger log = LoggerFactory.getLogger(TenantStatus.class);

    // ADR-0005 status table: fail closed to PROVISIONING on any unexpected or missing state.
    public static TenantStatus from(boolean enabled, String state) {
        if (!enabled && STATE_PROVISIONING.equals(state)) {
            return PROVISIONING;
        }
        if (enabled && STATE_READY.equals(state)) {
            return ACTIVE;
        }
        if (!enabled && STATE_READY.equals(state)) {
            return SUSPENDED;
        }
        log.warn("Unexpected tenant state (enabled={}, state={}); treating as PROVISIONING", enabled, state);
        return PROVISIONING;
    }
}
