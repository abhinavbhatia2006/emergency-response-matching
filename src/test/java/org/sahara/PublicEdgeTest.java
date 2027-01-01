package org.sahara;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles("public-edge")
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "SAHARA_DATA_KEY=0a1b2c3d4e5f60718293a4b5c6d7e8f9112233445566778899aabbccddeeff00",
    "sahara.admin-password=test-password-3928",
    "spring.datasource.url=${TEST_DATABASE_URL:jdbc:postgresql://127.0.0.1:54987/sahara_test}",
    "spring.datasource.username=${TEST_DATABASE_USER:sahara}",
    "spring.datasource.password=${TEST_DATABASE_PASSWORD:local-validation-only}",
    "spring.flyway.enabled=true",
    "sahara.matching.enabled=false"
})
class PublicEdgeTest {
    @Value("${local.server.port}") int port;

    @Test
    void publicProbeIsMinimalAndManagementEndpointsStayPrivate() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var probe = get(client, "/healthz");
            assertEquals(200, probe.statusCode());
            assertTrue(probe.body().isBlank());
            assertEquals(404, get(client, "/actuator/health/readiness").statusCode());
            assertEquals(404, get(client, "/actuator/prometheus").statusCode());
            assertEquals(401, get(client, "/api/team").statusCode());
            assertTrue(get(client, "/").body().contains("Sahara"));
        }
    }

    @Test
    void rejectOversizedAndUnboundedBodiesBeforeAuthentication() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var url = URI.create("http://127.0.0.1:" + port + "/api/session");
            var oversized = HttpRequest.BodyPublishers.ofString("x".repeat(16385));
            var chunked = HttpRequest.BodyPublishers.ofInputStream(java.io.InputStream::nullInputStream);
            for (var body : java.util.List.of(oversized, chunked)) {
                var req = HttpRequest.newBuilder(url).version(HttpClient.Version.HTTP_1_1).POST(body).build();
                assertEquals(413, client.send(req, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
        }
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        var url = URI.create("http://127.0.0.1:" + port + path);
        return client.send(HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
