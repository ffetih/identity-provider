package io.tech.siose.identityprovider.audit;

/** Result of an audited action, derived from the HTTP status the caller received. */
public enum AuditOutcome {
    SUCCESS("success"),
    DENIED("denied"),
    FAILURE("failure");

    private final String value;

    AuditOutcome(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /** 2xx/3xx is a success, 401/403 a denial, anything else a failure. */
    public static AuditOutcome fromStatus(int httpStatus) {
        if (httpStatus < 400) {
            return SUCCESS;
        }
        if (httpStatus == 401 || httpStatus == 403) {
            return DENIED;
        }
        return FAILURE;
    }
}
