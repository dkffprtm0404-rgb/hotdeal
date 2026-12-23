package com.example.hotdeal;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hotdeal.auto-refresh=false", "hotdeal.public-host=radar.example.test", "hotdeal.used.feed-url=",
                "hotdeal.used.bunjang-access-key=", "hotdeal.used.bunjang-secret-key=", "hotdeal.used.published-prices=false",
                "hotdeal.used.joongna-latest=false", "hotdeal.used.apify-token="})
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
            assertTrue(page.body().contains("href=\"/used\""));
            assertFalse(page.body().contains("중고 매물"));
            var policy = page.headers().firstValue("Content-Security-Policy").orElseThrow();
            var imageSources = Arrays.stream(policy.split(";")).map(String::strip)
                    .filter(directive -> directive.startsWith("img-src ")).findFirst().orElseThrow()
                    .substring("img-src ".length());
            assertEquals(Set.of("'self'", "https://ac.arca.live/", "https://image.fmkorea.com/files/attach/",
                    "https://img2.quasarzone.com/qb_saleinfo/", "https://img2.quasarzone.com/editor/",
                    "https://i1.ruliweb.com/ori/", "https://i2.ruliweb.com/ori/", "https://i3.ruliweb.com/ori/",
                    "https://edgio.clien.net/F01/"), Set.of(imageSources.split(" ")));
            assertTrue(policy.contains("default-src 'self';"));
            assertFalse(policy.contains("zariyo.net"));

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

    @Test
    void allowsPublicBrowsingOnTheConfiguredHostAndKeepsLocalSettingsPrivate() throws Exception {
        var publicHost = "radar.example.test";
        var forwarded = "X-Forwarded-Host: " + publicHost + "\r\nX-Forwarded-Proto: https\r\n";
        var homepage = exchange("GET", "/", publicHost, forwarded);
        assertEquals(200, status(homepage));
        assertTrue(homepage.contains("data-public-view=\"true\""));
        assertTrue(homepage.contains("data-filter=\"toss\""));
        assertTrue(homepage.contains("id=\"toss-price-dialog\""));
        assertFalse(homepage.contains("id=\"keyword-form\""));
        assertFalse(homepage.contains("id=\"refresh\""));
        assertFalse(homepage.contains("class=\"deal-check\""));
        for (var path : Set.of("/app.mjs", "/alerts.mjs", "/used.mjs", "/styles.css")) {
            assertEquals(200, status(exchange("GET", path, publicHost, forwarded)));
        }
        var usedCatalog = exchange("GET", "/used", publicHost, forwarded);
        assertEquals(200, status(usedCatalog));
        assertTrue(usedCatalog.contains("href=\"/styles.css?v=3\""));
        assertEquals(200, status(exchange("GET", "/styles.css?v=3", publicHost, forwarded)));
        assertTrue(usedCatalog.contains("href=\"/used/ps5-pro\""));
        assertTrue(usedCatalog.contains("href=\"/used/galaxy-z-flip7\""));
        assertTrue(usedCatalog.contains("href=\"/used/wh-1000xm6\""));
        assertTrue(usedCatalog.contains("src=\"/used-media/wh-1000xm6.jpg\""));
        assertFalse(usedCatalog.contains("href=\"/used/wh-1000xm5\""));
        assertFalse(usedCatalog.contains("href=\"/used/hot-toys-mms832\""));
        assertTrue(usedCatalog.contains("src=\"/used-media/galaxy-z-flip7.jpg\""));
        assertTrue(usedCatalog.contains("src=\"/used-media/ps5-pro.jpg\""));
        assertEquals(200, status(exchange("HEAD", "/used-media/ps5-pro.jpg", publicHost, forwarded)));
        assertEquals(200, status(exchange("HEAD", "/used-media/galaxy-z-flip7.jpg", publicHost, forwarded)));
        assertEquals(403, status(exchange("POST", "/used-media/ps5-pro.jpg", publicHost, forwarded)));
        var usedDetail = exchange("GET", "/used/ps5-pro", publicHost, forwarded);
        assertEquals(200, status(usedDetail));
        assertTrue(usedDetail.contains("중고 매물"));
        assertTrue(usedDetail.contains("1,298,000원"));
        assertTrue(usedDetail.contains("period=24h#used-listings"));
        assertTrue(usedDetail.contains("24시간 이내 갱신"));
        assertFalse(usedDetail.contains("src=\"/used.mjs\""));
        assertTrue(usedDetail.contains("아직 공개 시세에서 이 상품의 매물을 확인하지 못했어요."));
        assertFalse(usedDetail.contains("<iframe"));
        assertFalse(usedDetail.contains("frame-src https://zariyo.net"));
        assertEquals(403, status(exchange("POST", "/used/ps5-pro", publicHost, forwarded)));

        var flip7Detail = exchange("GET", "/used/galaxy-z-flip7", publicHost, forwarded);
        assertEquals(200, status(flip7Detail));
        assertTrue(flip7Detail.contains("S급·미개봉급 매물"));
        assertTrue(flip7Detail.contains("https://www.daangn.com/kr/buy-sell/?search=%ED%94%8C%EB%A6%BD7"));
        assertTrue(flip7Detail.contains("https://m.bunjang.co.kr/search/products?q=%ED%94%8C%EB%A6%BD7"));
        assertTrue(flip7Detail.contains("https://web.joongna.com/search/%ED%94%8C%EB%A6%BD7?sort=RECENT_SORT"));
        assertTrue(flip7Detail.contains("https://zariyo.net/used/"));
        assertFalse(flip7Detail.contains("Apify 최신 매물 조회"));
        assertEquals(403, status(exchange("POST", "/used/galaxy-z-flip7/apify", publicHost, forwarded)));

        try (HttpClient client = HttpClient.newHttpClient()) {
            var keyword = request("/api/keywords").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"action":"add","label":"로컬 조회 테스트"}
                            """)).build();
            assertEquals(200, client.send(keyword, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        var publicFeed = exchange("GET", "/api/deals?view=latest", publicHost, forwarded);
        assertEquals(200, status(publicFeed));
        assertTrue(publicFeed.contains("\"browseDeals\""));
        assertTrue(publicFeed.contains("\"tossDeals\""));
        assertFalse(publicFeed.contains("로컬 조회 테스트"));
        assertTrue(exchange("GET", "/api/deals", "127.0.0.1", "").contains("로컬 조회 테스트"));

        for (var path : Set.of("/api/refresh", "/api/keywords", "/api/deals/arca:999/check")) {
            assertEquals(403, status(exchange("POST", path, publicHost, forwarded)));
        }
        assertEquals(403, status(exchange("GET", "/api/deals", "unknown.example.test", "")));
        assertEquals(403, status(exchange("GET", "/api/deals", "localhost", forwarded)));
        assertEquals(403, status(exchange("GET", "/api/keywords", publicHost, forwarded)));
        assertEquals(404, status(exchange("GET", "/api/toss/999/history", publicHost, forwarded)));
        assertEquals(404, status(exchange("GET", "/api/toss/999/purchase", publicHost, forwarded)));
        assertEquals(403, status(exchange("POST", "/api/toss/999/purchase", publicHost, forwarded)));
        assertEquals(403, status(exchange("GET", "/api/toss/not-a-product/history", publicHost, forwarded)));
    }

    private String exchange(String method, String path, String host, String headers) throws Exception {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(4_000);
            var request = method + " " + path + " HTTP/1.0\r\nHost: " + host
                    + "\r\nConnection: close\r\nContent-Length: 0\r\n" + headers + "\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int status(String response) {
        return Integer.parseInt(response.split(" ", 3)[1]);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5));
    }
}
