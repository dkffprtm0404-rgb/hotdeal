package com.example.hotdeal;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Product;
import com.example.hotdeal.UsedMarket.State;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UsedListingSourcesTests {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T03:00:00Z"), ZoneOffset.UTC);
    private static final Product PRODUCT = new Product("ps5-pro", "플레이스테이션 5 프로", "게임기", "PS5 Pro",
            List.of("플스5프로"), List.of("거치대"));
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void showsApprovedListingsAndDistinguishesMissingSourcesFromEmptyResults() {
        var sources = new UsedListingSources(mapper, CLOCK, "https://feed.example.test/used", "test-token", "", "",
                (url, limit, accept, authorization) -> {
                    assertEquals("product=ps5-pro&q=PS5+Pro", url.getRawQuery());
                    assertEquals("Bearer test-token", authorization);
                    return json("""
                            {"checkedAt":"2026-12-17T02:59:00Z","markets":{"daangn":[
                              {"status":"SELLING","title":"플스5 프로 풀박스","price":1200000,"url":"https://www.daangn.com/kr/buy-sell/ps5-pro-abc123/?ref=share"},
                              {"status":"SELLING","title":"플스5 프로 풀박스","price":1200000,"url":"https://daangn.com/kr/buy-sell/ps5-pro-abc123"},
                              {"status":"SOLD","title":"PS5 Pro 판매완료","price":1,"url":"https://www.daangn.com/kr/buy-sell/sold-abc456/"},
                              {"status":"SELLING","title":"PS5 Pro 거치대","price":2,"url":"https://www.daangn.com/kr/buy-sell/accessory-abc789/"},
                              {"status":"SELLING","title":"PS5 Pro 팝니다","price":3,"url":"https://example.test/kr/buy-sell/redirect/"}
                            ],"joongna":[]}}
                            """);
                }).load(PRODUCT);
        var daangn = sources.getFirst();
        assertEquals(Market.DAANGN, daangn.market());
        assertEquals(State.READY, daangn.state());
        assertEquals(1, daangn.offers().size());
        assertEquals(1200000, daangn.offers().getFirst().price());
        assertEquals("https://www.daangn.com/kr/buy-sell/ps5-pro-abc123/", daangn.offers().getFirst().url());
        assertEquals(State.DISCONNECTED, sources.get(1).state());
        assertEquals(State.READY, sources.get(2).state());
        assertTrue(sources.get(2).offers().isEmpty());
    }

    @Test
    void usesThePartnerSearchContractAndAnIssuedAtSignature() throws Exception {
        var sources = new UsedListingSources(mapper, CLOCK, "", "", "partner-id", "partner-secret",
                (url, limit, accept, authorization) -> {
                    assertEquals("openapi.bunjang.co.kr", url.getHost());
                    assertEquals("/api/v1/products", url.getPath());
                    assertTrue(url.getRawQuery().contains("q=PS5+Pro"));
                    return verifyPartnerResponse(authorization);
                }).load(PRODUCT);
        assertNull(sources.getFirst().checkedAt());
        var bunjang = sources.get(1);
        assertEquals(Market.BUNJANG, bunjang.market());
        assertEquals(CLOCK.instant(), bunjang.checkedAt());
        assertEquals(1, bunjang.offers().size());
        assertEquals(1300000, bunjang.offers().getFirst().price());
        assertEquals("https://m.bunjang.co.kr/products/42", bunjang.offers().getFirst().url());
        assertEquals("사용감 없음", bunjang.offers().getFirst().condition());
    }

    @Test
    void reportsAnInvalidFeedAsUnavailableWithoutMakingARequest() {
        var sources = new UsedListingSources(mapper, CLOCK, "http://feed.example.test/used", "test-token", "", "",
                (url, limit, accept, authorization) -> { throw new AssertionError("insecure feed was called"); }).load(PRODUCT);
        assertTrue(sources.stream().allMatch(source -> source.state() == State.UNAVAILABLE && source.offers().isEmpty()));
    }

    @Test
    void readsOnlyThePublishedSellingSampleAndKeepsOriginalMarketplaceLinks() {
        var product = new Product(PRODUCT.id(), PRODUCT.name(), PRODUCT.kind(), PRODUCT.query(),
                PRODUCT.aliases(), PRODUCT.exclude(), "플스5-프로", null);
        var sources = new UsedListingSources(mapper, CLOCK, "", "", "", "", (url, limit, accept, authorization) -> {
            assertEquals("zariyo.net", url.getHost());
            assertEquals("/used/price/플스5-프로", url.getPath());
            assertEquals("text/html", accept);
            assertNull(authorization);
            return new PublicPage.Response(200, """
                    <p>2026-12-16 기준</p>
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
        }).load(product);

        assertTrue(sources.stream().allMatch(source -> source.ready() && source.offers().size() == 1));
        assertEquals("12월 16일 기준", sources.getFirst().checkedLabel());
        var daangn = sources.getFirst().offers().getFirst();
        assertEquals("PS5 Pro & 패드", daangn.title());
        assertEquals(1190000, daangn.price());
        assertEquals("12월 15일", daangn.postedLabel());
        assertEquals("https://www.daangn.com/kr/buy-sell/ps5-pro-abc123/", daangn.url());
        assertEquals("https://m.bunjang.co.kr/products/42", sources.get(1).offers().getFirst().url());
        assertEquals("https://web.joongna.com/product/123456", sources.get(2).offers().getFirst().url());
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
                  {"pid":42,"name":"PS5 Pro 팝니다","price":1300000,"saleStatus":"SELLING","condition":"LIKE_NEW","createdAt":"2026-12-15T03:00:00Z"},
                  {"pid":43,"name":"PS5 Pro 예약 중","price":2,"saleStatus":"RESERVED"},
                  {"pid":44,"name":"PS5 Pro 삽니다","price":3,"saleStatus":"SELLING"}
                ]}
                """);
    }

    private static PublicPage.Response json(String body) {
        return new PublicPage.Response(200, body, null, null);
    }
}
