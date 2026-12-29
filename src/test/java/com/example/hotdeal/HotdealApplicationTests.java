package com.example.hotdeal;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hotdeal.auto-refresh=false", "hotdeal.public-host=radar.example.test", "hotdeal.used.feed-url=",
                "hotdeal.used.bunjang-access-key=", "hotdeal.used.bunjang-secret-key=", "hotdeal.used.published-prices=false",
                "hotdeal.used.joongna-latest=false", "hotdeal.used.apify-token=", "hotdeal.used.apify-region-id=392",
                "hotdeal.used.apify-region-name=역삼1동"})
class HotdealApplicationTests {
    private static final Instant USED_CHECKED_AT = Instant.now().minus(Duration.ofMinutes(5));

    @TempDir
    static Path dataDir;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void useTemporaryData(DynamicPropertyRegistry registry) throws IOException {
        registry.add("hotdeal.data-dir", () -> dataDir.toString());
        var earlier = USED_CHECKED_AT.minus(Duration.ofDays(2));
        var oneHourAgo = USED_CHECKED_AT.minus(Duration.ofHours(1));
        var twoHoursAgo = USED_CHECKED_AT.minus(Duration.ofHours(2));
        var mostRecentBoost = USED_CHECKED_AT.minus(Duration.ofMinutes(20));
        var published = earlier.atZone(UsedMarket.SEOUL).toLocalDate();
        var daangn = new Source(Market.DAANGN, State.READY, USED_CHECKED_AT, List.of(
                new Offer(Market.DAANGN, "닌텐도 스위치2 본체 신규만", 520_000, "https://www.daangn.com/kr/buy-sell/test-new/", "", oneHourAgo),
                new Offer(Market.DAANGN, "닌텐도 스위치2 본체 둘 다", 620_000, "https://www.daangn.com/kr/buy-sell/test-both/", "",
                        twoHoursAgo, false, mostRecentBoost),
                new Offer(Market.DAANGN, "닌텐도 스위치2 본체 끌어올림만", 570_000, "https://www.daangn.com/kr/buy-sell/test-boosted/", "",
                        earlier, false, oneHourAgo)));
        // The older Daangn cache used updatedAt for bumps, while this Bunjang timestamp has no event type.
        var bunjang = new Source(Market.BUNJANG, State.READY, USED_CHECKED_AT.minus(Duration.ofMinutes(10)), List.of(
                new Offer(Market.BUNJANG, "닌텐도 스위치2 본체 갱신만", 550_000, "https://m.bunjang.co.kr/products/123", "",
                        null, false, oneHourAgo)));
        var sample = new Source(Market.JOONGNA, State.READY, published.atStartOfDay(UsedMarket.SEOUL).toInstant(), List.of(
                new Offer(Market.JOONGNA, "닌텐도 스위치2 본체 날짜만", 510_000, "https://web.joongna.com/product/123", "",
                        published.atStartOfDay(UsedMarket.SEOUL).toInstant(), true)), published);
        var data = new LocalData(dataDir.toString(), JsonMapper.builder().build());
        data.write("feed.json", new RadarService.Cache(1, List.of(
                trendPost("arca", "100", "한일 전기 장판 특가", "54,000원", "쿠팡", 3),
                trendPost("fmkorea", "101", "한일 전기장판", "54,000원", "쿠팡", 2),
                trendPost("fmkorea", "102", "일월 전기장판", "62,000원", "11번가", 4),
                trendPost("arca", "103", "신일 전기장판", "59,000원", "지마켓", 29),
                trendPost("arca", "104", "PS5 Pro 본체", "810,000원", "쿠팡", 1),
                trendPost("fmkorea", "105", "플스5 프로 본체", "840,000원", "11번가", 3)), USED_CHECKED_AT));
        data.write("used-apify-switch-2.json", new ApifyUsedListings.Snapshot(USED_CHECKED_AT, "392", "역삼1동",
                Map.of(Market.DAANGN, daangn, Market.BUNJANG, bunjang, Market.JOONGNA, sample), Set.of(), true));
    }

    private static DealPost trendPost(String source, String number, String title, String price, String market, long hoursAgo) {
        return new DealPost(source + ":" + number, source, DealPost.urlFor(source, number), title, price, market,
                "무료배송", USED_CHECKED_AT.minus(Duration.ofHours(hoursAgo)));
    }

    @Test
    void pageLoadsAndKeywordChangesAreVisibleInTheDashboard() throws Exception {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            var page = client.send(request("/").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode());
            assertTrue(page.body().contains("id=\"deals\" data-view=\"photos\""));
            assertTrue(page.body().contains("data-deal-view=\"photos\" aria-pressed=\"true\""));
            assertTrue(page.body().contains("data-deal-view=\"list\" aria-pressed=\"false\""));
            assertTrue(page.body().contains("아카라이브 단독"));
            assertTrue(page.body().contains("퀘이사존"));
            assertTrue(page.body().contains("교차 게시"));
            assertTrue(page.body().contains("반응 좋은 딜"));
            assertTrue(page.body().contains("생활잡화 숨기기"));
            assertTrue(page.body().contains("상태·댓글 확인"));
            assertTrue(page.body().contains("href=\"/used\""));
            assertTrue(page.body().contains("class=\"brand-mark\" src=\"/brand-mark.svg\""));
            assertTrue(page.body().contains("rel=\"icon\" type=\"image/svg+xml\" href=\"/brand-mark.svg\""));
            assertFalse(page.body().contains("중고 매물"));
            var policy = page.headers().firstValue("Content-Security-Policy").orElseThrow();
            var imageSources = Arrays.stream(policy.split(";")).map(String::strip)
                    .filter(directive -> directive.startsWith("img-src ")).findFirst().orElseThrow()
                    .substring("img-src ".length());
            assertEquals(Set.of("'self'", "https://ac.arca.live/", "https://image.fmkorea.com/files/attach/",
                    "https://ext.fmkorea.org/files/attach/",
                    "https://img2.quasarzone.com/qb_saleinfo/", "https://img2.quasarzone.com/editor/",
                    "https://i1.ruliweb.com/ori/", "https://i2.ruliweb.com/ori/", "https://i3.ruliweb.com/ori/",
                    "https://i1.ruliweb.com/img/", "https://i2.ruliweb.com/img/", "https://i3.ruliweb.com/img/",
                    "https://edgio.clien.net/F01/", "https://whatdeal.kr/static/thumbcache/",
                    "https://cdn.dealbago.com/toss/"), Set.of(imageSources.split(" ")));
            assertTrue(policy.contains("default-src 'self';"));
            assertFalse(policy.contains("zariyo.net"));

            var browserModule = client.send(request("/app.mjs").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, browserModule.statusCode());
            assertTrue(browserModule.headers().firstValue("Content-Type").orElse("").contains("javascript"));

            var logo = client.send(request("/brand-mark.svg").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, logo.statusCode());
            assertTrue(logo.headers().firstValue("Content-Type").orElse("").contains("image/svg+xml"));
            assertTrue(logo.body().contains("<svg"));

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
        for (var path : Set.of("/app.mjs", "/alerts.mjs", "/used.mjs", "/styles.css", "/brand-mark.svg")) {
            assertEquals(200, status(exchange("GET", path, publicHost, forwarded)));
        }
        assertEquals(200, status(exchange("HEAD", "/brand-mark.svg", publicHost, forwarded)));
        assertEquals(403, status(exchange("POST", "/brand-mark.svg", publicHost, forwarded)));
        var usedCatalog = exchange("GET", "/used", publicHost, forwarded);
        assertEquals(200, status(usedCatalog));
        assertTrue(usedCatalog.contains("href=\"/styles.css?v=brand-2\""));
        assertEquals(200, status(exchange("GET", "/styles.css?v=brand-2", publicHost, forwarded)));
        assertTrue(usedCatalog.contains("class=\"brand-mark\" src=\"/brand-mark.svg\""));
        assertTrue(usedCatalog.contains("rel=\"icon\" type=\"image/svg+xml\" href=\"/brand-mark.svg\""));
        assertFalse(usedCatalog.contains("오늘 신규 매물 동향"));
        var localCatalog = exchange("GET", "/used", "127.0.0.1", "");
        assertEquals(200, status(localCatalog));
        assertTrue(localCatalog.contains("오늘 신규 매물 동향"));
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
        assertTrue(usedDetail.contains("class=\"brand-mark\" src=\"/brand-mark.svg\""));
        assertTrue(usedDetail.contains("중고 매물"));
        assertTrue(usedDetail.contains("1,298,000원"));
        assertTrue(usedDetail.contains("period=24h#used-listings"));
        assertTrue(usedDetail.contains("24시간 이내 갱신"));
        assertTrue(usedDetail.contains("period=new#used-listings"));
        assertTrue(usedDetail.contains("period=boosted#used-listings"));
        assertTrue(usedDetail.contains("조회 기록 없음"));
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

    @Test
    void switchesUsedCatalogViewWithTheSameSearchCategoryAndSort() throws Exception {
        var terms = "q=PS5%20Pro&kind=%EA%B2%8C%EC%9E%84%EA%B8%B0&sort=price";
        var photos = exchange("GET", "/used?" + terms, "127.0.0.1", "");
        assertEquals(200, status(photos));
        assertTrue(photos.contains("class=\"used-catalog\" data-view=\"photos\""));
        assertFalse(photos.contains("class=\"used-catalog-columns\""));

        var comparison = exchange("GET", "/used?" + terms + "&view=compare", "127.0.0.1", "");
        assertEquals(200, status(comparison));
        assertTrue(comparison.contains("class=\"used-catalog\" data-view=\"compare\""));
        assertTrue(comparison.contains("class=\"used-catalog-columns\""));
        assertTrue(comparison.contains("name=\"view\" value=\"compare\""));
        assertTrue(comparison.contains("/used?" + terms.replace("&", "&amp;") + "&amp;view=photos"));
        for (var page : List.of(photos, comparison)) {
            assertTrue(page.contains("class=\"used-catalog-row\" href=\"/used/ps5-pro\""));
            assertFalse(page.contains("class=\"used-catalog-row\" href=\"/used/galaxy-z-flip7\""));
        }
    }

    @Test
    void showsHotDealTrendsAndBothKindsOfUsedListingLinks() throws Exception {
        var page = exchange("GET", "/used", "127.0.0.1", "");
        assertEquals(200, status(page));
        var catalog = page.indexOf("id=\"used-catalog-title\"");
        assertTrue(catalog >= 0 && page.indexOf("id=\"used-insights\"") > catalog);
        assertTrue(page.contains("class=\"used-catalog-row\" href=\"/used/switch-2\""));
        assertTrue(page.contains("요즘 뜨는 상품"));
        assertTrue(page.contains("왓딜·딜바고 핫딜 게시글 기준"));
        assertTrue(page.contains("class=\"used-deal-recent\">2건"));
        assertTrue(page.contains("class=\"used-deal-number used-deal-previous\">1건"));
        assertTrue(page.contains("class=\"used-deal-change\">+1건"));
        assertTrue(page.contains("https://arca.live/b/hotdeal/100"));
        assertTrue(page.contains("전기장판 중고 장터 선택"));
        assertTrue(page.contains(DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(UsedMarket.SEOUL)
                .format(USED_CHECKED_AT) + " 수집"));
        assertTrue(page.contains("href=\"/used/ps5-pro#used-listings\""));
        var term = "%EC%A0%84%EA%B8%B0%EC%9E%A5%ED%8C%90";
        assertTrue(page.contains("https://www.daangn.com/kr/buy-sell/?search=" + term + "&amp;only_on_sale=true"));
        assertTrue(page.contains("https://m.bunjang.co.kr/search/products?q=" + term));
        assertTrue(page.contains("https://web.joongna.com/search/" + term + "?sort=RECENT_SORT"));
    }

    @Test
    void showsMarketplaceTimesAndFiltersByTheConfirmedEvent() throws Exception {
        var registered = exchange("GET", "/used/switch-2?market=daangn&period=new", "127.0.0.1", "");
        assertEquals(200, status(registered));
        assertTrue(registered.contains("장터별 마지막 조회 시각"));
        var displayedLookup = DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(UsedMarket.SEOUL).format(USED_CHECKED_AT);
        assertTrue(registered.contains(displayedLookup + " 조회"));
        assertTrue(registered.contains("기준 공개 표본"));
        assertTrue(registered.contains("닌텐도 스위치2 본체 신규만"));
        assertTrue(registered.contains("닌텐도 스위치2 본체 둘 다"));
        assertTrue(registered.indexOf("본체 신규만") < registered.indexOf("본체 둘 다"));
        assertTrue(registered.contains("등록 · "));
        assertFalse(registered.contains("본체 끌어올림만"));
        assertFalse(registered.contains("본체 날짜만"));
        assertTrue(registered.contains("<dd>570,000원</dd>"));

        var boosted = exchange("GET", "/used/switch-2?period=boosted", "127.0.0.1", "");
        assertEquals(200, status(boosted));
        assertTrue(boosted.contains("본체 둘 다"));
        assertTrue(boosted.contains("본체 끌어올림만"));
        assertTrue(boosted.indexOf("본체 둘 다") < boosted.indexOf("본체 끌어올림만"));
        assertTrue(boosted.contains("끌어올림 · "));
        assertFalse(boosted.contains("본체 신규만"));
        assertFalse(boosted.contains("본체 갱신만"));
        assertTrue(boosted.contains("<dd>595,000원</dd>"));

        var unknown = exchange("GET", "/used/switch-2?market=bunjang&period=boosted", "127.0.0.1", "");
        assertEquals(200, status(unknown));
        assertTrue(unknown.contains("끌어올림 시각이 확인된 매물이 없어요."));
        assertTrue(unknown.contains("가격 미확인"));
        var updated = exchange("GET", "/used/switch-2?market=bunjang&period=24h", "127.0.0.1", "");
        assertEquals(200, status(updated));
        assertTrue(updated.contains("본체 갱신만"));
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
