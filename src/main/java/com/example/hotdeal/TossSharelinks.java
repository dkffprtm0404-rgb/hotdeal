package com.example.hotdeal;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class TossSharelinks {

    private static final URI TOKEN_URL = URI.create("https://oauth2.cert.toss.im/token");
    private static final URI LINK_URL = URI.create("https://sharelink.toss.im/openapi/links");
    private static final int RESPONSE_BYTES = 32_768;
    private static final int MAX_CACHED_LINKS = 512;

    @FunctionalInterface
    interface Poster {
        PublicPage.Response post(URI address, int maxBytes, String contentType, String authorization, String body)
                throws IOException;
    }

    static class IssueFailure extends IOException {
        IssueFailure(String message) {
            super(message);
        }
    }

    private record Token(String value, Instant refreshAt) {}

    private final String accessKey;
    private final String secretKey;
    private final String publisherId;
    private final Clock clock;
    private final JsonMapper mapper;
    private final Poster requests;
    private final LinkedHashMap<Long, URI> links = new LinkedHashMap<>(16, .75f, true);
    private Token token;

    @Autowired
    TossSharelinks(@Value("${hotdeal.toss.sharelink.access-key:}") String accessKey,
                   @Value("${hotdeal.toss.sharelink.secret-key:}") String secretKey,
                   @Value("${hotdeal.toss.sharelink.publisher-id:}") String publisherId,
                   Clock clock, JsonMapper mapper) {
        this(accessKey, secretKey, publisherId, clock, mapper, PublicPage::post);
    }

    TossSharelinks(String accessKey, String secretKey, String publisherId, Clock clock, JsonMapper mapper,
                   Poster requests) {
        this.accessKey = accessKey.strip();
        this.secretKey = secretKey.strip();
        this.publisherId = publisherId.strip();
        this.clock = clock;
        this.mapper = mapper;
        this.requests = requests;
    }

    boolean requested() {
        return !accessKey.isEmpty() || !secretKey.isEmpty() || !publisherId.isEmpty();
    }

    boolean configured() {
        return !accessKey.isEmpty() && !secretKey.isEmpty()
                && publisherId.matches("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    synchronized URI issue(long itemId) throws IOException {
        if (!configured()) throw new IssueFailure("쉐어링크 API 키와 회원 연동 ID를 확인해 주세요.");
        var existing = links.get(itemId);
        if (existing != null) return existing;

        var body = mapper.writeValueAsString(Map.of(
                "landingType", "PRODUCT", "tacaItemId", itemId, "publisherId", publisherId));
        var response = requests.post(LINK_URL, RESPONSE_BYTES, "application/json", "Bearer " + accessToken(), body);
        if (response.status() == HttpURLConnection.HTTP_UNAUTHORIZED) token = null;
        var result = json(response);
        if (!"SUCCESS".equals(result.path("resultType").asText())) {
            var code = result.path("error").path("errorCode").asText();
            if ("SHARELINK_OPENAPI_ACCESS_DENIED".equals(code)) {
                throw new IssueFailure("쉐어링크 연동 화면의 출발지 IP와 회원 연동 ID를 확인해 주세요.");
            }
            throw new IssueFailure("토스가 이 상품의 쉐어링크 발급을 거절했습니다. 연동 정보와 상품 상태를 확인해 주세요.");
        }
        var link = result.path("success");
        var address = link.path("shortUrl").asText();
        if (link.path("tacaItemId").asLong() != itemId
                || !publisherId.equalsIgnoreCase(link.path("publisherId").asText())
                || !DealbagoTossDeals.isTossSharelink(address)) {
            throw new IssueFailure("발급된 쉐어링크의 상품 옵션 또는 계정을 확인할 수 없습니다.");
        }
        var url = URI.create(address);
        links.put(itemId, url);
        if (links.size() > MAX_CACHED_LINKS) links.pollFirstEntry();
        return url;
    }

    private String accessToken() throws IOException {
        var now = clock.instant();
        if (token != null && now.isBefore(token.refreshAt())) return token.value();
        var body = "grant_type=client_credentials&client_id=" + encode(accessKey)
                + "&client_secret=" + encode(secretKey) + "&scope=" + encode("sharelink:read sharelink:write");
        var result = json(requests.post(TOKEN_URL, RESPONSE_BYTES, "application/x-www-form-urlencoded", null, body));
        var value = result.path("access_token").asText();
        var seconds = result.path("expires_in").asInt(0);
        if (seconds <= 0 || !value.matches("[A-Za-z0-9._~+/=-]+")) {
            throw new IssueFailure("토스 쉐어링크 인증 응답을 확인할 수 없습니다.");
        }
        token = new Token(value, now.plusSeconds(Math.max(1L, seconds - 30L)));
        return token.value();
    }

    private JsonNode json(PublicPage.Response response) throws IOException {
        if (response.status() != HttpURLConnection.HTTP_OK) {
            throw switch (response.status()) {
                case 400, 401, 403 -> new IssueFailure("쉐어링크 API 키, 회원 연동 ID와 출발지 IP 등록을 확인해 주세요.");
                case 429 -> new IssueFailure("쉐어링크 호출 한도에 도달했습니다. 잠시 뒤 다시 시도해 주세요.");
                default -> new IssueFailure("토스 쉐어링크 서버에 연결하지 못했습니다. 잠시 뒤 다시 시도해 주세요.");
            };
        }
        try {
            var result = mapper.readTree(response.body());
            if (result != null && result.isObject()) return result;
        } catch (JacksonException failure) {
            // Do not include the raw response, which can contain an access token.
        }
        throw new IssueFailure("토스 쉐어링크 응답을 읽을 수 없습니다.");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
