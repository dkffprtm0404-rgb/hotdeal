package com.example.hotdeal;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApifyUsedListingsTests {
    private static final Instant NOW = Instant.parse("2026-12-22T07:00:00Z");
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void usesBoundedManualRunsAndShowsTheSavedResultsOnlyLocally(@TempDir Path directory) {
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), mapper);
        var calls = new AtomicInteger();
        var apify = new ApifyUsedListings(mapper, data, clock, "test-apify-token", "392", "역삼1동", (url, authorization, input) -> {
            calls.incrementAndGet();
            assertEquals("api.apify.com", url.getHost());
            assertEquals("Bearer test-apify-token", authorization);
            assertTrue(url.getQuery().contains("maxTotalChargeUsd=0.025"));
            assertTrue(url.getQuery().contains("restartOnError=false"));
            assertTrue(url.getQuery().contains("forcePermissionLevel=LIMITED_PERMISSIONS"));
            var request = mapper.readTree(input);
            assertEquals(10, request.path("maxResults").asInt());
            assertEquals("newest", request.path("sortBy").asText());
            assertEquals("플립7 미개봉", request.path("searches").path(1).asText());
            return url.getPath().contains("bunjang-listing-lookup") ? result("""
                    [
                      {"status":"OK","listingStatus":"for_sale","availability":"available","title":"플립7 특S급 256GB","url":"https://m.bunjang.co.kr/products/100","price":665000,"postedAt":"2026-12-22T05:00:00Z"},
                      {"status":"OK","listingStatus":"for_sale","availability":"available","title":"플립7 특S급 256GB","url":"https://m.bunjang.co.kr/products/100","price":665000,"postedAt":"2026-12-22T05:00:00Z"},
                      {"status":"OK","listingStatus":"for_sale","availability":"available","title":"JBL 플립7 미개봉","url":"https://m.bunjang.co.kr/products/101","price":129000},
                      {"status":"OK","listingStatus":"for_sale","availability":"sold","title":"갤럭시 플립7 미개봉","url":"https://m.bunjang.co.kr/products/102","price":655000},
                      {"status":"OK","listingStatus":"for_sale","availability":"available","title":"플립7 S급 자급제","url":"https://example.test/products/103","price":655000}
                    ]
                    """) : result("""
                    [{"status":"OK","listingStatus":"for_sale","availability":"available","title":"갤럭시 Z 플립7 미개봉 512GB","url":"https://web.joongna.com/product/200","price":900000,"postedAt":"2026-12-20T03:00:00Z"}]
                    """);
        }, (url, cookies) -> daangnPage("[]"));
        var used = market(data, apify, clock);
        var flip7 = used.product("galaxy-z-flip7");

        assertTrue(used.lookup(flip7, true).offers().isEmpty());
        assertEquals(0, calls.get());
        assertEquals(ApifyUsedListings.RefreshResult.UPDATED, apify.refresh(flip7));
        assertEquals(ApifyUsedListings.RefreshResult.NOT_DUE, apify.refresh(flip7));
        assertEquals(ApifyUsedListings.RefreshResult.UNAVAILABLE, apify.refresh(used.product("ps5-pro")));
        assertEquals(2, calls.get());
        var trend = apify.listingTrends(List.of(flip7), NOW).getFirst();
        assertEquals(0, trend.count());
        assertNull(trend.average());

        var local = used.lookup(flip7, true);
        assertEquals(List.of("https://m.bunjang.co.kr/products/100", "https://web.joongna.com/product/200"),
                local.offers().stream().map(Offer::url).toList());
        assertTrue(local.apify().sources().get(Market.DAANGN).ready());
        assertTrue(local.apify().sources().get(Market.DAANGN).offers().isEmpty());
        assertEquals(Instant.parse("2026-12-22T05:00:00Z"), local.offers().getFirst().updatedAt());
        assertNull(local.offers().getFirst().postedAt());
        assertNull(local.offers().getFirst().boostedAt());
        assertTrue(used.lookup(flip7, false).offers().isEmpty());
        assertNull(used.lookup(flip7, false).apify());

        var restartClock = Clock.fixed(NOW.plusSeconds(20), ZoneOffset.UTC);
        var restarted = new ApifyUsedListings(mapper, data, restartClock, "test-apify-token", "392", "역삼1동", (url, auth, input) -> {
            throw new AssertionError("the cache cooldown must survive a restart");
        }, (url, cookies) -> {
            throw new AssertionError("the Daangn cooldown must survive a restart");
        });
        assertEquals(local.apify(), restarted.snapshot(flip7));
        assertEquals(ApifyUsedListings.RefreshResult.NOT_DUE, restarted.refresh(flip7));

        var later = Clock.fixed(NOW.plus(Duration.ofMinutes(3)), ZoneOffset.UTC);
        var retry = new ApifyUsedListings(mapper, data, later, "test-apify-token", "392", "역삼1동", (url, auth, input) -> {
            if (url.getPath().contains("bunjang-listing-lookup")) return new PublicPage.Response(503, "", null, null);
            return result("[{\"status\":\"NOT_FOUND\"}]");
        }, (url, cookies) -> daangnPage("[]"));
        assertEquals(ApifyUsedListings.RefreshResult.UPDATED, retry.refresh(flip7));
        assertEquals("번개장터", retry.snapshot(flip7).failedMarkets());
        assertEquals(local.apify().sources().get(Market.BUNJANG), retry.snapshot(flip7).sources().get(Market.BUNJANG));
        assertTrue(retry.snapshot(flip7).sources().get(Market.JOONGNA).offers().isEmpty());
        assertEquals(1_100, retry.balance().weekly());
    }

    @Test
    void refreshesOnlyTheFiveTrackedProductsInOneBatchPerMarket(@TempDir Path directory) {
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), mapper);
        var calls = new AtomicInteger();
        var apify = new ApifyUsedListings(mapper, data, clock, "test-apify-token", "392", "역삼1동", (url, authorization, input) -> {
            calls.incrementAndGet();
            assertTrue(url.getQuery().contains("maxTotalChargeUsd=0.05"));
            assertTrue(url.getQuery().contains("fields=query,"));
            var request = mapper.readTree(input);
            var queries = mapper.convertValue(request.path("searches"), String[].class);
            assertEquals(List.of("PS5 Pro", "플립7 S급", "플립7 미개봉", "플립7", "아이폰 15 프로", "WH-1000XM6", "스위치2 본체"), List.of(queries));
            assertEquals(3, request.path("maxListingsPerSearch").asInt());
            var rows = mapper.createArrayNode();
            for (var query : queries) rows.addObject().put("query", query).put("status", "NOT_FOUND");
            if (url.getPath().contains("bunjang-listing-lookup")) {
                rows.addObject().put("query", "WH-1000XM6").put("status", "OK").put("listingStatus", "for_sale")
                        .put("availability", "available").put("title", "소니 WH-1000XM6 블랙")
                        .put("url", "https://m.bunjang.co.kr/products/105").put("price", 350_000);
            }
            return result(rows.toString());
        }, (url, cookies) -> daangnPage("[]"));
        var used = market(data, apify, clock);
        var ids = List.of("ps5-pro", "galaxy-z-flip7", "iphone-15-pro", "wh-1000xm6", "switch-2");
        var products = ids.stream().map(used::product).toList();

        assertEquals(ApifyUsedListings.RefreshResult.UPDATED, apify.refreshTracked(products));
        assertEquals(ApifyUsedListings.RefreshResult.NOT_DUE, apify.refreshTracked(products));
        assertEquals(2, calls.get());
        for (var product : products) assertEquals(3, apify.snapshot(product).sources().size());
        assertNull(used.product("wh-1000xm5"));
        assertNull(used.product("hot-toys-mms832"));
        assertEquals(350_000L, used.lookup(used.product("wh-1000xm6"), true).offers().getFirst().price());
        assertTrue(used.lookup(used.product("ps5-pro"), true).offers().isEmpty());
        assertEquals(1_100, apify.balance().weekly());
    }

    @Test
    void refreshesOnlyDaangnWhenTheAreasChangeOnTheSameDay(@TempDir Path directory) throws IOException {
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), mapper);
        var original = new ApifyUsedListings(mapper, data, clock, "test-apify-token", "392", "역삼1동", (url, authorization, input) -> {
            if (url.getPath().contains("bunjang-listing-lookup")) return result("""
                    [{"status":"OK","listingStatus":"for_sale","availability":"available","title":"플립7 S급","url":"https://m.bunjang.co.kr/products/100","price":665000}]
                    """);
            return result("[{\"status\":\"NOT_FOUND\"}]");
        }, (url, cookies) -> daangnPage("[]"));
        var product = market(data, original, clock).product("galaxy-z-flip7");
        assertEquals(ApifyUsedListings.RefreshResult.UPDATED, original.refreshTracked(List.of(product)));
        ObjectNode oldSnapshot = mapper.valueToTree(original.snapshot(product));
        oldSnapshot.remove("daangnPublic");
        data.write("used-apify-flip7.json", oldSnapshot);
        var calls = new AtomicInteger();
        var regions = ConcurrentHashMap.<String>newKeySet();
        var regional = new ApifyUsedListings(mapper, data, clock, "test-apify-token", "1559,1566,231", "장항2동,주엽1동,합정동",
                (url, authorization, input) -> {
                    throw new AssertionError("changing Daangn regions must not start a paid run");
                }, (url, cookies) -> {
                    calls.incrementAndGet();
                    assertEquals("www.daangn.com", url.getHost());
                    assertEquals("/kr/search/buy-sell/", url.getPath());
                    assertTrue(url.getQuery().contains("only_on_sale=true"));
                    var query = url.getQuery();
                    if (query.startsWith("in=")) {
                        regions.add(query.split("&")[0]);
                        if (query.startsWith("in=장항2동-1559") && query.contains("q=플립7 S급")) {
                            return new PublicPage.Response(503, "", null, null);
                        }
                        cookies.put(url, Map.of("Set-Cookie", List.of("search_region=fixture; Path=/")));
                        return new PublicPage.Response(301, "", "/kr/search/buy-sell/?q=%ED%95%A9%EC%A0%95&only_on_sale=true", null);
                    }
                    if (query.contains("q=합정 플립7")) {
                        regions.add("합정");
                    } else {
                        assertTrue(cookies.get(url, Map.of()).get("Cookie").contains("search_region=fixture"));
                    }
                    return daangnPage("""
                            [
                              {"status":"Ongoing","title":"갤럭시 플립7 512GB","content":"S급이고 자급제입니다.","href":"/kr/buy-sell/flip7-200/","price":"870000","region":{"name":"합정동"},"createdAt":"2026-12-22T05:00:00Z","boostedAt":"2026-12-22T06:00:00Z"},
                              {"status":"Ongoing","title":"플립7 미개봉","href":"/kr/buy-sell/flip7-201/","price":"650000","region":{"name":"당산동"}},
                              {"status":"Closed","title":"플립7 S급","href":"/kr/buy-sell/flip7-202/","price":"680000","region":{"name":"합정동"}},
                              {"status":"Ongoing","title":"플립7 미개봉급 아님","content":"미개봉은 아닙니다.","href":"/kr/buy-sell/flip7-203/","price":"600000","region":{"name":"합정동"}}
                            ]
                            """);
                });

        assertEquals(ApifyUsedListings.RefreshResult.UPDATED, regional.refreshTracked(List.of(product)));
        assertEquals(ApifyUsedListings.RefreshResult.NOT_DUE, regional.refreshTracked(List.of(product)));
        assertEquals(14, calls.get());
        assertEquals(Set.of("in=장항2동-1559", "in=주엽1동-1566", "합정"), regions);
        var saved = regional.snapshot(product);
        assertEquals("일산 장항2동·일산 주엽1동·마포 합정동", saved.regionName());
        assertTrue(saved.failed().contains(Market.DAANGN));
        assertTrue(regional.listingTrends(List.of(product), NOW).isEmpty());
        assertEquals(List.of("합정동"), saved.sources().get(Market.DAANGN).offers().stream().map(Offer::area).toList());
        assertEquals("S급", saved.sources().get(Market.DAANGN).offers().getFirst().condition());
        assertEquals(Instant.parse("2026-12-22T06:00:00Z"), saved.sources().get(Market.DAANGN).offers().getFirst().updatedAt());
        assertEquals(Instant.parse("2026-12-22T06:00:00Z"), saved.sources().get(Market.DAANGN).offers().getFirst().boostedAt());
        assertEquals(original.snapshot(product).sources().get(Market.BUNJANG), saved.sources().get(Market.BUNJANG));
        assertEquals(1_100, regional.balance().weekly());
    }

    private UsedMarket market(LocalData data, ApifyUsedListings apify, Clock clock) {
        var sources = new UsedListingSources(mapper, clock, "", "", "", "", false, false,
                (url, limit, accept, authorization) -> { throw new AssertionError("no background requests expected"); });
        return new UsedMarket(data, sources, apify, clock, true, false);
    }

    private static PublicPage.Response result(String body) {
        return new PublicPage.Response(201, body, null, null);
    }

    private static PublicPage.Response daangnPage(String articles) {
        var page = "<script>window.__remixContext = {\"state\":{\"loaderData\":{\"routes/_buy-sell-shell\":{\"buySellArticles\":"
                + articles + "}}}};</script>";
        return new PublicPage.Response(200, page, null, null);
    }
}
