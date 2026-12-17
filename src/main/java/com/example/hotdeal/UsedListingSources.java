package com.example.hotdeal;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Product;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;

@Component
class UsedListingSources {
    private static final String BUNJANG_SEARCH = "https://openapi.bunjang.co.kr/api/v1/products?size=40&sort=score&q=";
    private static final String ZARIYO_PRICE = "https://zariyo.net/used/price/";
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();
    private static final Pattern PRICE_SLUG = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}-]{0,79}");
    private static final Pattern PUBLISHED_ON = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})\\s*기준");
    private static final Pattern SAMPLE_LIST = Pattern.compile(
            "<h2[^>]*>\\s*지금\\s+판매\\s*중인[^<]+</h2>\\s*<div[^>]*>\\s*<ul class=\"items\">(.*?)</ul>", Pattern.DOTALL);
    private static final Pattern SAMPLE_ROW = Pattern.compile(
            "<li>\\s*<span class=\"t\">\\s*<a href=\"([^\"]+)\"[^>]*>([^<]*)</a>\\s*</span>\\s*"
                    + "<span class=\"p\">([0-9]+(?:,[0-9]{3})*)\\s*원</span>\\s*<span class=\"m\">([^<]*)</span>\\s*</li>");
    private static final Pattern MONTH_DAY = Pattern.compile("\\b(\\d{1,2}/\\d{1,2})\\b");
    private static final DateTimeFormatter MONTH_DAY_FORMAT = DateTimeFormatter.ofPattern("M/d", Locale.ROOT);

    @FunctionalInterface
    interface Loader {
        PublicPage.Response read(URI url, int limit, String accept, String authorization) throws IOException;
    }

    private final JsonMapper mapper;
    private final Clock clock;
    private final Loader loader;
    private final String feedUrl;
    private final String feedToken;
    private final String accessKey;
    private final String secretKey;
    private final boolean publishedPrices;

    @Autowired
    UsedListingSources(JsonMapper mapper, Clock clock,
                       @Value("${hotdeal.used.feed-url:}") String feedUrl,
                       @Value("${hotdeal.used.feed-token:}") String feedToken,
                       @Value("${hotdeal.used.bunjang-access-key:}") String accessKey,
                       @Value("${hotdeal.used.bunjang-secret-key:}") String secretKey,
                       @Value("${hotdeal.used.published-prices:true}") boolean publishedPrices) {
        this(mapper, clock, feedUrl, feedToken, accessKey, secretKey, publishedPrices, PublicPage::read);
    }

    UsedListingSources(JsonMapper mapper, Clock clock, String feedUrl, String feedToken, String accessKey,
                       String secretKey, Loader loader) {
        this(mapper, clock, feedUrl, feedToken, accessKey, secretKey, true, loader);
    }

    private UsedListingSources(JsonMapper mapper, Clock clock, String feedUrl, String feedToken, String accessKey,
                               String secretKey, boolean publishedPrices, Loader loader) {
        this.mapper = mapper;
        this.clock = clock;
        this.loader = loader;
        this.feedUrl = feedUrl.strip();
        this.feedToken = feedToken.strip();
        this.accessKey = accessKey.strip();
        this.secretKey = secretKey;
        this.publishedPrices = publishedPrices;
    }

    List<Source> load(Product product) {
        var sources = loadFeed(product);
        if (!accessKey.isBlank() || !secretKey.isBlank()) {
            var partner = loadBunjang(product);
            var feedBunjang = sources.get(Market.BUNJANG);
            if (partner.ready() || feedBunjang == null || !feedBunjang.ready()) sources.put(Market.BUNJANG, partner);
        }
        if (publishedPrices && pricePage(product) != null && sources.values().stream().filter(Source::ready).count() < Market.values().length) {
            for (var published : loadPublished(product)) {
                sources.compute(published.market(), (market, current) -> current != null && current.ready() ? current : published);
            }
        }
        return Arrays.stream(Market.values()).map(market -> sources.getOrDefault(market,
                new Source(market, State.DISCONNECTED, null, List.of()))).toList();
    }

    static String pricePage(Product product) {
        var slug = product.pricePage();
        if (slug == null || !PRICE_SLUG.matcher(slug).matches()) return null;
        return ZARIYO_PRICE + encode(slug);
    }

    private List<Source> loadPublished(Product product) {
        try {
            var response = loader.read(URI.create(pricePage(product)), MAX_RESPONSE_BYTES, "text/html", null);
            if (response.status() != 200) throw new IOException("공개 시세를 읽지 못했습니다.");
            return publishedSources(product, response.body());
        } catch (IOException | DateTimeParseException ignored) {
            return Arrays.stream(Market.values()).map(UsedListingSources::failed).toList();
        }
    }

    private static List<Source> publishedSources(Product product, String html) throws IOException {
        var date = PUBLISHED_ON.matcher(html);
        var sample = SAMPLE_LIST.matcher(html);
        if (!date.find() || !sample.find()) throw new IOException("공개 시세 표본을 확인하지 못했습니다.");
        var publishedOn = LocalDate.parse(date.group(1));
        var offers = new LinkedHashMap<String, Offer>();
        var rows = SAMPLE_ROW.matcher(sample.group(1));
        if (!rows.find()) throw new IOException("공개 시세 매물 형식을 확인하지 못했습니다.");
        do {
            var title = HtmlUtils.htmlUnescape(rows.group(2)).strip();
            var rawUrl = HtmlUtils.htmlUnescape(rows.group(1));
            var meta = HtmlUtils.htmlUnescape(rows.group(4)).strip();
            var price = rows.group(3).replace(",", "");
            if (title.isEmpty() || title.length() > 300 || price.length() > 12 || !product.matchesListing(title)) continue;
            var amount = Long.parseLong(price);
            if (amount <= 0) continue;
            for (var market : Market.values()) {
                var url = listingUrl(market, rawUrl);
                if (url != null) {
                    offers.putIfAbsent(url, new Offer(market, title, amount, url, "", publishedPostingDate(meta, publishedOn), true));
                    break;
                }
            }
        } while (rows.find());
        var prices = offers.values().stream().mapToLong(Offer::price).sorted().toArray();
        double median = prices.length < 3 ? 0 : (prices[(prices.length - 1) / 2] + prices[prices.length / 2]) / 2.0;
        var minimumComparablePrice = median / 2;
        return Arrays.stream(Market.values()).map(market -> new Source(market, State.READY,
                publishedOn.atStartOfDay(UsedMarket.SEOUL).toInstant(),
                offers.values().stream()
                        .filter(offer -> offer.market() == market && offer.price() >= minimumComparablePrice).toList(),
                publishedOn)).toList();
    }

    private static Instant publishedPostingDate(String meta, LocalDate publishedOn) {
        var date = MONTH_DAY.matcher(meta);
        if (!date.find()) return null;
        try {
            var monthDay = MonthDay.parse(date.group(1), MONTH_DAY_FORMAT);
            var posted = monthDay.atYear(publishedOn.getYear());
            if (posted.isAfter(publishedOn)) {
                posted = monthDay.atYear(publishedOn.getYear() - 1);
                if (posted.isBefore(publishedOn.minusMonths(2))) return null;
            }
            return posted.atStartOfDay(UsedMarket.SEOUL).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private EnumMap<Market, Source> loadFeed(Product product) {
        var sources = new EnumMap<Market, Source>(Market.class);
        if (feedUrl.isEmpty()) return sources;
        try {
            var base = URI.create(feedUrl);
            if (!validHttps(base) || base.getRawFragment() != null) throw new IOException("유효하지 않은 매물 피드 주소");
            var separator = base.getRawQuery() == null ? "?" : "&";
            var url = URI.create(base.toASCIIString() + separator + "product=" + encode(product.id()) + "&q=" + encode(product.query()));
            var payload = readJson(url, feedToken.isEmpty() ? null : "Bearer " + feedToken);
            var checkedAt = timestamp(payload.path("checkedAt"));
            var markets = payload.path("markets");
            if (checkedAt == null || !markets.isObject()) throw new IOException("유효하지 않은 매물 피드 형식");
            for (var market : Market.values()) {
                var rows = markets.path(market.key());
                if (rows.isMissingNode()) continue;
                sources.put(market, rows.isArray() ? source(market, product, checkedAt, rows, false) : failed(market));
            }
        } catch (IOException | JacksonException | IllegalArgumentException ignored) {
            for (var market : Market.values()) sources.put(market, failed(market));
        }
        return sources;
    }

    private Source loadBunjang(Product product) {
        var market = Market.BUNJANG;
        if (accessKey.isBlank() || secretKey.isBlank()) return failed(market);
        try {
            var rows = readJson(URI.create(BUNJANG_SEARCH + encode(product.query())), "Bearer " + partnerToken()).path("data");
            return rows.isArray() ? source(market, product, clock.instant(), rows, true) : failed(market);
        } catch (IOException | GeneralSecurityException | JacksonException | IllegalArgumentException ignored) {
            return failed(market);
        }
    }

    private String partnerToken() throws GeneralSecurityException {
        var claims = Map.of("accessKey", accessKey, "iat", clock.instant().getEpochSecond());
        var header = BASE64URL.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        var input = header + "." + BASE64URL.encodeToString(mapper.writeValueAsBytes(claims));
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secretKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return input + "." + BASE64URL.encodeToString(mac.doFinal(input.getBytes(StandardCharsets.US_ASCII)));
    }

    private JsonNode readJson(URI url, String authorization) throws IOException {
        var response = loader.read(url, MAX_RESPONSE_BYTES, "application/json", authorization);
        if (response.status() != 200) throw new IOException("매물 데이터를 읽지 못했습니다.");
        return mapper.readTree(response.body());
    }

    private static Source source(Market market, Product product, Instant checkedAt, JsonNode rows, boolean partner) {
        var offers = new LinkedHashMap<String, Offer>();
        for (var row : rows) {
            var title = row.path(partner ? "name" : "title").asText().strip();
            var price = positiveInteger(row.path("price"));
            var status = row.path(partner ? "saleStatus" : "status").asText();
            if (!"SELLING".equals(status) || price == 0 || title.isEmpty() || title.length() > 300
                    || !"KRW".equals(row.path("currency").asText("KRW")) || !product.matchesListing(title)) continue;

            var pid = positiveInteger(row.path("pid"));
            var url = partner && pid > 0 ? "https://m.bunjang.co.kr/products/" + pid : listingUrl(market, row.path("url").asText());
            if (url == null) continue;
            var condition = row.path("condition").asText().strip();
            var postedAt = timestamp(row.path(partner ? "createdAt" : "postedAt"));
            offers.putIfAbsent(url, new Offer(market, title, price, url, partner ? conditionLabel(condition) : condition, postedAt));
        }
        return new Source(market, State.READY, checkedAt, List.copyOf(offers.values()));
    }

    private static Source failed(Market market) {
        return new Source(market, State.UNAVAILABLE, null, List.of());
    }

    private static String listingUrl(Market market, String url) {
        try {
            var uri = URI.create(url);
            if (!validHttps(uri)) return null;
            var host = uri.getHost().toLowerCase(Locale.ROOT);
            var path = uri.getPath();
            if (path == null || path.length() > 400 || path.contains("..")) return null;
            return switch (market) {
                case DAANGN -> (host.equals("www.daangn.com") || host.equals("daangn.com"))
                        && path.matches("/kr/buy-sell/[\\p{L}\\p{N}_.~-]+/?")
                        ? "https://www.daangn.com" + uri.getRawPath().replaceFirst("/?$", "/") : null;
                case BUNJANG -> (host.equals("m.bunjang.co.kr") || host.equals("www.bunjang.co.kr") || host.equals("bunjang.co.kr"))
                        && path.matches("/products/[0-9]+/?") ? "https://m.bunjang.co.kr" + path.replaceFirst("/$", "") : null;
                case JOONGNA -> host.equals("web.joongna.com") && path.matches("/product/[0-9]+/?")
                        ? "https://web.joongna.com" + path.replaceFirst("/$", "") : null;
            };
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean validHttps(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
    }

    private static long positiveInteger(JsonNode number) {
        return number.isIntegralNumber() && number.canConvertToLong() ? Math.max(number.longValue(), 0) : 0;
    }

    private static Instant timestamp(JsonNode timestamp) {
        try {
            return Instant.parse(timestamp.asText());
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String conditionLabel(String condition) {
        return switch (condition) {
            case "NEW" -> "새 상품";
            case "LIKE_NEW" -> "사용감 없음";
            case "LIGHTLY_USED" -> "사용감 적음";
            case "HEAVILY_USED" -> "사용감 많음";
            default -> "";
        };
    }
}
