package com.hnp.filemanagement.monitoring;

import com.hnp.filemanagement.storage.BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import com.hnp.filemanagement.support.DatabaseSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** The metrics as Prometheus reads them (roadmap 13.8): with the token, and only with it. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"filemanagement.monitoring.metrics-token=a-token-of-the-tests",
        "management.prometheus.metrics.export.enabled=true"})
class MetricsEndpointTest extends DatabaseSupport {

    private static final String RIGHT = "Bearer a-token-of-the-tests";

    @LocalServerPort
    private int port;
    @Autowired
    private BlobStore blobStore;
    @Autowired
    private SystemMonitor monitor;

    @Test
    @DisplayName("no token, a wrong one and another scheme are refused; the right one reads the store's, the server's and the checks' numbers")
    void theToken() throws Exception {
        for (String sent : new String[]{"Bearer wrong", "Bearer ", "Basic a-token-of-the-tests", "a-token-of-the-tests"}) {
            assertThat(get("/actuator/prometheus", sent).statusCode()).as(sent).isEqualTo(403);
        }
        assertThat(get("/actuator/prometheus", null).statusCode()).isEqualTo(403);
        assertThat(get("/actuator/metrics", RIGHT).statusCode()).as("nothing else, with the token either").isEqualTo(403);

        assertThat(get("/login", null).statusCode()).isEqualTo(200);
        assertThat(blobStore.exists(StorageKey.of("files/00/0/rev/v1/none.txt"))).isFalse();
        monitor.look();
        HttpResponse<String> answer = get("/actuator/prometheus", RIGHT);
        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.body()).contains("filemanagement_storage_operations_seconds_count{backend=\"filesystem\",operation=\"exists\",outcome=\"success\"}",
                "http_server_requests_seconds_count", "uri=\"/login\"", "jvm_memory_used_bytes", "hikaricp_connections",
                "filemanagement_disk_free_bytes{part=\"", "filemanagement_alerts{part=\"backup\"}",
                "filemanagement_monitoring_last_look_time_seconds");
    }

    /** Over the wire: a refusal the server itself turns into a redirect is one MockMvc never sees. */
    private HttpResponse<String> get(String path, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
