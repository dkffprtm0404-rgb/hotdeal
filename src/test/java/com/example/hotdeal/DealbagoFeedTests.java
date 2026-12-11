package com.example.hotdeal;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DealbagoFeedTests {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T07:00:00Z"), ZoneOffset.UTC);
    private static final Instant CUTOFF = CLOCK.instant().minusSeconds(3_600);
    private static final Instant PUBLISHED = Instant.parse("2026-12-09T06:40:24Z");
    private static final String PATH = "https://dealbago.com/deal/";

    @Test
    void usesOnlyTheConfirmedFmkoreaOriginalAndRemembersLookups() throws Exception {
        var rss = channel(
                item(PATH + "101", "[쿠팡] 무선 &amp; 이어폰 3,780원", "디지털/가전 · 쿠팡 · 3,780원"),
                item(PATH + "102", "[네이버] 라면", "식품/건강 · 네이버"),
                item(PATH + "103", "[11번가] 모니터", "디지털/가전 · 11번가"),
                item("https://dealbago.com.example.test/deal/104", "가짜 링크", ""),
                "<item><title>시간 없음</title><link>" + PATH + "105</link></item>");
        var requested = new ArrayList<String>();
        var feed = new DealbagoFeed(CLOCK, (uri, maxBytes, accept) -> {
            requested.add(uri.getPath());
            return switch (uri.getPath()) {
                case "/feed.xml" -> ok(rss);
                case "/" -> new PublicPage.Response(404, "", null, null);
                case "/deal/101" -> ok("""
                        <a href="https://www.fmkorea.com/111">추천글</a>
                        <a href='https://m.fmkorea.com/12345678901?foo=1' target="_blank">원본글 ↗</a>
                        """);
                case "/deal/102" -> ok("""
                        <a href="https://arca.live/b/hotdeal/19">원본글 ↗</a>
                        <a href="https://www.fmkorea.com/222">관련 글</a>
                        """);
                case "/deal/103" -> ok("""
                        <a href="https://www.fmkorea.com.example.test/333">원본글 ↗</a>
                        """);
                default -> throw new AssertionError("Unexpected request: " + uri);
            };
        });

        var expected = List.of(new DealPost("fmkorea:12345678901", "fmkorea", "https://www.fmkorea.com/12345678901",
                "무선 & 이어폰", "3,780원", "쿠팡", "", PUBLISHED));
        assertEquals(expected, feed.read(CUTOFF));
        assertEquals(expected, feed.read(CUTOFF));
        assertEquals(List.of("/feed.xml", "/", "/deal/101", "/deal/102", "/deal/103", "/feed.xml"), requested);
    }

    @Test
    void checksLikelyFmkoreaItemsBeforeSpendingTheDetailBudgetOnOtherSources() throws Exception {
        var items = new ArrayList<>(IntStream.rangeClosed(301, 315)
                .mapToObj(id -> item(PATH + id, "다른 출처 " + id, "")).toList());
        items.add(item(PATH + "316", "[쿠팡] 펨코 게시글 2,000원", "식품/건강 · 쿠팡 · 2,000원"));
        var rss = channel(items.toArray(String[]::new));
        var requested = new ArrayList<String>();
        var feed = new DealbagoFeed(CLOCK, (uri, maxBytes, accept) -> {
            requested.add(uri.getPath());
            return switch (uri.getPath()) {
                case "/feed.xml" -> ok(rss);
                case "/" -> ok("""
                        <a href="/deal/317"><span>펨코</span></a>
                        <a class="card" href="/deal/316"><span>쿠팡</span><span class="source">펨코</span></a>
                        """);
                case "/deal/316" -> ok("<a href=\"https://www.fmkorea.com/316\">원본글 ↗</a>");
                default -> ok("<a href=\"https://arca.live/b/hotdeal/319\">원본글 ↗</a>");
            };
        });

        assertEquals(List.of("fmkorea:316"), feed.read(CUTOFF).stream().map(DealPost::id).toList());
        assertEquals(List.of("/feed.xml", "/", "/deal/316"), requested.subList(0, 3));
    }

    @Test
    void keepsConfirmedItemsAndPausesOnRateLimit() throws Exception {
        var rss = channel(item(PATH + "201", "무료 게임", "게임/SW · 스팀"),
                item(PATH + "202", "점검 중", ""), item(PATH + "203", "다음 딜", ""));
        var requested = new ArrayList<URI>();
        var feed = new DealbagoFeed(CLOCK, (uri, maxBytes, accept) -> {
            requested.add(uri);
            return switch (uri.getPath()) {
                case "/feed.xml" -> ok(rss);
                case "/" -> ok("");
                case "/deal/201" -> ok("<a href=\"https://www.fmkorea.com/201\">원본글 ↗</a>");
                case "/deal/202" -> new PublicPage.Response(429, "", null, "300");
                default -> throw new AssertionError("Unexpected request: " + uri);
            };
        });

        assertEquals(List.of("fmkorea:201"), feed.read(CUTOFF).stream().map(DealPost::id).toList());
        assertEquals(List.of(), feed.read(CUTOFF));
        assertEquals(List.of(URI.create("https://dealbago.com/feed.xml"), URI.create("https://dealbago.com/"),
                URI.create(PATH + "201"), URI.create(PATH + "202")), requested);
    }

    static PublicPage.Response ok(String body) {
        return new PublicPage.Response(200, body, null, null);
    }

    static String channel(String... items) {
        return "<rss><channel>" + String.join("", items) + "</channel></rss>";
    }

    static String item(String link, String title, String description) {
        return """
                <item><title>%s</title><link>%s</link><guid>%s</guid>
                <description>%s</description><pubDate>Wed, 09 Dec 2026 06:40:24 GMT</pubDate></item>
                """.formatted(title, link, link, description);
    }
}
