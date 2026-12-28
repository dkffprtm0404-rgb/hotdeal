package com.example.hotdeal;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.MonthDay;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
import com.example.hotdeal.UsedMarket.SaleBenchmark;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;

@Component
class UsedListingSources {
    private static final String BUNJANG_SEARCH = "https://openapi.bunjang.co.kr/api/v1/products?size=40&sort=score&q=";
    private static final String JOONGNA_ORIGIN = "https://web.joongna.com";
    private static final String JOONGNA_QUERY = "플스5 프로";
    static final String JOONGNA_LATEST_PAGE = JOONGNA_ORIGIN + "/search/"
            + encode(JOONGNA_QUERY).replace("+", "%20") + "?sort=RECENT_SORT";
    private static final DateTimeFormatter JOONGNA_SORT_DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern FLIGHT_CHUNK = Pattern.compile(
            "<script\\b[^>]*>\\s*self\\.__next_f\\.push\\((\\[1,[^<]*])\\)\\s*;?\\s*</script>");
    private static final String ZARIYO_PRICE = "https://zariyo.net/used/price/";
    private static final Duration PUBLISHED_CACHE_DURATION = Duration.ofMinutes(5);
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final int MAX_JOONGNA_BYTES = 1024 * 1024;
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
    private static final Pattern SALES_BY_PERIOD = Pattern.compile(
            "<h2[^>]*>\\s*기간별 판매완료 가격\\s*</h2>\\s*<div[^>]*>\\s*<table[^>]*>(.*?)</table>", Pattern.DOTALL);
    private static final Pattern WEEKLY_SALES = Pattern.compile(
            "<tr[^>]*>\\s*<td[^>]*>\\s*최근 7일\\s*</td>\\s*<td[^>]*>\\s*([0-9]{1,6})건\\s*</td>\\s*"
                    + "<td[^>]*>\\s*([0-9]{1,3}(?:,[0-9]{3}){0,3})원\\s*</td>");
    private static final Pattern MONTHLY_SALES = Pattern.compile(
            "<h3[^>]*>\\s*팔린 가격 · 최근 30일 판매완료 중앙값\\s*</h3>\\s*"
                    + "<div class=\"big\">\\s*([0-9]{1,3}(?:,[0-9]{3}){0,3})원\\s*</div>\\s*"
                    + "<div class=\"rng\">[^<]*<br\\s*/?>\\s*([0-9]{1,6})건");

    record Result(List<Source> sources, SaleBenchmark recentSale) {}
    private record CachedPublished(Instant expiresAt, Result result) {}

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
    private final boolean joongnaLatest;
    private final ConcurrentHashMap<String, CachedPublished> publishedCache = new ConcurrentHashMap<>();

    @Autowired
    UsedListingSources(JsonMapper mapper, Clock clock,
                       @Value("${hotdeal.used.feed-url:}") String feedUrl,
                       @Value("${hotdeal.used.feed-token:}") String feedToken,
                       @Value("${hotdeal.used.bunjang-access-key:}") String accessKey,
                       @Value("${hotdeal.used.bunjang-secret-key:}") String secretKey,
                       @Value("${hotdeal.used.published-prices:true}") boolean publishedPrices,
                       @Value("${hotdeal.used.joongna-latest:true}") boolean joongnaLatest) {
        this(mapper, clock, feedUrl, feedToken, accessKey, secretKey, publishedPrices, joongnaLatest, PublicPage::read);
    }

    UsedListingSources(JsonMapper mapper, Clock clock, String feedUrl, String feedToken, String accessKey,
                       String secretKey, Loader loader) {
        this(mapper, clock, feedUrl, feedToken, accessKey, secretKey, true, false, loader);
    }

    UsedListingSources(JsonMapper mapper, Clock clock, String feedUrl, String feedToken, String accessKey,
                       String secretKey, boolean publishedPrices, boolean joongnaLatest, Loader loader) {
        this.mapper = mapper;
        this.clock = clock;
        this.loader = loader;
        this.feedUrl = feedUrl.strip();
        this.feedToken = feedToken.strip();
        this.accessKey = accessKey.strip();
        this.secretKey = secretKey;
        this.publishedPrices = publishedPrices;
        this.joongnaLatest = joongnaLatest;
    }

    boolean liveConfigured() {
        return !feedUrl.isEmpty() || (!accessKey.isEmpty() && !secretKey.isEmpty());
    }

    boolean hasJoongnaLatest(Product product) {
        return joongnaLatest && "ps5-pro".equals(product.id());
    }

    Map<Market, Source> loadLive(Product product) {
        var sources = loadFeed(product);
        if (!accessKey.isBlank() || !secretKey.isBlank()) {
            var partner = loadBunjang(product);
            var feedBunjang = sources.get(Market.BUNJANG);
            if (partner.ready() || feedBunjang == null || !feedBunjang.ready()) sources.put(Market.BUNJANG, partner);
        }
        return sources;
    }

    Result withPublishedPrices(Product product, Map<Market, Source> live) {
        return withPublishedPrices(product, live, false);
    }

    Result withPublishedPrices(Product product, Map<Market, Source> live, boolean regionalDaangn) {
        var sources = new EnumMap<Market, Source>(Market.class);
        sources.putAll(live);
        var published = publishedPrices(product);
        for (var fallback : published.sources()) {
            if (regionalDaangn && fallback.market() == Market.DAANGN) continue;
            sources.compute(fallback.market(), (market, current) -> current != null && current.ready() ? current : fallback);
        }
        var resolved = Arrays.stream(Market.values()).map(market -> sources.getOrDefault(market,
                new Source(market, State.DISCONNECTED, null, List.of()))).toList();
        return new Result(resolved, product.highGradeOnly() ? null : published.recentSale());
    }

    static String searchPage(Market market, Product product) {
        if (market == Market.JOONGNA && "ps5-pro".equals(product.id())) return JOONGNA_LATEST_PAGE;
        return searchPage(market, product.query());
    }

    static String searchPage(Market market, String term) {
        var query = encode(term).replace("+", "%20");
        return switch (market) {
            case DAANGN -> "https://www.daangn.com/kr/buy-sell/?search=" + query + "&only_on_sale=true";
            case BUNJANG -> "https://m.bunjang.co.kr/search/products?q=" + query;
            case JOONGNA -> JOONGNA_ORIGIN + "/search/" + query + "?sort=RECENT_SORT";
        };
    }

    static String pricePage(Product product) {
        var slug = product.pricePage();
        if (slug == null || !PRICE_SLUG.matcher(slug).matches()) return null;
        return ZARIYO_PRICE + encode(slug);
    }

    private Result publishedPrices(Product product) {
        var page = pricePage(product);
        if (!publishedPrices || page == null) return new Result(List.of(), null);
        return publishedCache.compute(product.id(), (id, previous) -> {
            if (previous != null && clock.instant().isBefore(previous.expiresAt())) return previous;
            var result = loadPublished(product, page);
            return new CachedPublished(clock.instant().plus(PUBLISHED_CACHE_DURATION), result);
        }).result();
    }

    private Result loadPublished(Product product, String page) {
        try {
            var response = loader.read(URI.create(page), MAX_RESPONSE_BYTES, "text/html", null);
            if (response.status() != 200) throw new IOException("공개 시세를 읽지 못했습니다.");
            var html = response.body();
            var date = PUBLISHED_ON.matcher(html);
            if (!date.find()) throw new IOException("공개 시세 기준일을 확인하지 못했습니다.");
            var publishedOn = LocalDate.parse(date.group(1));
            return new Result(publishedSources(product, html, publishedOn), saleBenchmark(html, publishedOn));
        } catch (IOException | DateTimeParseException ignored) {
            return new Result(unavailableSample(), null);
        }
    }

    private static List<Source> publishedSources(Product product, String html, LocalDate publishedOn) {
        var sample = SAMPLE_LIST.matcher(html);
        if (!sample.find()) return unavailableSample();
        var offers = new LinkedHashMap<String, Offer>();
        var rows = SAMPLE_ROW.matcher(sample.group(1));
        if (!rows.find()) return unavailableSample();
        do {
            var title = HtmlUtils.htmlUnescape(rows.group(2)).strip();
            var rawUrl = HtmlUtils.htmlUnescape(rows.group(1));
            var meta = HtmlUtils.htmlUnescape(rows.group(4)).strip();
            var price = rows.group(3).replace(",", "");
            if (title.isEmpty() || title.length() > 300 || price.length() > 12 || !product.matchesListing(title, "")) continue;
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
        var comparable = comparableOffers(offers.values());
        return Arrays.stream(Market.values()).map(market -> new Source(market, State.READY,
                publishedOn.atStartOfDay(UsedMarket.SEOUL).toInstant(),
                comparable.stream().filter(offer -> offer.market() == market).toList(),
                publishedOn)).toList();
    }

    private static List<Offer> comparableOffers(Collection<Offer> offers) {
        if (offers.size() < 3) return List.copyOf(offers);
        var prices = offers.stream().mapToLong(Offer::price).sorted().toArray();
        var median = (prices[(prices.length - 1) / 2] + (double) prices[prices.length / 2]) / 2;
        return offers.stream().filter(offer -> offer.price() >= median / 2).toList();
    }

    private static List<Source> unavailableSample() {
        return Arrays.stream(Market.values()).map(UsedListingSources::failed).toList();
    }

    private static SaleBenchmark saleBenchmark(String html, LocalDate publishedOn) {
        var periods = SALES_BY_PERIOD.matcher(html);
        if (periods.find()) {
            var week = WEEKLY_SALES.matcher(periods.group(1));
            if (week.find()) {
                var recent = saleBenchmark(week.group(2), week.group(1), 7, publishedOn);
                if (recent != null) return recent;
            }
        }
        var month = MONTHLY_SALES.matcher(html);
        return month.find() ? saleBenchmark(month.group(1), month.group(2), 30, publishedOn) : null;
    }

    private static SaleBenchmark saleBenchmark(String price, String count, int days, LocalDate publishedOn) {
        var amount = Long.parseLong(price.replace(",", ""));
        var listings = Integer.parseInt(count);
        return amount > 0 && listings > 0 ? new SaleBenchmark(amount, days, listings, publishedOn) : null;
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

    Source loadJoongnaLatest(Product product) {
        try {
            var response = loader.read(URI.create(JOONGNA_LATEST_PAGE), MAX_JOONGNA_BYTES, "text/html", null);
            if (response.status() != 200) return failed(Market.JOONGNA);
            var checkedAt = clock.instant();
            var rows = joongnaSearchRows(response.body());
            var offers = new LinkedHashMap<Long, Offer>();
            for (var row : rows) {
                var id = positiveInteger(row.path("seq"));
                var price = positiveInteger(row.path("price"));
                var title = row.path("title").asText().strip();
                if (id == 0 || price == 0 || title.isEmpty() || title.length() > 300 || !product.matchesListing(title, "")
                        || !"0".equals(row.path("state").asText()) || !"1".equals(row.path("platformType").asText())
                        || !"product".equals(row.path("objectType").asText())) continue;
                var updatedAt = joongnaUpdatedAt(row.path("sortDate"));
                if (updatedAt == null || updatedAt.isAfter(checkedAt)) continue;
                offers.putIfAbsent(id, new Offer(Market.JOONGNA, title, price, JOONGNA_ORIGIN + "/product/" + id,
                        "", null, false, updatedAt));
            }
            return new Source(Market.JOONGNA, State.READY, checkedAt, comparableOffers(offers.values()));
        } catch (IOException | JacksonException ignored) {
            return failed(Market.JOONGNA);
        }
    }

    private JsonNode joongnaSearchRows(String html) throws IOException {
        // The public HTML embeds the search result as streamed Next.js data for the page.
        var stream = new StringBuilder();
        var chunks = FLIGHT_CHUNK.matcher(html);
        while (chunks.find()) stream.append(mapper.readTree(chunks.group(1)).path(1).asText());
        for (var line : stream.toString().split("\n")) {
            var colon = line.indexOf(':');
            if (colon < 1 || !line.contains("\"postSearchProduct\"")) continue;
            for (var queries : mapper.readTree(line.substring(colon + 1)).findValues("queries")) {
                for (var query : queries) {
                    var key = query.path("queryKey");
                    if (!"postSearchProduct".equals(key.path(0).asText())
                            || !"RECENT_SORT".equals(key.path(1).path("sort").asText())) continue;
                    var items = query.path("state").path("data").path("data").path("items");
                    if (items.isArray()) return items;
                }
            }
        }
        throw new IOException("중고나라 최신순 검색 결과를 찾지 못했습니다.");
    }

    private static Instant joongnaUpdatedAt(JsonNode value) {
        try {
            return LocalDateTime.parse(value.asText(), JOONGNA_SORT_DATE).atZone(UsedMarket.SEOUL).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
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
            var condition = row.path("condition").asText().strip();
            if (!"SELLING".equals(status) || price == 0 || title.isEmpty() || title.length() > 300
                    || !"KRW".equals(row.path("currency").asText("KRW")) || !product.matchesListing(title, condition)) continue;

            var pid = positiveInteger(row.path("pid"));
            var url = partner && pid > 0 ? "https://m.bunjang.co.kr/products/" + pid : listingUrl(market, row.path("url").asText());
            if (url == null) continue;
            var postedAt = timestampAtOrBefore(row.path(partner ? "createdAt" : "postedAt"), checkedAt);
            var updatedAt = timestampAtOrBefore(row.path("updatedAt"), checkedAt);
            var boostedAt = timestampAtOrBefore(row.path("boostedAt"), checkedAt);
            if (updatedAt != null && postedAt != null && updatedAt.isBefore(postedAt)) updatedAt = null;
            offers.putIfAbsent(url, new Offer(market, title, price, url, partner ? conditionLabel(condition) : condition,
                    postedAt, false, updatedAt, null, boostedAt));
        }
        return new Source(market, State.READY, checkedAt, List.copyOf(offers.values()));
    }

    private static Source failed(Market market) {
        return new Source(market, State.UNAVAILABLE, null, List.of());
    }

    static String listingUrl(Market market, String url) {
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
                        ? JOONGNA_ORIGIN + path.replaceFirst("/$", "") : null;
            };
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean validHttps(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
    }

    static long positiveInteger(JsonNode number) {
        return number.isIntegralNumber() && number.canConvertToLong() ? Math.max(number.longValue(), 0) : 0;
    }

    static Instant timestamp(JsonNode timestamp) {
        try {
            return Instant.parse(timestamp.asText());
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    static Instant timestampAtOrBefore(JsonNode value, Instant checkedAt) {
        var instant = timestamp(value);
        return instant != null && !instant.isAfter(checkedAt) ? instant : null;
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
