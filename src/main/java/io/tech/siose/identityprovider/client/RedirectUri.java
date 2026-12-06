package io.tech.siose.identityprovider.client;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * Validated OIDC redirect URI enforcing plan §4.4: absolute {@code https://} URLs (or
 * {@code http://localhost} / {@code http://127.0.0.1} for local development), with no fragments
 * and no wildcards.
 */
public record RedirectUri(String value) {

    public RedirectUri {
        if (value == null || value.isBlank()) {
            throw new InvalidRedirectUriException("redirectUri must not be blank");
        }
        if (value.contains("*")) {
            throw new InvalidRedirectUriException("redirectUri must not contain wildcards: " + value);
        }
        URI parsed;
        try {
            parsed = new URI(value);
        } catch (URISyntaxException ex) {
            throw new InvalidRedirectUriException("Invalid redirectUri: " + value, ex);
        }
        if (!parsed.isAbsolute() || parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new InvalidRedirectUriException("redirectUri must be an absolute URL with a host: " + value);
        }
        if (parsed.getFragment() != null) {
            throw new InvalidRedirectUriException("redirectUri must not contain a fragment: " + value);
        }
        String scheme = parsed.getScheme();
        String host = parsed.getHost();
        boolean validHttps = "https".equalsIgnoreCase(scheme);
        boolean validLocalHttp =
                "http".equalsIgnoreCase(scheme) && ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host));
        if (!validHttps && !validLocalHttp) {
            throw new InvalidRedirectUriException(
                    "redirectUri must use https (http is allowed only for localhost/127.0.0.1): " + value);
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
