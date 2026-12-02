package io.tech.siose.identityprovider.keycloak;

import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

public class MasterTokenClient {

    private final RestClient restClient;

    public MasterTokenClient(RestClient restClient) {
        this.restClient = Objects.requireNonNull(restClient, "restClient must not be null");
    }

    TokenResponse passwordToken(String username, String password) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "password");
        form.add("client_id", "admin-cli");
        form.add("username", username);
        form.add("password", password);

        return getTokenResponse(form);
    }

    TokenResponse clientCredentialsToken(String clientId, String clientSecret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        return requestToken(form);
    }

    private TokenResponse requestToken(MultiValueMap<String, String> form) {
        return getTokenResponse(form);
    }

    @NonNull
    private TokenResponse getTokenResponse(MultiValueMap<String, String> form) {
        TokenResponse response = restClient.post()
            .uri("/realms/master/protocol/openid-connect/token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
            .onStatus(HttpStatusCode::isError, (req, res) -> {
                String body = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
                throw new KeycloakTokenException(
                    "Master token request failed (HTTP " + res.getStatusCode().value() + "): " + body
                );
            })
            .body(TokenResponse.class);

        if (response == null || response.accessToken() == null || response.accessToken().isBlank()) {
            throw new KeycloakTokenException("Master token response was empty");
        }
        return response;
    }
}
