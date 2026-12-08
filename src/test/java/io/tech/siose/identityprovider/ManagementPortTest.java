package io.tech.siose.identityprovider;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

/**
 * Health and metrics live on the management port only (ADR-0017). Real HTTP on two random ports:
 * MockMvc can't see a separate management server.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "management.server.port=0",
            // Spring Boot's test support turns metrics export off by default; this test scrapes it.
            "management.prometheus.metrics.export.enabled=true"
        })
@DisplayName("Health and metrics are served on the management port only (ADR-0017)")
class ManagementPortTest {

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Value("${local.server.port}")
    private int serverPort;

    @Value("${local.management.port}")
    private int managementPort;

    @Test
    @DisplayName("Health and the probe groups answer UP on the management port, without a token")
    void healthIsPublicOnTheManagementPort() throws Exception {
        for (String path :
                new String[] {"/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"}) {
            HttpResponse<String> response = get(managementPort, path, null);
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.body()).as(path).contains("\"status\":\"UP\"");
        }
    }

    @Test
    @DisplayName("The application port serves no actuator endpoint")
    void applicationPortHasNoActuator() throws Exception {
        for (String path : new String[] {"/actuator/health", "/actuator/prometheus"}) {
            HttpResponse<String> response = get(serverPort, path, null);
            assertThat(response.statusCode()).as(path).isNotEqualTo(200);
            assertThat(response.body())
                    .as(path)
                    .doesNotContain("\"status\":\"UP\"")
                    .doesNotContain("jvm_");
        }
    }

    @Test
    @DisplayName("Prometheus scrape counts audit events by action and outcome, without tenant or actor labels")
    void prometheusScrapeCountsAuditEvents() throws Exception {
        HttpResponse<String> rejected = get(serverPort, "/v1/operator/tenants", "Bearer not-a-jwt");
        assertThat(rejected.statusCode()).isEqualTo(401);

        HttpResponse<String> scrape = get(managementPort, "/actuator/prometheus", null);
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body()).contains("jvm_memory_used_bytes");
        String auditLine = scrape.body()
                .lines()
                .filter(line -> line.startsWith("identity_provider_audit_events_total{"))
                .filter(line -> line.contains("action=\"auth.rejected\""))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no auth.rejected audit counter in:\n" + scrape.body()));
        assertThat(auditLine)
                .contains("outcome=\"denied\"")
                .doesNotContain("tenant")
                .doesNotContain("actor");
    }

    private HttpResponse<String> get(int port, String path, String authorization)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
