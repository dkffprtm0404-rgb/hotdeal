package com.example.hotdeal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "hotdeal.auto-refresh=false")
class HotdealApplicationTests {

    @TempDir
    static Path dataDir;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void useTemporaryData(DynamicPropertyRegistry registry) {
        registry.add("hotdeal.data-dir", () -> dataDir.toString());
    }

    @Test
    void pageLoadsAndKeywordChangesAreVisibleInTheDashboard() throws Exception {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            var page = client.send(request("/").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode());
            assertTrue(page.body().contains("아카라이브 단독"));
            assertTrue(page.body().contains("퀘이사존"));
            assertTrue(page.body().contains("교차 게시"));
            assertTrue(page.body().contains("반응 좋은 딜"));
            assertTrue(page.body().contains("생활잡화 숨기기"));
            assertTrue(page.body().contains("상태·댓글 확인"));

            var browserModule = client.send(request("/app.mjs").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, browserModule.statusCode());
            assertTrue(browserModule.headers().firstValue("Content-Type").orElse("").contains("javascript"));

            var keyword = request("/api/keywords").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"action":"add","label":"테스트 에어팟"}
                            """)).build();
            assertEquals(200, client.send(keyword, HttpResponse.BodyHandlers.ofString()).statusCode());

            var dashboard = client.send(request("/api/deals").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, dashboard.statusCode());
            assertTrue(dashboard.body().contains("\"keywords\""));
            assertTrue(dashboard.body().contains("\"priceHints\""));
            assertTrue(dashboard.body().contains("\"browseDeals\""));
            assertTrue(dashboard.body().contains("\"evidence\""));
            assertTrue(dashboard.body().contains("테스트 에어팟"));

            var otherSite = request("/api/refresh").header("Origin", "https://example.test")
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(403, client.send(otherSite, HttpResponse.BodyHandlers.ofString()).statusCode());

            var unknownPost = request("/api/deals/arca%3A999/check")
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(404, client.send(unknownPost, HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5));
    }
}
