package com.example.hotdeal;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TossSharelinksTests {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final String PUBLISHER = "550e8400-e29b-41d4-a716-446655440000";
    private static final URI TOKEN_API = URI.create("https://oauth2.cert.toss.im/token");
    private static final URI LINK_API = URI.create("https://sharelink.toss.im/openapi/links");

    @Test
    void routesMatchingOptionsToOwnLinksAndReusesIssuedLinks() {
        var calls = new ArrayList<URI>();
        var client = new TossSharelinks("sample+access", "sample&secret", PUBLISHER, CLOCK, MAPPER,
                (address, limit, contentType, authorization, body) -> {
                    calls.add(address);
                    if (TOKEN_API.equals(address)) {
                        assertEquals("application/x-www-form-urlencoded", contentType);
                        assertEquals("grant_type=client_credentials&client_id=sample%2Baccess&client_secret=sample%26secret"
                                + "&scope=sharelink%3Aread+sharelink%3Awrite", body);
                        return token();
                    }
                    assertEquals(LINK_API, address);
                    assertEquals("application/json", contentType);
                    assertEquals("Bearer sample.token", authorization);
                    var request = MAPPER.readTree(body);
                    assertEquals("PRODUCT", request.path("landingType").asText());
                    assertEquals(PUBLISHER, request.path("publisherId").asText());
                    return issued(PUBLISHER, request.path("tacaItemId").asLong());
                });
        var controller = controller(client, (address, limit, accept) -> {
            long optionId = Long.parseLong(address.getPath().substring("/toss/".length()));
            return detail(optionId);
        });

        var first = controller.tossPurchase("101", null);
        assertEquals(302, first.getStatusCode().value());
        assertEquals(URI.create("https://toss.im/_m/owned101"), first.getHeaders().getLocation());
        assertEquals(first.getHeaders().getLocation(), controller.tossPurchase("101", null).getHeaders().getLocation());
        assertEquals(URI.create("https://toss.im/_m/owned202"), controller.tossPurchase("202", null).getHeaders().getLocation());
        assertEquals(List.of(TOKEN_API, LINK_API, LINK_API), calls);
    }

    @Test
    void rejectsAnIssuedLinkForAnotherPublisherOrOption() {
        var otherPublisher = "d06ecb08-a24d-44c0-9040-02b31881db8e";
        var wrongPublisher = clientReturning(issued(otherPublisher, 101));
        var wrongOption = clientReturning(issued(PUBLISHER, 202));

        assertThrows(TossSharelinks.IssueFailure.class, () -> wrongPublisher.issue(101));
        assertThrows(TossSharelinks.IssueFailure.class, () -> wrongOption.issue(101));
    }

    @Test
    void requiresMatchingPublicOptionAndFullConfigurationBeforeIssuing() {
        TossSharelinks.Poster noPost = (address, limit, type, authorization, body) -> {
            throw new AssertionError("Unexpected link issuance");
        };
        var configured = new TossSharelinks("access", "secret", PUBLISHER, CLOCK, MAPPER, noPost);
        var incomplete = new TossSharelinks("access", "", "", CLOCK, MAPPER, noPost);
        var inactive = new TossSharelinks("", "", "", CLOCK, MAPPER, noPost);
        DealEvidence.PageReader pages = (address, limit, accept) -> detail(999);

        assertEquals(404, controller(configured, pages).tossPurchase("101", null).getStatusCode().value());
        assertEquals(503, controller(incomplete, pages).tossPurchase("101", null).getStatusCode().value());
        assertEquals(URI.create("https://toss.im/_m/sourceLink"),
                controller(inactive, pages).tossPurchase("101", null).getHeaders().getLocation());
    }

    @Test
    void sharesListedHistoryAndOnlyRedirectsToAnOwnedLinkOnThePublicHost() {
        var listing = """
                <h1>토스 특가</h1>
                <a href="/toss/101"><span>하루특가</span><h3>테스트 특가</h3><span>10,000원</span></a>
                """ + chunk("""
                {"href":"/toss/101","children":[{"endAt":"2026-12-21T15:00:00Z"}]}
                """);
        var history = """
                <h2>가격 이력</h2><table><tbody><tr><td>2026-12-21</td><td>10,000원</td></tr></tbody></table>
                """;
        var deals = new DealbagoTossDeals(CLOCK, MAPPER, true, (address, limit, accept) -> {
            if (DealbagoTossDeals.PAGE.equals(address)) return response(listing);
            assertEquals(URI.create("https://dealbago.com/toss/101"), address);
            return response(detail(101).body() + history);
        });
        deals.refresh();

        var configured = new HotdealController(null, null, null, null, null, deals, clientReturning(issued(PUBLISHER, 101)));
        assertEquals(URI.create("https://toss.im/_m/owned101"),
                configured.tossPurchase("101", true).getHeaders().getLocation());
        var publicHistory = configured.tossPriceHistory("101", true);
        assertEquals(200, publicHistory.getStatusCode().value());
        assertEquals(10000, publicHistory.getBody().records().getFirst().price());
        assertEquals(404, configured.tossPurchase("202", true).getStatusCode().value());
        assertEquals(404, configured.tossPriceHistory("202", true).getStatusCode().value());

        var inactive = new TossSharelinks("", "", "", CLOCK, MAPPER, (address, limit, type, auth, body) -> {
            throw new AssertionError("Unexpected link issuance");
        });
        var withoutOwnLinks = new HotdealController(null, null, null, null, null, deals, inactive);
        assertEquals(503, withoutOwnLinks.tossPurchase("101", true).getStatusCode().value());
    }

    private static TossSharelinks clientReturning(PublicPage.Response link) {
        return new TossSharelinks("access", "secret", PUBLISHER, CLOCK, MAPPER,
                (address, limit, type, authorization, body) -> TOKEN_API.equals(address) ? token() : link);
    }

    private static HotdealController controller(TossSharelinks sharelinks, DealEvidence.PageReader pages) {
        var deals = new DealbagoTossDeals(CLOCK, MAPPER, false, pages);
        return new HotdealController(null, null, null, null, null, deals, sharelinks);
    }

    private static PublicPage.Response token() {
        return response("""
                {"access_token":"sample.token","expires_in":3600,"token_type":"Bearer"}
                """);
    }

    private static PublicPage.Response issued(String publisher, long itemId) {
        return response("""
                {"resultType":"SUCCESS","success":{"publisherId":"%s","tacaItemId":%d,"shortUrl":"https://toss.im/_m/owned%d"}}
                """.formatted(publisher, itemId, itemId));
    }

    private static PublicPage.Response detail(long itemId) {
        return response("<a href=\"https://toss.im/_m/sourceLink\">토스에서 구매하기</a>"
                + chunk("{\"tacaItemId\":" + itemId + "}"));
    }

    private static String chunk(String data) {
        return "<script>self.__next_f.push(" + MAPPER.writeValueAsString(List.of(1, data)) + ")</script>";
    }

    private static PublicPage.Response response(String html) {
        return new PublicPage.Response(200, html, null, null);
    }
}
