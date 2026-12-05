package io.tech.siose.identityprovider.tenant;

final class IssuerUrl {

    private final String baseUrl;

    private IssuerUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    static IssuerUrl of(String issuerBaseUrl) {
        String normalized = issuerBaseUrl == null ? null : stripTrailingSlashes(issuerBaseUrl);
        if (normalized == null || normalized.isBlank()) {
            throw new IllegalArgumentException("issuerBaseUrl must not be blank");
        }
        return new IssuerUrl(normalized);
    }

    String forTenant(TenantId id) {
        return baseUrl + "/realms/" + id.value();
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }
}
