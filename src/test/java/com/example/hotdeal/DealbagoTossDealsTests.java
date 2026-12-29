package com.example.hotdeal;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DealbagoTossDealsTests {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final Instant END = Instant.parse("2026-12-21T15:00:00Z");
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    void keepsOnlyCurrentDailyDealsAndDeduplicatesMobileAndDesktopCards() throws IOException {
        var live = card("101", "하루특가", "제육 &amp; 소스", "10,800원");
        var duplicate = live.replace("<h3>", "<p>").replace("</h3>", "</p>")
                .replace("</a>", "<span>리뷰 <!-- -->1,234</span></a>");
        var best = card("102", "베스트", "미니 선풍기", "9,000원");
        var expired = card("103", "하루특가", "어제 행사", "5,000원");
        var missingEnd = card("104", "하루특가", "미확인 상품", "5,000원");
        var otherHost = live.replace("/toss/101", "https://example.test/toss/101");
        var withoutEnd = "{\"href\":\"/toss/104\",\"children\":[]}";
        var page = "<h1>토스 특가</h1>" + live + duplicate + best + expired + missingEnd + otherHost
                + chunks(ending("101", END) + ending("102", END) + ending("103", NOW) + withoutEnd);

        var deals = DealbagoTossDeals.parse(page, MAPPER, NOW, Map.of());

        assertEquals(1, deals.size());
        var deal = deals.getFirst();
        assertEquals("https://dealbago.com/toss/101", deal.url());
        assertEquals("제육 & 소스", deal.title());
        assertEquals("10,800원", deal.price());
        assertEquals(END, deal.endsAt());
        assertEquals(NOW, deal.detectedAt());
        assertEquals(new DealbagoTossDeals.Reviews(null, 1234, false), deal.reviews());
    }

    @Test
    void readsOnlyProductImagesFromTheDailyCardsAndKeepsThemWhenReviewsAreUpdated() throws IOException {
        var image = "https://cdn.dealbago.com/toss/2026/product.webp";
        var first = card("101", "하루특가", "김치", "10,800원");
        var duplicate = first.replace("<h3>", "<img src=\"" + image + "\"><h3>")
                .replace("</a>", "<span>리뷰 300</span></a>");
        var unsafe = card("102", "하루특가", "다른 상품", "9,000원")
                .replace("<h3>", "<img src=\"https://cdn.dealbago.com.evil.test/toss/product.webp\"><h3>");
        var traversal = card("103", "하루특가", "세 번째 상품", "8,000원")
                .replace("<h3>", "<img src=\"https://cdn.dealbago.com/toss/../other.webp\"><h3>");
        var page = "<h1>토스 특가</h1>" + first + duplicate + unsafe + traversal
                + chunks(ending("101", END) + ending("102", END) + ending("103", END));

        var deals = DealbagoTossDeals.parse(page, MAPPER, NOW, Map.of());
        assertEquals(image, deals.getFirst().imageUrl());
        assertEquals(image, deals.getFirst().withReviews(new DealbagoTossDeals.Reviews(4.9, 300, true)).imageUrl());
        assertFalse(MAPPER.valueToTree(deals.getFirst()).has("imageUrl"));
        assertNull(deals.get(1).imageUrl());
        assertNull(deals.get(2).imageUrl());
    }

    @Test
    void recommendsOnlyProductsMeetingBothReviewThresholds() {
        var product = "<h1>상품</h1><p class=\"reviews\">★ <!-- -->%s<!-- --> · 리뷰 <!-- -->%s<!-- -->개</p>";
        assertEquals(new DealbagoTossDeals.Reviews(4.8, 300, true),
                DealbagoTossDeals.parseReviews(product.formatted("4.8", "300")));
        assertEquals(new DealbagoTossDeals.Reviews(4.79, 1250, false),
                DealbagoTossDeals.parseReviews(product.formatted("4.79", "1,250")));
        assertEquals(new DealbagoTossDeals.Reviews(4.9, 299, false),
                DealbagoTossDeals.parseReviews(product.formatted("4.9", "299")));
        assertNull(DealbagoTossDeals.parseReviews(product.formatted("5.1", "300")));
        assertNull(DealbagoTossDeals.parseReviews("<h1>상품</h1><p>리뷰 300개</p>"));
    }

    @Test
    void fillsReviewRatingsInOrderAndSkipsKnownLowCountsAndAlreadyCheckedProducts() {
        var promising = card("101", "하루특가", "후기가 충분한 상품", "10,000원")
                .replace("</a>", "<span>리뷰 300</span></a>");
        var lowCount = card("102", "하루특가", "후기가 적은 상품", "9,000원")
                .replace("</a>", "<span>리뷰 299</span></a>");
        var unknown = card("103", "하루특가", "후기 수 미표시", "8,000원");
        var listing = "<h1>토스 특가</h1>" + promising + lowCount + unknown
                + chunks(ending("101", END) + ending("102", END) + ending("103", END));
        var requests = new ArrayList<String>();
        var feed = new DealbagoTossDeals(new FeedClock(), MAPPER, true, (uri, maxBytes, accept) -> {
            requests.add(uri.getPath());
            var html = switch (uri.getPath()) {
                case "/toss" -> listing;
                case "/toss/101" -> "<h1>후기가 충분한 상품</h1><p>★ 4.8 · 리뷰 300개</p>";
                case "/toss/103" -> "<h1>후기 수 미표시</h1><p>후기 준비 중</p>";
                default -> throw new AssertionError("Unexpected review lookup " + uri);
            };
            return new PublicPage.Response(200, html, null, null);
        });
        feed.refresh();
        assertEquals(new DealbagoTossDeals.Reviews(null, 300, false), feed.view().deals().getFirst().reviews());
        feed.refreshReviews();
        assertEquals(new DealbagoTossDeals.Reviews(4.8, 300, true), feed.view().deals().getFirst().reviews());
        feed.refreshReviews();
        feed.refreshReviews();
        assertEquals(List.of("/toss", "/toss/101", "/toss/103"), requests);
    }

    @Test
    void retainsDetectionTimeAndKeepsTheLastSnapshotWithinItsFreshnessWindow() {
        var clock = new FeedClock();
        var requests = new ArrayList<String>();
        var response = new AtomicReference<>(ok(card("101", "하루특가", "김치", "10,800원"), END));
        var feed = new DealbagoTossDeals(clock, MAPPER, true, (uri, maxBytes, accept) -> {
            requests.add(uri.toString());
            assertEquals("text/html", accept);
            return response.get();
        });

        feed.refresh();
        var original = feed.view().deals().getFirst();
        clock.value = NOW.plus(Duration.ofMinutes(15));
        response.set(ok(card("101", "하루특가", "김치", "9,900원"), END));
        feed.refresh();
        var updated = feed.view().deals().getFirst();
        assertEquals(original.id(), updated.id());
        assertEquals(NOW, updated.detectedAt());
        assertEquals("9,900원", updated.price());
        assertFalse(feed.view().unavailable());

        clock.value = NOW.plus(Duration.ofMinutes(30));
        response.set(new PublicPage.Response(429, "", null, "7200"));
        feed.refresh();
        assertTrue(feed.view().unavailable());
        assertEquals(List.of(updated), feed.view().deals());

        clock.value = NOW.plus(Duration.ofMinutes(45));
        feed.refresh();
        assertEquals(List.of("https://dealbago.com/toss?page=3", "https://dealbago.com/toss?page=3",
                "https://dealbago.com/toss?page=3"), requests);
        assertTrue(feed.view().deals().isEmpty());
    }

    @Test
    void removesAnExpiredDealBetweenScheduledChecksAndRejectsUnrecognizedPages() {
        var clock = new FeedClock();
        var feed = new DealbagoTossDeals(clock, MAPPER, true, (uri, maxBytes, accept) ->
                ok(card("101", "하루특가", "김치", "10,800원"), NOW.plusSeconds(90)));
        feed.refresh();
        assertTrue(feed.isActive("101"));
        assertFalse(feed.isActive("102"));
        clock.value = NOW.plusSeconds(90);
        assertTrue(feed.view().deals().isEmpty());
        assertFalse(feed.isActive("101"));
        assertThrows(IOException.class, () -> DealbagoTossDeals.parse("<h1>Access denied</h1>", MAPPER, NOW, Map.of()));
        assertThrows(IOException.class, () -> DealbagoTossDeals.parse(
                "<h1>토스 특가</h1>" + card("101", "하루특가", "김치", "10,800원"), MAPPER, NOW, Map.of()));
    }

    @Test
    void reusesProductDetailsBetweenHistoryAndPurchaseUntilTheCacheExpires() throws IOException {
        var clock = new FeedClock();
        var requests = new ArrayList<URI>();
        var page = "<a href=\"https://toss.im/_m/shop101\">토스에서 구매하기</a>"
                + chunk("{\"tacaItemId\":101}") + priceTable("<tr><td>2026-12-21</td><td>24,800원</td></tr>");
        var feed = new DealbagoTossDeals(clock, MAPPER, false, (uri, maxBytes, accept) -> {
            requests.add(uri);
            return new PublicPage.Response(200, page, null, null);
        });

        assertEquals(24800, feed.priceHistory("101").records().getFirst().price());
        assertEquals(URI.create("https://toss.im/_m/shop101"), feed.purchaseLink("101"));
        assertEquals(101L, feed.tossItemId("101"));
        assertEquals(1, requests.size());
        clock.value = NOW.plus(Duration.ofMinutes(5));
        assertEquals(24800, feed.priceHistory("101").records().getFirst().price());
        assertEquals(2, requests.size());
    }

    @Test
    void resolvesThePublicPurchaseButtonForBothTossDomains() throws IOException {
        var pages = Map.of(
                "/toss/101", """
                        <a href="https://toss.shopping/_m/event">토스 이벤트</a>
                        <a href="https://toss.shopping.example.test/_m/shop101">토스에서 구매하기</a>
                        <a href="https://toss.shopping/_m/shop101" data-click="toss-buy-bar">토스에서 구매하기</a>
                        """,
                "/toss/102", """
                        <a data-click="toss-buy-bar" href='https://toss.im/_m/shop102'>
                          토스에서 구매하기
                        </a>
                        """);
        var requests = new ArrayList<URI>();
        var feed = new DealbagoTossDeals(new FeedClock(), MAPPER, false, (uri, maxBytes, accept) -> {
            requests.add(uri);
            assertEquals("text/html", accept);
            return new PublicPage.Response(200, pages.get(uri.getPath()), null, null);
        });

        assertNull(feed.purchaseLink("invalid"));
        assertEquals(URI.create("https://toss.shopping/_m/shop101"), feed.purchaseLink("101"));
        assertEquals(URI.create("https://toss.im/_m/shop102"), feed.purchaseLink("102"));
        assertEquals(List.of(URI.create("https://dealbago.com/toss/101"), URI.create("https://dealbago.com/toss/102")),
                requests);
    }

    @Test
    void reportsMissingOrUnavailablePurchaseLinks() throws IOException {
        var feed = new DealbagoTossDeals(new FeedClock(), MAPPER, false, (uri, maxBytes, accept) -> switch (uri.getPath()) {
            case "/toss/101" -> new PublicPage.Response(200, "<p>품절</p>", null, null);
            case "/toss/102" -> new PublicPage.Response(404, "", null, null);
            default -> new PublicPage.Response(503, "", null, null);
        });

        assertNull(feed.purchaseLink("101"));
        assertNull(feed.purchaseLink("102"));
        assertThrows(IOException.class, () -> feed.purchaseLink("103"));
    }

    @Test
    void readsTheExpandedHistoryAndKeepsOneObservationPerDate() throws IOException {
        var page = priceTable("""
                <tr><td>2026-12-21</td><td>24,800원</td></tr>
                <tr><td>2026-12-01</td><td>29,900원</td></tr>
                """) + chunk("""
                {"history":[{"price":24900,"observedAt":"2026-11-25T15:35:00Z"},
                            {"price":25900,"observedAt":"2026-11-25T16:00:00Z"}],
                 "collapsed":[{"date":"2026-12-21","price":24800},{"date":"2026-12-01","price":29900}],
                 "full":["$59:props:collapsed:0","$59:props:collapsed:1",{"date":"2026-11-25","price":21900},
                         {"date":"2026-12-01","price":30900},{"date":"2026-02-30","price":1000}]}
                """);
        var feed = new DealbagoTossDeals(new FeedClock(), MAPPER, false, (uri, maxBytes, accept) -> {
            assertEquals(URI.create("https://dealbago.com/toss/101"), uri);
            return new PublicPage.Response(200, page, null, null);
        });

        assertNull(feed.priceHistory("invalid"));
        var history = feed.priceHistory("101");
        var older = new DealbagoTossDeals.PricePoint(LocalDate.parse("2026-11-25"), 21900);
        var previous = new DealbagoTossDeals.PricePoint(LocalDate.parse("2026-12-01"), 29900);
        var latest = new DealbagoTossDeals.PricePoint(LocalDate.parse("2026-12-21"), 24800);
        var daily = new DealbagoTossDeals.PricePoint(LocalDate.parse("2026-11-26"), 24900);
        assertEquals(List.of(older, previous, latest), history.records());
        assertEquals(List.of(older, daily, previous, latest), history.chart());
    }

    @Test
    void readsVisiblePriceHistoryWhenExpandedDataIsUnavailable() {
        var html = priceTable("""
                <tr><td>2026-12-21</td><td>24,800원<span>최저</span></td></tr>
                """) + chunk("broken serialized data");
        var fallback = DealbagoTossDeals.parsePriceHistory(html, MAPPER);
        assertEquals(List.of(new DealbagoTossDeals.PricePoint(LocalDate.parse("2026-12-21"), 24800)), fallback.records());
        assertEquals(fallback.records(), fallback.chart());
        assertTrue(DealbagoTossDeals.parsePriceHistory(html.replace("가격 이력", "다른 표"), MAPPER).records().isEmpty());
    }

    private static String priceTable(String rows) {
        return "<h2>가격 이력</h2><div><table><tbody>" + rows + "</tbody></table></div>";
    }

    private static PublicPage.Response ok(String card, Instant endsAt) {
        return new PublicPage.Response(200, "<h1>토스 특가</h1>" + card + chunks(ending("101", endsAt)), null, null);
    }

    private static String card(String productId, String badge, String title, String price) {
        return """
                <a class="card" href="/toss/%s"><span class="badge">%s</span>
                <h3>%s</h3><span class="price">%s</span></a>
                """.formatted(productId, badge, title, price);
    }

    private static String ending(String productId, Instant endsAt) {
        return "{\"href\":\"/toss/" + productId + "\",\"children\":[{\"endAt\":\"" + endsAt + "\"}]}";
    }

    private static String chunks(String payload) {
        int split = payload.indexOf("/toss/") + 3;
        return chunk(payload.substring(0, split)) + chunk(payload.substring(split));
    }

    private static String chunk(String payload) {
        return "<script>self.__next_f.push(" + MAPPER.writeValueAsString(List.of(1, payload)) + ")</script>";
    }

    private static final class FeedClock extends Clock {
        private Instant value = NOW;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(value, zone);
        }

        @Override
        public Instant instant() {
            return value;
        }
    }
}
