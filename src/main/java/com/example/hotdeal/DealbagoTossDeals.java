package com.example.hotdeal;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class DealbagoTossDeals {

    private static final Logger LOG = LoggerFactory.getLogger(DealbagoTossDeals.class);
    // The public "more" link expands the same list by 60 cards per page.
    static final URI PAGE = URI.create("https://dealbago.com/toss?page=3");
    static final String IMAGE_ROOT = "https://cdn.dealbago.com/toss/";
    private static final String PRODUCT_URL = "https://dealbago.com/toss/";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final int PAGE_BYTES = 2_097_152;
    private static final int DETAIL_BYTES = 1_048_576;
    private static final int DETAIL_CACHE_LIMIT = 32;
    private static final Duration DETAIL_TTL = Duration.ofMinutes(5);
    private static final Duration REVIEW_TTL = Duration.ofHours(6);
    private static final Duration REVIEW_RETRY = Duration.ofMinutes(30);
    private static final double MIN_RATING = 4.8;
    private static final int MIN_REVIEWS = 300;
    private static final long REFRESH_MILLIS = 15 * 60_000L;
    private static final Duration MAX_AGE = Duration.ofMinutes(30);
    private static final Pattern HEADING = Pattern.compile("<h1\\b[^>]*>\\s*토스 특가\\s*</h1>");
    private static final Pattern CARD = Pattern.compile(
            "(?is)<a\\b[^<>]*\\shref=\"/toss/(\\d{1,16})\"[^<>]*>(.*?)</a>");
    private static final Pattern CARD_IMAGE = Pattern.compile(
            "(?i)<img\\b[^>]*?\\ssrc\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')");
    private static final Pattern IMAGE_URL = Pattern.compile(
            "https://cdn\\.dealbago\\.com/toss/[a-z0-9_./-]+\\.(?:avif|jpe?g|png|webp)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DAILY = Pattern.compile("<span\\b[^>]*>\\s*하루특가\\s*</span>");
    private static final Pattern TITLE = Pattern.compile("<(?:h3|p)\\b[^>]*>([^<]+)</(?:h3|p)>");
    private static final Pattern PRICE = Pattern.compile(">\\s*([1-9]\\d{0,2}(?:,\\d{3})+|[1-9]\\d*)원\\s*</span>");
    private static final Pattern CARD_REVIEW_COUNT = Pattern.compile(
            "<span\\b[^>]*>\\s*리뷰\\s*(?:<!--\\s*-->\\s*)?([0-9]+(?:,[0-9]{3})*)\\s*</span>");
    private static final Pattern REVIEW_PARAGRAPH = Pattern.compile("(?is)</h1>\\s*<p\\b[^>]*>(.*?)</p>");
    private static final Pattern DETAIL_REVIEWS = Pattern.compile(
            "\\s*★\\s*([0-5](?:\\.[0-9]+)?)\\s*·\\s*리뷰\\s*([0-9]+(?:,[0-9]{3})*)\\s*개\\s*");
    private static final Pattern PAGE_DATA = Pattern.compile(
            "<script\\b[^>]*>\\s*self\\.__next_f\\.push\\((\\[1,\"[^<]*\"])\\)\\s*</script>");
    private static final Pattern PRODUCT_OR_END = Pattern.compile(
            "\"href\":(?:\"/toss/(\\d{1,16})\")?|\"endAt\":\"([^\"\\r\\n]{1,40})\"");
    private static final Pattern PURCHASE_BUTTON = Pattern.compile(
            "(?i)<a\\b[^<>]*\\shref\\s*=\\s*([\"'])([^\"'<>]+)\\1[^<>]*>\\s*토스에서\\s+구매하기\\s*</a>");
    private static final Pattern TOSS_SHARE_LINK = Pattern.compile(
            "https://(?:toss\\.shopping|toss\\.im)/_m/[A-Za-z0-9_-]+");
    private static final Pattern TOSS_ITEM_ID = Pattern.compile(
            "\"tacaItemId\"\\s*:\\s*(?:\"(\\d{1,16})\"|(\\d{1,16}))\\s*(?=[,}])");
    private static final Pattern HISTORY_TABLE = Pattern.compile(
            "(?is)<h2\\b[^<>]*>\\s*가격 이력\\s*</h2>\\s*(?:<div\\b[^<>]*>\\s*)?"
            + "<table\\b[^<>]*>.*?<tbody\\b[^<>]*>(.*?)</tbody>");
    private static final Pattern HISTORY_ROW = Pattern.compile(
            "(?is)<tr\\b[^<>]*>\\s*<td\\b[^<>]*>\\s*(\\d{4}-\\d{2}-\\d{2})\\s*</td>"
            + "\\s*<td\\b[^<>]*>\\s*([\\d,]+)\\s*원");
    private static final Pattern HISTORY_DATA = Pattern.compile(
            "\"collapsed\"\\s*:\\s*(\\[[^\\]]*])\\s*,\\s*\"full\"\\s*:\\s*(\\[[^\\]]*])");
    private static final Pattern DAILY_HISTORY_DATA = Pattern.compile("\"history\"\\s*:\\s*(\\[[^\\]]*])");

    record Reviews(Double rating, int count, boolean recommended) {}

    record Deal(String id, String url, String title, String price, Instant endsAt, Instant detectedAt, Reviews reviews,
                @JsonIgnore String imageUrl) {
        Deal withReviews(Reviews summary) {
            return new Deal(id, url, title, price, endsAt, detectedAt, summary, imageUrl);
        }

        Deal withImage(String image) {
            return new Deal(id, url, title, price, endsAt, detectedAt, reviews, image);
        }
    }

    record Snapshot(List<Deal> deals, Instant checkedAt, boolean unavailable) {}

    record PricePoint(LocalDate date, int price) {}

    record PriceHistory(List<PricePoint> records, List<PricePoint> chart) {}

    private record CachedReviews(Instant expiresAt, Reviews summary) {}

    private final Clock clock;
    private final JsonMapper mapper;
    private final boolean autoRefresh;
    private final DealEvidence.PageReader pages;
    private final LinkedHashMap<String, DetailPage> detailPages = new LinkedHashMap<>(16, .75f, true);
    private final ConcurrentHashMap<String, CachedReviews> reviewCache = new ConcurrentHashMap<>();
    private final AtomicBoolean reviewing = new AtomicBoolean();
    private volatile Snapshot latest = new Snapshot(List.of(), null, false);
    private volatile Instant retryAt = Instant.MIN;
    private Instant reviewRetryAt = Instant.MIN;

    @Autowired
    DealbagoTossDeals(Clock clock, JsonMapper mapper, @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh) {
        this(clock, mapper, autoRefresh, PublicPage::read);
    }

    DealbagoTossDeals(Clock clock, JsonMapper mapper, boolean autoRefresh, DealEvidence.PageReader pages) {
        this.clock = clock;
        this.mapper = mapper;
        this.autoRefresh = autoRefresh;
        this.pages = pages;
    }

    @Scheduled(initialDelay = 2_000, fixedDelay = REFRESH_MILLIS)
    void refresh() {
        if (!autoRefresh || clock.instant().isBefore(retryAt)) return;
        try {
            var response = pages.read(PAGE, PAGE_BYTES, "text/html");
            var now = clock.instant();
            if (response.status() != HttpURLConnection.HTTP_OK) {
                retryAt = retryAfter(response, now);
                throw new IOException("HTTP " + response.status());
            }
            var seen = latest.deals().stream().collect(Collectors.toMap(Deal::id, Deal::detectedAt));
            var deals = parse(response.body(), mapper, now, seen);
            latest = new Snapshot(deals, now, false);
            reviewCache.keySet().retainAll(deals.stream().map(Deal::url).collect(Collectors.toSet()));
        } catch (IOException failure) {
            LOG.warn("딜바고 토스 하루특가 확인 실패 ({})", failure.getMessage());
            latest = new Snapshot(latest.deals(), latest.checkedAt(), true);
        }
    }

    Snapshot view() {
        var snapshot = latest;
        var now = clock.instant();
        if (snapshot.checkedAt() == null || !now.isBefore(snapshot.checkedAt().plus(MAX_AGE))) {
            return new Snapshot(List.of(), snapshot.checkedAt(), snapshot.unavailable());
        }
        var active = snapshot.deals().stream().filter(deal -> deal.endsAt().isAfter(now)).map(deal -> {
            var cached = currentReviews(deal.url(), now);
            return cached != null && cached.summary() != null ? deal.withReviews(cached.summary()) : deal;
        }).toList();
        return new Snapshot(active, snapshot.checkedAt(), snapshot.unavailable());
    }

    @Scheduled(initialDelay = 4_000, fixedDelay = 8_000)
    void scheduleReviewCheck() {
        if (!autoRefresh || !reviewing.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                refreshReviews();
            } finally {
                reviewing.set(false);
            }
        });
    }

    void refreshReviews() {
        var now = clock.instant();
        if (now.isBefore(retryAt) || now.isBefore(reviewRetryAt)) return;
        var next = view().deals().stream()
                .filter(deal -> deal.reviews() == null || deal.reviews().count() >= MIN_REVIEWS)
                .filter(deal -> currentReviews(deal.url(), now) == null)
                .findFirst().orElse(null);
        if (next == null) return;
        try {
            var page = detail(next.url().substring(PRODUCT_URL.length()));
            var summary = page == null ? null : parseReviews(page);
            var ttl = summary == null ? REVIEW_RETRY : REVIEW_TTL;
            reviewCache.put(next.url(), new CachedReviews(clock.instant().plus(ttl), summary));
        } catch (IOException failure) {
            var failedAt = clock.instant();
            var resume = failedAt.plusSeconds(60);
            if (failure instanceof DetailUnavailable unavailable && unavailable.retryAt.isAfter(resume)) {
                resume = unavailable.retryAt;
            }
            reviewRetryAt = resume;
            reviewCache.put(next.url(), new CachedReviews(failedAt.plus(REVIEW_RETRY), null));
            LOG.warn("딜바고 토스 상품 평점 확인 실패 ({})", failure.getMessage());
        }
    }

    private CachedReviews currentReviews(String url, Instant now) {
        var cached = reviewCache.get(url);
        return cached != null && now.isBefore(cached.expiresAt()) ? cached : null;
    }

    boolean isActive(String productId) {
        var address = PRODUCT_URL + productId;
        return view().deals().stream().anyMatch(deal -> address.equals(deal.url()));
    }

    URI purchaseLink(String productId) throws IOException {
        var page = detail(productId);
        if (page == null) return null;
        var buttons = PURCHASE_BUTTON.matcher(page);
        while (buttons.find()) {
            var address = buttons.group(2);
            if (isTossSharelink(address)) return URI.create(address);
        }
        return null;
    }

    static boolean isTossSharelink(String address) {
        return TOSS_SHARE_LINK.matcher(address).matches();
    }

    Long tossItemId(String productId) throws IOException {
        var page = detail(productId);
        if (page == null) return null;
        var expected = Long.parseLong(productId);
        try {
            var items = TOSS_ITEM_ID.matcher(readPageData(page, mapper));
            while (items.find()) {
                var itemId = items.group(1) == null ? items.group(2) : items.group(1);
                if (expected > 0 && Long.parseLong(itemId) == expected) return expected;
            }
            return null;
        } catch (JacksonException error) {
            throw new IOException("토스쇼핑 옵션 정보를 읽을 수 없습니다.");
        }
    }

    PriceHistory priceHistory(String productId) throws IOException {
        var page = detail(productId);
        return page == null ? null : parsePriceHistory(page, mapper);
    }

    private String detail(String productId) throws IOException {
        if (!productId.matches("\\d{1,16}")) return null;
        DetailPage cached;
        synchronized (detailPages) {
            cached = detailPages.computeIfAbsent(productId, ignored -> new DetailPage());
            if (detailPages.size() > DETAIL_CACHE_LIMIT) detailPages.pollFirstEntry();
        }
        return cached.read(productId);
    }

    private final class DetailPage {
        private Instant expiresAt = Instant.MIN;
        private String html;

        synchronized String read(String productId) throws IOException {
            if (clock.instant().isBefore(expiresAt)) return html;
            var page = pages.read(URI.create(PRODUCT_URL + productId), DETAIL_BYTES, "text/html");
            if (page.status() == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (page.status() != HttpURLConnection.HTTP_OK) throw new DetailUnavailable(page, clock.instant());
            html = page.body();
            expiresAt = clock.instant().plus(DETAIL_TTL);
            return html;
        }
    }

    private static final class DetailUnavailable extends IOException {
        private final Instant retryAt;

        DetailUnavailable(PublicPage.Response response, Instant now) {
            super("HTTP " + response.status());
            retryAt = retryAfter(response, now);
        }
    }

    static Reviews parseReviews(String html) {
        var paragraph = REVIEW_PARAGRAPH.matcher(html);
        if (!paragraph.find()) return null;
        var stats = DETAIL_REVIEWS.matcher(paragraph.group(1).replace("<!-- -->", ""));
        return stats.matches() ? reviews(Double.valueOf(stats.group(1)), stats.group(2)) : null;
    }

    private static Reviews reviews(Double rating, String count) {
        try {
            int total = Integer.parseInt(count.replace(",", ""));
            if (rating != null && rating > 5) return null;
            return new Reviews(rating, total, rating != null && rating >= MIN_RATING && total >= MIN_REVIEWS);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static PriceHistory parsePriceHistory(String html, JsonMapper mapper) {
        var table = HISTORY_TABLE.matcher(html);
        if (!table.find()) return new PriceHistory(List.of(), List.of());

        var prices = new TreeMap<LocalDate, Integer>();
        var rows = HISTORY_ROW.matcher(table.group(1));
        while (rows.find()) {
            try {
                addPrice(prices, rows.group(1), Integer.parseInt(rows.group(2).replace(",", "")));
            } catch (NumberFormatException ignored) {
                // An unreadable price does not replace the other observations.
            }
        }
        var daily = new TreeMap<LocalDate, Integer>();
        try {
            var payload = readPageData(html, mapper);
            var expanded = HISTORY_DATA.matcher(payload);
            if (expanded.find()) {
                // The expanded table may reference the first few rows of the collapsed table.
                for (var section : List.of(expanded.group(1), expanded.group(2))) {
                    for (var row : mapper.readTree(section)) {
                        var price = row.path("price");
                        if (price.isIntegralNumber() && price.canConvertToInt() && price.asInt() >= 0) {
                            addPrice(prices, row.path("date").asText(), price.asInt());
                        }
                    }
                }
            }
            var chart = DAILY_HISTORY_DATA.matcher(payload);
            if (chart.find()) {
                for (var row : mapper.readTree(chart.group(1))) {
                    var price = row.path("price");
                    if (!price.isIntegralNumber() || !price.canConvertToInt() || price.asInt() < 0) continue;
                    try {
                        var date = OffsetDateTime.parse(row.path("observedAt").asText()).atZoneSameInstant(SEOUL).toLocalDate();
                        daily.merge(date, price.asInt(), Math::min);
                    } catch (DateTimeParseException ignored) {
                        // An observation without a valid timestamp cannot be plotted.
                    }
                }
            }
        } catch (JacksonException ignored) {
            // The rendered table still provides the visible price records.
        }
        var records = pricePoints(prices);
        if (daily.isEmpty()) return new PriceHistory(records, records);
        prices.forEach((date, price) -> daily.merge(date, price, Math::min));
        return new PriceHistory(records, pricePoints(daily));
    }

    private static List<PricePoint> pricePoints(Map<LocalDate, Integer> prices) {
        return prices.entrySet().stream().map(entry -> new PricePoint(entry.getKey(), entry.getValue())).toList();
    }

    private static void addPrice(Map<LocalDate, Integer> prices, String date, int price) {
        try {
            prices.merge(LocalDate.parse(date), price, Math::min);
        } catch (DateTimeParseException ignored) {
            // A malformed date is omitted from the timeline.
        }
    }

    static List<Deal> parse(String html, JsonMapper mapper, Instant now, Map<String, Instant> seen) throws IOException {
        if (!HEADING.matcher(html).find()) throw new IOException("토스 특가 목록 형식을 읽을 수 없습니다.");
        var endings = readEndings(html, mapper);
        var deals = new LinkedHashMap<String, Deal>();
        var cards = CARD.matcher(html);
        boolean foundDaily = false;
        boolean foundComplete = false;
        while (cards.find()) {
            var card = cards.group(2);
            if (!DAILY.matcher(card).find()) continue;
            foundDaily = true;
            var productId = cards.group(1);
            var title = TITLE.matcher(card);
            var price = PRICE.matcher(card);
            var endsAt = endings.get(productId);
            if (endsAt == null || !title.find() || !price.find()) continue;
            var name = HtmlUtils.htmlUnescape(title.group(1)).strip();
            if (name.isEmpty()) continue;
            foundComplete = true;
            if (!endsAt.isAfter(now)) continue;
            var id = "toss:" + productId + ":" + endsAt.getEpochSecond();
            var reviewCount = CARD_REVIEW_COUNT.matcher(card);
            var summary = reviewCount.find() ? reviews(null, reviewCount.group(1)) : null;
            var deal = new Deal(id, PRODUCT_URL + productId, name, price.group(1) + "원",
                    endsAt, seen.getOrDefault(id, now), summary, cardImage(card));
            deals.merge(id, deal, (first, duplicate) -> {
                var combined = first.reviews() == null && duplicate.reviews() != null
                        ? first.withReviews(duplicate.reviews()) : first;
                return combined.imageUrl() == null && duplicate.imageUrl() != null
                        ? combined.withImage(duplicate.imageUrl()) : combined;
            });
        }
        if (foundDaily && !foundComplete) throw new IOException("하루특가 상품의 가격이나 종료 시각을 읽을 수 없습니다.");
        return List.copyOf(deals.values());
    }

    private static String cardImage(String card) {
        var image = CARD_IMAGE.matcher(card);
        while (image.find()) {
            var value = HtmlUtils.htmlUnescape(image.group(1) != null ? image.group(1) : image.group(2)).strip();
            if (!IMAGE_URL.matcher(value).matches()) continue;
            var address = URI.create(value);
            if (address.normalize().equals(address)) return value;
        }
        return null;
    }

    private static String readPageData(String html, JsonMapper mapper) {
        var payload = new StringBuilder();
        var chunks = PAGE_DATA.matcher(html);
        while (chunks.find()) payload.append(mapper.readTree(chunks.group(1)).path(1).asText());
        return payload.toString();
    }

    private static Map<String, Instant> readEndings(String html, JsonMapper mapper) throws IOException {
        // Countdown components receive their end times in the public page's embedded data.
        String payload;
        try {
            payload = readPageData(html, mapper);
        } catch (JacksonException failure) {
            throw new IOException("하루특가 종료 시각 데이터를 읽을 수 없습니다.");
        }
        var endings = new HashMap<String, Instant>();
        var fields = PRODUCT_OR_END.matcher(payload);
        String productId = null;
        while (fields.find()) {
            var end = fields.group(2);
            if (end == null) {
                productId = fields.group(1);
            } else if (productId != null) {
                try {
                    endings.putIfAbsent(productId, OffsetDateTime.parse(end).toInstant());
                } catch (DateTimeParseException ignored) {
                    // A card with an invalid deadline is omitted.
                }
                productId = null;
            }
        }
        return endings;
    }

    private static Instant retryAfter(PublicPage.Response response, Instant now) {
        var status = response.status();
        var earliest = status == 403 || status == 429 ? now.plus(Duration.ofHours(1)) : now;
        var header = response.retryAfter();
        if (header == null) return earliest;
        try {
            var requested = header.matches("\\d{1,9}") ? now.plusSeconds(Long.parseLong(header))
                    : ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return requested.isAfter(earliest) ? requested : earliest;
        } catch (DateTimeParseException error) {
            return earliest;
        }
    }
}
