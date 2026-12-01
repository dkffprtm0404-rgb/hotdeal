package com.example.hotdeal;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class DealPrices {

    private static final String FILE = "price-history.json";
    private static final String ARCHIVE_FILE = "/verified-past-prices.json";
    private static final Duration HISTORY_WINDOW = Duration.ofDays(90);
    private static final Duration REPOST_WINDOW = Duration.ofHours(24);
    private static final int MAX_OBSERVATIONS = 6000;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal NEAR_LOW = new BigDecimal("1.05");
    private static final Set<String> QUOTES = Set.of("KRW", "USD", "JPY", "GBP");
    private static final URI RATES = URI.create(
            "https://api.frankfurter.dev/v2/rates?base=EUR&quotes=USD,JPY,GBP,KRW&providers=ECB");

    record Condition(String title, String market, String shipping, String currency) {}
    private record ProductCondition(String product, String currency) {}
    record Observation(String postId, Condition condition, BigDecimal price, Instant postedAt) {}
    record Saved(List<Observation> observations) {}
    record Comparison(String position, String currency, BigDecimal previousLow, Instant lowestAt, int observedDays,
                      boolean matchedByProduct, boolean shippingIncluded, String lowestMarket) {}
    record Total(String market, String currency, BigDecimal amount, boolean standard) {}
    record ArchivedPrice(String market, String currency, BigDecimal amount, Instant postedAt, String payment, String url) {}
    record Hint(Comparison history, Long estimatedWon, LocalDate exchangeDate, Total total, List<ArchivedPrice> archived) {}
    private record ArchiveOffer(DealPost post, String payment) {}

    record Rates(LocalDate date, Map<String, BigDecimal> perEuro) {
        Long won(BigDecimal amount, String currency) {
            var foreign = currency.equals("EUR") ? BigDecimal.ONE : perEuro.get(currency);
            var krw = perEuro.get("KRW");
            if (currency.equals("KRW") || foreign == null || krw == null) return null;
            try {
                return amount.multiply(krw).divide(foreign, 0, RoundingMode.HALF_UP).longValueExact();
            } catch (ArithmeticException overflow) {
                return null;
            }
        }
    }

    private final LocalData data;
    private final JsonMapper mapper;
    private final Clock clock;
    private final boolean autoRefresh;
    private final Map<String, List<ArchivedPrice>> archivedByItem;
    private Map<String, Observation> observations = Map.of();
    private Map<Condition, List<Observation>> comparable = Map.of();
    private Map<ProductCondition, List<Observation>> comparableProducts = Map.of();
    private volatile Rates rates;
    private boolean savePending;

    DealPrices(LocalData data, JsonMapper mapper, Clock clock,
               @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh) {
        this.data = data;
        this.mapper = mapper;
        this.clock = clock;
        this.autoRefresh = autoRefresh;
        this.archivedByItem = readArchive();
        try {
            var saved = data.read(FILE, Saved.class);
            if (saved != null && saved.observations() != null) remember(trim(saved.observations(), clock.instant()));
        } catch (IOException failure) {
            LoggerFactory.getLogger(DealPrices.class).warn("저장된 핫딜 가격 이력을 읽을 수 없습니다.");
        }
    }

    synchronized void capture(List<DealPost> posts, Instant now) {
        var updated = new LinkedHashMap<>(observations);
        for (var post : posts) {
            var observation = observe(post);
            if (observation != null) updated.put(observation.postId(), observation);
        }
        updated = trim(updated.values(), now);
        if (!updated.equals(observations)) {
            remember(updated);
            savePending = true;
        }
        if (!savePending) return;
        try {
            data.write(FILE, new Saved(List.copyOf(observations.values())));
            savePending = false;
        } catch (IOException failure) {
            LoggerFactory.getLogger(DealPrices.class).warn("핫딜 가격 이력을 저장하지 못했습니다.");
        }
    }

    synchronized Map<String, Hint> view(List<DealGroups.Group> groups) {
        var currentRates = rates;
        if (currentRates != null && currentRates.date().isBefore(LocalDate.now(clock).minusDays(7))) currentRates = null;
        var hints = new HashMap<String, Hint>();
        for (var group : groups) {
            for (var post : group.posts()) {
                var observed = observe(post);
                var history = observed == null ? null : compare(observed, candidates(observed.condition()));
                var total = observed == null ? null : total(observed);
                var archive = archiveFor(post);
                Long estimate = null;
                var price = DealPost.priceKey(post.price());
                if (currentRates != null && !price.isEmpty()) {
                    var parts = price.split(":", 2);
                    estimate = currentRates.won(new BigDecimal(parts[1]), parts[0]);
                }
                if (history != null || estimate != null || total != null || !archive.isEmpty()) {
                    hints.put(post.id(), new Hint(history, estimate, estimate == null ? null : currentRates.date(), total, archive));
                }
            }
        }
        return hints;
    }

    private Map<String, List<ArchivedPrice>> readArchive() {
        try (var input = DealPrices.class.getResourceAsStream(ARCHIVE_FILE)) {
            if (input == null) return Map.of();
            var entries = mapper.readValue(input, ArchiveOffer[].class);
            if (entries == null) return Map.of();
            var grouped = new HashMap<String, List<ArchivedPrice>>();
            for (var record : entries) {
                if (record == null || !DealPost.valid(record.post()) || record.payment() == null || record.payment().isBlank()) continue;
                var post = record.post();
                var observed = observe(post);
                var product = observed == null ? null : ProductIdentity.itemKey(observed.condition().title());
                var delivered = observed == null ? null : total(observed);
                if (product == null || delivered == null) continue;
                var price = new ArchivedPrice(post.market(), delivered.currency(), delivered.amount(), post.postedAt(),
                        record.payment(), post.url());
                grouped.computeIfAbsent(product, ignored -> new ArrayList<>()).add(price);
            }
            return grouped;
        } catch (IOException | JacksonException failure) {
            LoggerFactory.getLogger(DealPrices.class).warn("검증된 과거 가격을 읽을 수 없습니다.");
            return Map.of();
        }
    }

    private List<ArchivedPrice> archiveFor(DealPost post) {
        if (archivedByItem.isEmpty()) return List.of();
        var product = DealGroups.itemKey(post);
        var earliest = post.postedAt().minus(HISTORY_WINDOW);
        return archivedByItem.getOrDefault(product, List.of()).stream()
                .filter(price -> !price.postedAt().isBefore(earliest) && price.postedAt().isBefore(post.postedAt()))
                .sorted(Comparator.comparing(ArchivedPrice::postedAt).reversed())
                .toList();
    }

    @Scheduled(initialDelay = 3_000, fixedDelay = 3_600_000)
    void refreshRates() {
        if (!autoRefresh) return;
        try {
            var response = PublicPage.read(RATES, 4096, "application/json");
            if (response.status() != 200) return;
            var fetched = parseRates(mapper.readTree(response.body()));
            if (fetched != null && !fetched.date().isAfter(LocalDate.now(clock))) rates = fetched;
        } catch (IOException | JacksonException | IllegalArgumentException ignored) {
            // Previously received reference rates remain available within their date limit.
        }
    }

    static Rates parseRates(JsonNode json) {
        if (json == null || !json.isArray()) return null;
        LocalDate date = null;
        var perEuro = new HashMap<String, BigDecimal>();
        for (var row : json) {
            var quote = row.path("quote").asText();
            if (!row.path("base").asText().equals("EUR") || !QUOTES.contains(quote) || !row.path("rate").isNumber()) continue;
            var rate = row.path("rate").decimalValue();
            if (rate.signum() <= 0) return null;
            LocalDate rowDate;
            try {
                rowDate = LocalDate.parse(row.path("date").asText());
            } catch (java.time.DateTimeException invalid) {
                return null;
            }
            if (date != null && !date.equals(rowDate)) return null;
            date = rowDate;
            if (perEuro.putIfAbsent(quote, rate) != null) return null;
        }
        return date != null && perEuro.containsKey("KRW") ? new Rates(date, Map.copyOf(perEuro)) : null;
    }

    static Observation observe(DealPost post) {
        var key = DealGroups.matchKey(post);
        if (key == null || key.shipping().isBlank()) return null;
        var price = key.price().split(":", 2);
        var condition = new Condition(key.title(), key.market(), key.shipping(), price[0]);
        return new Observation(post.id(), condition, new BigDecimal(price[1]), post.postedAt());
    }

    static Comparison compare(Observation current, List<Observation> history) {
        var earliest = current.postedAt().minus(HISTORY_WINDOW);
        var repostSince = current.postedAt().minus(REPOST_WINDOW);
        var terms = current.condition();
        var product = productCondition(terms);
        var shipping = shippingCharge(terms);
        var crossMarket = product != null && shipping != null && standardPrice(terms);
        var currentAmount = shipping == null ? current.price() : current.price().add(shipping);
        Observation minimum = null;
        BigDecimal minimumAmount = null;
        var days = new HashSet<LocalDate>();
        for (var past : history) {
            if (past.postId().equals(current.postId())
                    || past.postedAt().isBefore(earliest) || !past.postedAt().isBefore(current.postedAt())) continue;
            var previousTerms = past.condition();
            var previousShipping = shipping == null ? null : shippingCharge(previousTerms);
            if (!previousTerms.equals(terms)) {
                if (product == null || !product.equals(productCondition(previousTerms))) continue;
                var sameMarketAndShipping = terms.market().equals(previousTerms.market())
                        && terms.shipping().equals(previousTerms.shipping());
                if (!sameMarketAndShipping && (!crossMarket || previousShipping == null || !standardPrice(previousTerms))) continue;
            }
            if (!past.postedAt().isBefore(repostSince) && sameOffer(current, past)) continue;
            var amount = previousShipping == null ? past.price() : past.price().add(previousShipping);
            days.add(past.postedAt().atZone(KST).toLocalDate());
            if (minimum == null || amount.compareTo(minimumAmount) < 0
                    || (amount.compareTo(minimumAmount) == 0 && past.postedAt().isAfter(minimum.postedAt()))) {
                minimum = past;
                minimumAmount = amount;
            }
        }
        if (minimum == null) return null;
        int relation = currentAmount.compareTo(minimumAmount);
        var position = relation < 0 ? "LOWER" : relation == 0 ? "MATCH"
                : currentAmount.compareTo(minimumAmount.multiply(NEAR_LOW)) <= 0 ? "NEAR" : "ABOVE";
        return new Comparison(position, terms.currency(), minimumAmount, minimum.postedAt(), days.size(),
                !terms.equals(minimum.condition()), shipping != null, minimum.condition().market());
    }

    private static boolean sameOffer(Observation current, Observation previous) {
        var currentTerms = current.condition();
        var previousTerms = previous.condition();
        return retailerKey(currentTerms.market()).equals(retailerKey(previousTerms.market()))
                && currentTerms.shipping().equals(previousTerms.shipping())
                && current.price().compareTo(previous.price()) == 0;
    }

    private static String retailerKey(String market) {
        return switch (market) {
            case "롯데온" -> "롯데on";
            case "마켓컬리" -> "컬리";
            default -> market;
        };
    }

    private static Total total(Observation observed) {
        var condition = observed.condition();
        var shipping = shippingCharge(condition);
        return shipping == null ? null : new Total(condition.market(), condition.currency(), observed.price().add(shipping),
                standardPrice(condition));
    }

    private static boolean standardPrice(Condition condition) {
        return !condition.market().contains("와우") && ProductIdentity.standardPrice(condition.title());
    }

    private static BigDecimal shippingCharge(Condition condition) {
        if (condition.shipping().equals("무료")) return BigDecimal.ZERO;
        var shipping = DealPost.priceKey(condition.shipping()).split(":", 2);
        return shipping[0].equals(condition.currency()) ? new BigDecimal(shipping[1]) : null;
    }

    private List<Observation> candidates(Condition condition) {
        var exact = comparable.getOrDefault(condition, List.of());
        var product = productCondition(condition);
        if (product == null) return exact;
        var otherTitles = comparableProducts.getOrDefault(product, List.of());
        return Stream.concat(exact.stream(), otherTitles.stream()).distinct().toList();
    }

    private static ProductCondition productCondition(Condition condition) {
        var product = ProductIdentity.fromTitle(condition.title());
        return product == null ? null : new ProductCondition(product, condition.currency());
    }

    private void remember(Map<String, Observation> updated) {
        observations = updated;
        comparable = updated.values().stream().collect(Collectors.groupingBy(Observation::condition));
        var byProduct = new HashMap<ProductCondition, List<Observation>>();
        for (var entry : updated.values()) {
            var product = productCondition(entry.condition());
            if (product != null) byProduct.computeIfAbsent(product, ignored -> new ArrayList<>()).add(entry);
        }
        comparableProducts = byProduct;
    }

    private static LinkedHashMap<String, Observation> trim(Iterable<Observation> entries, Instant now) {
        var cutoff = now.minus(HISTORY_WINDOW);
        var recent = new ArrayList<Observation>();
        for (var entry : entries) {
            if (entry != null && entry.postId() != null && entry.condition() != null && entry.price() != null
                    && entry.price().signum() >= 0 && entry.postedAt() != null
                    && !entry.postedAt().isBefore(cutoff) && !entry.postedAt().isAfter(now)) recent.add(entry);
        }
        recent.sort(Comparator.comparing(Observation::postedAt).reversed().thenComparing(Observation::postId));
        var trimmed = new LinkedHashMap<String, Observation>();
        recent.stream().limit(MAX_OBSERVATIONS).forEach(entry -> trimmed.putIfAbsent(entry.postId(), entry));
        return trimmed;
    }
}
