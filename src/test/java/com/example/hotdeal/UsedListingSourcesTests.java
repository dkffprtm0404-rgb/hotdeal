package com.example.hotdeal;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Product;
import com.example.hotdeal.UsedMarket.State;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UsedListingSourcesTests {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T03:00:00Z"), ZoneOffset.UTC);
    private static final Product PRODUCT = new Product("ps5-pro", "플레이스테이션 5 프로", "게임기", "PS5 Pro",
            List.of("플스5프로"), List.of("거치대"));
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void showsOnlyHighGradeFlip7PhonesFromThePublishedSampleAndFeed(@TempDir Path dataDir) {
        var sources = new UsedListingSources(mapper, CLOCK, "https://feed.example.test/used", "", "", "", true, true,
                (url, limit, accept, authorization) -> {
                    if (url.getHost().equals("zariyo.net")) {
                        assertEquals("/used/price/갤럭시-z플립-7", url.getPath());
                        return new PublicPage.Response(200, """
                                <p>2026-12-17 기준</p>
                                <h2>지금 판매 중인 매물</h2><div><ul class="items">
                                <li><span class="t"><a href="https://www.daangn.com/kr/buy-sell/flip7-1/">갤럭시 Z 플립7 S+급</a></span><span class="p">690,000원</span><span class="m">당근 · 12/17</span></li>
                                <li><span class="t"><a href="https://www.daangn.com/kr/buy-sell/flip7-case/">플립7 SM-F766N 미개봉 케이스</a></span><span class="p">20,000원</span><span class="m">당근 · 12/17</span></li>
                                <li><span class="t"><a href="https://web.joongna.com/product/2">갤럭시Z플립7 256G 미개봉자급제(케이스,유리)</a></span><span class="p">990,000원</span><span class="m">중고나라 · 12/17</span></li>
                                <li><span class="t"><a href="https://web.joongna.com/product/3">갤럭시 Z 플립7 FE 미개봉</a></span><span class="p">590,000원</span><span class="m">중고나라 · 12/17</span></li>
                                <li><span class="t"><a href="https://web.joongna.com/product/4">플립7 미개봉급이 아님</a></span><span class="p">620,000원</span><span class="m">중고나라 · 12/17</span></li>
                                </ul></div>
                                <h2>기간별 판매완료 가격</h2><div><table>
                                <tr><td>최근 7일</td><td>15건</td><td>550,000원</td></tr>
                                </table></div>
                                """, null, null);
                    }
                    assertEquals("feed.example.test", url.getHost());
                    assertEquals("product=galaxy-z-flip7&q=플립7", url.getQuery());
                    return json("""
                            {"checkedAt":"2026-12-17T02:59:00Z","markets":{"bunjang":[
                              {"status":"SELLING","title":"Galaxy Z Flip7 512GB","price":750000,"url":"https://m.bunjang.co.kr/products/5","condition":"LIKE_NEW"},
                              {"status":"SELLING","title":"플립7 공기계","price":600000,"url":"https://m.bunjang.co.kr/products/6","condition":"LIGHTLY_USED"}
                            ]}}
                            """);
                });
        var localData = new LocalData(dataDir.toString(), mapper);
        var apify = new ApifyUsedListings(mapper, localData, CLOCK, new MockEnvironment().withProperty("hotdeal.used.apify-token", ""),
                "392", "역삼1동");
        var used = new UsedMarket(localData, sources, apify, CLOCK, true, false);
        var flip7 = used.product("galaxy-z-flip7");
        var summary = used.summaries("Z Flip 7", "전자기기", true).getFirst();
        var snapshot = used.lookup(flip7, true);

        assertEquals(flip7, summary.product());
        assertEquals(690_000L, summary.lowest());
        assertEquals(3, summary.count());
        assertEquals(List.of("https://www.daangn.com/kr/buy-sell/flip7-1/", "https://m.bunjang.co.kr/products/5",
                "https://web.joongna.com/product/2"), snapshot.offers().stream().map(Offer::url).toList());
        assertNull(snapshot.recentSale());
    }

    @Test
    void showsApprovedListingsAndDistinguishesMissingSourcesFromEmptyResults() {
        var feed = new UsedListingSources(mapper, CLOCK, "https://feed.example.test/used", "test-token", "", "",
                (url, limit, accept, authorization) -> {
                    assertEquals("product=ps5-pro&q=PS5+Pro", url.getRawQuery());
                    assertEquals("Bearer test-token", authorization);
                    return json("""
                            {"checkedAt":"2026-12-17T02:59:00Z","markets":{"daangn":[
                              {"status":"SELLING","title":"플스5 프로 풀박스","price":1200000,"url":"https://www.daangn.com/kr/buy-sell/ps5-pro-abc123/?ref=share","postedAt":"2026-12-15T11:00:00Z","updatedAt":"2026-12-17T02:48:00Z"},
                              {"status":"SELLING","title":"플스5 프로 풀박스","price":1200000,"url":"https://daangn.com/kr/buy-sell/ps5-pro-abc123"},
                              {"status":"SOLD","title":"PS5 Pro 판매완료","price":1,"url":"https://www.daangn.com/kr/buy-sell/sold-abc456/"},
                              {"status":"SELLING","title":"PS5 Pro 거치대","price":2,"url":"https://www.daangn.com/kr/buy-sell/accessory-abc789/"},
                              {"status":"SELLING","title":"PS5 Pro 팝니다","price":3,"url":"https://example.test/kr/buy-sell/redirect/"}
                            ],"joongna":[]}}
                            """);
                });
        var sources = feed.withPublishedPrices(PRODUCT, feed.loadLive(PRODUCT)).sources();
        var daangn = sources.getFirst();
        assertEquals(Market.DAANGN, daangn.market());
        assertEquals(State.READY, daangn.state());
        assertEquals(1, daangn.offers().size());
        var offer = daangn.offers().getFirst();
        assertEquals(1200000, offer.price());
        assertEquals("https://www.daangn.com/kr/buy-sell/ps5-pro-abc123/", offer.url());
        assertFalse(offer.postedWithinDay(CLOCK.instant()));
        assertTrue(offer.updatedWithinDay(CLOCK.instant()));
        assertEquals("12분 전 갱신", offer.latestLabel(CLOCK.instant()));
        assertEquals("12분 전 갱신 · 12월 17일 11:48", offer.detailDateLabel(CLOCK.instant()));
        assertEquals("2026-12-17T02:48:00Z", offer.dateTime());
        assertEquals(State.DISCONNECTED, sources.get(1).state());
        assertEquals(State.READY, sources.get(2).state());
        assertTrue(sources.get(2).offers().isEmpty());
    }

    @Test
    void usesThePartnerSearchContractAndAnIssuedAtSignature() throws Exception {
        var feed = new UsedListingSources(mapper, CLOCK, "", "", "partner-id", "partner-secret",
                (url, limit, accept, authorization) -> {
                    assertEquals("openapi.bunjang.co.kr", url.getHost());
                    assertEquals("/api/v1/products", url.getPath());
                    assertTrue(url.getRawQuery().contains("q=PS5+Pro"));
                    return verifyPartnerResponse(authorization);
                });
        var sources = feed.withPublishedPrices(PRODUCT, feed.loadLive(PRODUCT)).sources();
        assertNull(sources.getFirst().checkedAt());
        var bunjang = sources.get(1);
        assertEquals(Market.BUNJANG, bunjang.market());
        assertEquals(CLOCK.instant(), bunjang.checkedAt());
        assertEquals(1, bunjang.offers().size());
        assertEquals(1300000, bunjang.offers().getFirst().price());
        assertEquals("https://m.bunjang.co.kr/products/42", bunjang.offers().getFirst().url());
        assertEquals("사용감 없음", bunjang.offers().getFirst().condition());
        assertEquals(Instant.parse("2026-12-17T02:50:00Z"), bunjang.offers().getFirst().updatedAt());
        assertEquals(Instant.parse("2026-12-15T03:00:00Z"), bunjang.offers().getFirst().postedAt());
    }

    @Test
    void reportsAnInvalidFeedAsUnavailableWithoutMakingARequest() {
        var sources = new UsedListingSources(mapper, CLOCK, "http://feed.example.test/used", "test-token", "", "",
                (url, limit, accept, authorization) -> { throw new AssertionError("insecure feed was called"); }).loadLive(PRODUCT);
        assertEquals(3, sources.size());
        assertTrue(sources.values().stream().allMatch(source -> source.state() == State.UNAVAILABLE && source.offers().isEmpty()));
    }

    @Test
    void readsOnlyThePublishedSellingSampleAndKeepsOriginalMarketplaceLinks() {
        var product = new Product(PRODUCT.id(), PRODUCT.name(), PRODUCT.kind(), PRODUCT.query(),
                PRODUCT.aliases(), PRODUCT.exclude(), "플스5-프로", null, null);
        var feed = new UsedListingSources(mapper, CLOCK, "", "", "", "", (url, limit, accept, authorization) -> {
            assertEquals("zariyo.net", url.getHost());
            assertEquals("/used/price/플스5-프로", url.getPath());
            assertEquals("text/html", accept);
            assertNull(authorization);
            return new PublicPage.Response(200, """
                    <p>2026-12-16 기준</p>
                    <div class="tile"><h3>팔린 가격 · 최근 30일 판매완료 중앙값</h3>
                    <div class="big">1,485,000원</div><div class="rng">보통 1,400,000원 ~ 1,650,000원<br>76건 중 상·하위 10%를 뺀 62건으로 계산</div></div>
                    <h2>기간별 판매완료 가격</h2><div class="box"><table>
                    <tr><td>최근 7일</td><td class="n">12건</td><td class="n">1,450,000원</td><td class="n">1,306,250원 ~ 1,650,000원</td></tr>
                    </table></div>
                    <h2>최근 판매완료된 플스5 프로</h2><div class="box"><ul class="items">
                      <li><span class="t"><a href="https://m.bunjang.co.kr/products/1">PS5 Pro 판매완료</a></span><span class="p">1원</span><span class="m">번개장터 · 12/11</span></li>
                    </ul></div>
                    <h2>지금 판매중인 플스5 프로 호가 분포</h2><div class="box"><svg></svg></div>
                    <h2>지금 판매중인 플스5 프로</h2><div class="box"><ul class="items">
                      <li><span class="t"><a href="https://daangn.com/kr/buy-sell/ps5-pro-abc123/?ref=sample&amp;count=1">PS5 Pro &amp; 패드</a></span><span class="p">1,190,000원</span><span class="m">당근 · 12/15</span></li>
                      <li><span class="t"><a href="https://m.bunjang.co.kr/products/42">PS5 Pro 풀박스</a></span><span class="p">1,300,000원</span><span class="m">번개장터 · 12/16</span></li>
                      <li><span class="t"><a href="https://web.joongna.com/product/123456">플스5 프로 팝니다</a></span><span class="p">1,200,000원</span><span class="m">중고나라 · 12/14</span></li>
                      <li><span class="t"><a href="https://web.joongna.com/product/123457">플스5 프로 + 디스크</a></span><span class="p">500,000원</span><span class="m">중고나라 · 12/16</span></li>
                      <li><span class="t"><a href="https://daangn.com/kr/buy-sell/ps5-pro-stand/">PS5 Pro 거치대</a></span><span class="p">2,000원</span><span class="m">당근 · 12/16</span></li>
                      <li><span class="t"><a href="https://example.test/products/42">PS5 Pro 단품</a></span><span class="p">3원</span><span class="m">번개장터 · 12/16</span></li>
                    </ul></div>
                    """, null, null);
        });
        var result = feed.withPublishedPrices(product, Map.of());

        var recentSale = result.recentSale();
        assertEquals(1_450_000, recentSale.price());
        assertEquals(7, recentSale.days());
        assertEquals(12, recentSale.count());
        assertEquals("최근 판매가보다 50,000원 싸요", recentSale.differenceLabel(1_400_000));
        assertEquals("최근 판매가와 같아요", recentSale.differenceLabel(1_450_000));
        assertEquals("최근 판매가보다 100,000원 비싸요", recentSale.differenceLabel(1_550_000));
        var sources = result.sources();
        assertTrue(sources.stream().allMatch(source -> source.ready() && source.offers().size() == 1));
        assertEquals("12월 16일 기준", sources.getFirst().checkedLabel());
        var daangn = sources.getFirst().offers().getFirst();
        assertEquals("PS5 Pro & 패드", daangn.title());
        assertEquals(1190000, daangn.price());
        assertEquals("12월 15일", daangn.postedLabel());
        assertEquals("2026-12-15", daangn.dateTime());
        assertNull(daangn.updatedAt());
        assertFalse(daangn.updatedWithinDay(CLOCK.instant()));
        assertEquals("https://www.daangn.com/kr/buy-sell/ps5-pro-abc123/", daangn.url());
        assertEquals("https://m.bunjang.co.kr/products/42", sources.get(1).offers().getFirst().url());
        assertEquals("https://web.joongna.com/product/123456", sources.get(2).offers().getFirst().url());
    }

    @Test
    void keepsTheMonthlySaleBenchmarkWhenThereIsNoActiveSample() {
        var product = new Product(PRODUCT.id(), PRODUCT.name(), PRODUCT.kind(), PRODUCT.query(),
                PRODUCT.aliases(), PRODUCT.exclude(), "플스5-프로", null, null);
        var result = new UsedListingSources(mapper, CLOCK, "", "", "", "", (url, limit, accept, authorization) ->
                new PublicPage.Response(200, """
                        <p>2026-12-16 기준</p>
                        <h2>기간별 판매완료 가격</h2><div class="box"><table>
                        <tr><td>최근 7일</td><td class="n">0건</td><td class="n">-</td><td class="n">-</td></tr>
                        </table></div>
                        <div class="tile"><h3>팔린 가격 · 최근 30일 판매완료 중앙값</h3>
                        <div class="big">1,485,000원</div><div class="rng">보통 1,400,000원 ~ 1,650,000원<br>76건 중 상·하위 10%를 뺀 62건으로 계산</div></div>
                        """, null, null)).withPublishedPrices(product, Map.of());
        assertEquals(1_485_000, result.recentSale().price());
        assertEquals(30, result.recentSale().days());
        assertEquals(76, result.recentSale().count());
        assertTrue(result.sources().stream().allMatch(source -> source.offers().isEmpty()));
    }

    @Test
    void keepsDateOnlyListingsOutOfTheWindowWhenTheirDayOverlapsItsStart() {
        var now = CLOCK.instant();
        var today = LocalDate.of(2026, 12, 17).atStartOfDay(UsedMarket.SEOUL).toInstant();
        var yesterday = today.minus(Duration.ofDays(1));
        var exact = new Offer(Market.JOONGNA, "PS5 Pro", 1_200_000, "", "", now.minus(Duration.ofMinutes(22)));
        var ambiguous = new Offer(Market.JOONGNA, "PS5 Pro", 1_200_000, "", "", yesterday, true);
        var dateOnly = new Offer(Market.JOONGNA, "PS5 Pro", 1_200_000, "", "", today, true);

        assertTrue(exact.postedWithinDay(now));
        assertEquals("새 매물 22분 전", exact.latestLabel(now));
        assertEquals("12월 17일 11:38", exact.postedLabel());
        assertFalse(exact.updatedWithinDay(now));
        assertFalse(ambiguous.postedWithinDay(now));
        assertEquals("1일 전 · 12월 16일", ambiguous.detailDateLabel(now));
        assertTrue(dateOnly.postedWithinDay(now));
        assertFalse(dateOnly.updatedWithinDay(now));
        assertEquals("최근 등록 오늘", dateOnly.latestLabel(now));
    }

    @Test
    void usesOnlyValidMarketplaceUpdateTimesInTheRollingWindow() {
        var feed = new UsedListingSources(mapper, CLOCK, "https://feed.example.test/used", "", "", "",
                (url, limit, accept, authorization) -> {
                    assertNull(authorization);
                    return json("""
                            {"checkedAt":"2026-12-17T02:59:00Z","markets":{"joongna":[
                              {"status":"SELLING","title":"PS5 Pro 본체 24시간","price":1200000,"url":"https://web.joongna.com/product/1","updatedAt":"2026-12-16T03:00:00Z"},
                              {"status":"SELLING","title":"PS5 Pro 본체 24시간 초과","price":1200000,"url":"https://web.joongna.com/product/2","updatedAt":"2026-12-16T02:59:59Z"},
                              {"status":"SELLING","title":"PS5 Pro 본체 조회 이후 갱신","price":1200000,"url":"https://web.joongna.com/product/3","updatedAt":"2026-12-17T02:59:01Z"},
                              {"status":"SELLING","title":"PS5 Pro 본체 게시 이전 갱신","price":1200000,"url":"https://web.joongna.com/product/4","postedAt":"2026-12-17T02:50:00Z","updatedAt":"2026-12-17T02:49:00Z"}
                            ]}}
                            """);
                });
        var offers = feed.loadLive(PRODUCT).get(Market.JOONGNA).offers();
        assertEquals(List.of("https://web.joongna.com/product/1"), offers.stream()
                .filter(offer -> offer.updatedWithinDay(CLOCK.instant())).map(Offer::url).toList());
        assertEquals("https://web.joongna.com/product/1", offers.stream().min(UsedMarket.LATEST_FIRST).orElseThrow().url());
        assertEquals("24시간 전 갱신", offers.getFirst().latestLabel(CLOCK.instant()));
        assertNull(offers.get(2).updatedAt());
        assertNull(offers.get(3).updatedAt());
    }

    @Test
    void acceptsOnlyExplicitBoostsAfterRegistrationAndBeforeLookup() {
        var feed = new UsedListingSources(mapper, CLOCK, "https://feed.example.test/used", "", "", "",
                (url, limit, accept, authorization) -> json("""
                        {"checkedAt":"2026-12-17T02:59:00Z","markets":{"joongna":[
                          {"status":"SELLING","title":"PS5 Pro 본체","price":1200000,"url":"https://web.joongna.com/product/11","postedAt":"2026-12-15T03:00:00Z","boostedAt":"2026-12-17T02:45:00Z"},
                          {"status":"SELLING","title":"PS5 Pro 본체","price":1200000,"url":"https://web.joongna.com/product/12","postedAt":"2026-12-17T02:40:00Z","boostedAt":"2026-12-17T02:40:00Z"},
                          {"status":"SELLING","title":"PS5 Pro 본체","price":1200000,"url":"https://web.joongna.com/product/13","boostedAt":"2026-12-17T03:00:00Z"},
                          {"status":"SELLING","title":"PS5 Pro 본체","price":1200000,"url":"https://web.joongna.com/product/14","updatedAt":"2026-12-17T02:40:00Z"}
                        ]}}
                        """));
        var offers = feed.loadLive(PRODUCT).get(Market.JOONGNA).offers();
        assertEquals(List.of("https://web.joongna.com/product/11"), offers.stream()
                .filter(offer -> UsedMarket.ListingPeriod.BOOSTED.includes(offer, CLOCK.instant())).map(Offer::url).toList());
        assertEquals(List.of("https://web.joongna.com/product/12"), offers.stream()
                .filter(offer -> UsedMarket.ListingPeriod.NEW.includes(offer, CLOCK.instant())).map(Offer::url).toList());
    }

    @Test
    void readsLatestJoongnaUpdatesWithoutAKeyAndKeepsThemLocal(@TempDir Path dataDir) {
        var data = """
                6:["$","$L20",null,{"state":{"queries":[{"queryKey":["postSearchProduct",{"sort":"RECENT_SORT"}],
                "state":{"data":{"data":{"items":[
                  {"seq":1,"title":"PS5 Pro 본체","price":1400000,"platformType":1,"state":0,"objectType":"product","sortDate":"2026-12-17 11:48:00"},
                  {"seq":1,"title":"PS5 Pro 본체 중복","price":1300000,"platformType":1,"state":0,"objectType":"product","sortDate":"2026-12-17 11:40:00"},
                  {"seq":2,"title":"PS5 Pro 2TB","price":1500000,"platformType":1,"state":0,"objectType":"product","sortDate":"2026-12-16 11:59:59"},
                  {"seq":3,"title":"플스5프로 2TB","price":1550000,"platformType":1,"state":0,"objectType":"product","sortDate":"2026-12-17 09:00:00"},
                  {"seq":4,"title":"PS5 Pro 부품","price":120000,"platformType":1,"state":0,"objectType":"product","sortDate":"2026-12-17 11:52:00"},
                  {"seq":5,"title":"PS5 Pro 정품 디스크 드라이브","price":1400000,"platformType":1,"state":0,"objectType":"product","sortDate":"2026-12-17 11:55:00"},
                  {"seq":6,"title":"PS5 Pro 판매완료","price":1350000,"platformType":1,"state":2,"objectType":"product","sortDate":"2026-12-17 11:56:00"},
                  {"seq":7,"title":"PS5 Pro 시각 오류","price":1400000,"platformType":1,"state":0,"objectType":"product","sortDate":"2026-12-17 12:01:00"},
                  {"seq":8,"title":"PS5 Pro 카페","price":1400000,"platformType":2,"state":0,"objectType":"product","sortDate":"2026-12-17 11:58:00"}
                ]}}}}]}}]
                """.lines().map(String::strip).reduce("", (left, right) -> left + right) + "\n";
        var split = data.indexOf("sortDate") + 4;
        var html = flightChunk(data.substring(0, split)) + flightChunk(data.substring(split));
        var requests = new AtomicInteger();
        var sources = new UsedListingSources(mapper, CLOCK, "", "", "", "", false, true,
                (url, limit, accept, authorization) -> {
                    assertEquals(UsedListingSources.JOONGNA_LATEST_PAGE, url.toString());
                    assertEquals("text/html", accept);
                    assertNull(authorization);
                    requests.incrementAndGet();
                    return new PublicPage.Response(200, html, null, null);
                });
        var localData = new LocalData(dataDir.toString(), mapper);
        var apify = new ApifyUsedListings(mapper, localData, CLOCK, new MockEnvironment().withProperty("hotdeal.used.apify-token", ""),
                "392", "역삼1동");
        var used = new UsedMarket(localData, sources, apify, CLOCK, true, false);
        var ps5 = used.product("ps5-pro");
        assertTrue(used.lookup(ps5, false).offers().isEmpty());
        assertEquals(0, requests.get());

        var snapshot = used.lookup(ps5, true);
        assertEquals(3, snapshot.offers().size());
        var recent = snapshot.offers().stream().filter(offer -> offer.updatedWithinDay(CLOCK.instant())).toList();
        assertEquals(List.of("https://web.joongna.com/product/1", "https://web.joongna.com/product/3"),
                recent.stream().map(Offer::url).toList());
        assertEquals(1_400_000, recent.getFirst().price());
        assertEquals("12분 전 갱신", recent.getFirst().latestLabel(CLOCK.instant()));
        assertNull(recent.getFirst().postedAt());
        assertEquals(CLOCK.instant(), snapshot.joongnaLatest().checkedAt());
        assertEquals(180_000, used.refreshMillis(ps5, true));
        assertEquals(0, used.refreshMillis(ps5, false));
        assertTrue(used.lookup(ps5, false).offers().isEmpty());
        assertTrue(used.lookup(used.product("switch-2"), true).offers().isEmpty());
        assertEquals(snapshot, used.lookup(ps5, true));
        assertEquals(1, requests.get());
    }

    private String flightChunk(String data) {
        return "<script>self.__next_f.push(" + mapper.writeValueAsString(List.of(1, data)) + ")</script>";
    }

    private PublicPage.Response verifyPartnerResponse(String authorization) {
        assertTrue(authorization.startsWith("Bearer "));
        var parts = authorization.substring("Bearer ".length()).split("\\.");
        assertEquals(3, parts.length);
        var decoder = Base64.getUrlDecoder();
        var claims = mapper.readTree(decoder.decode(parts[1]));
        assertEquals("partner-id", claims.path("accessKey").asText());
        assertEquals(CLOCK.instant().getEpochSecond(), claims.path("iat").asLong());
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec("partner-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            assertArrayEquals(mac.doFinal((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8)), decoder.decode(parts[2]));
        } catch (java.security.GeneralSecurityException error) {
            throw new AssertionError(error);
        }
        return json("""
                {"data":[
                  {"pid":42,"name":"PS5 Pro 팝니다","price":1300000,"saleStatus":"SELLING","condition":"LIKE_NEW","createdAt":"2026-12-15T03:00:00Z","updatedAt":"2026-12-17T02:50:00Z"},
                  {"pid":43,"name":"PS5 Pro 예약 중","price":2,"saleStatus":"RESERVED"},
                  {"pid":44,"name":"PS5 Pro 삽니다","price":3,"saleStatus":"SELLING"}
                ]}
                """);
    }

    private static PublicPage.Response json(String body) {
        return new PublicPage.Response(200, body, null, null);
    }
}
