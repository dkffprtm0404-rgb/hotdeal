package com.example.hotdeal;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class DealEvidence {

    private static final Duration RECENT = Duration.ofMinutes(12);
    private static final Duration MANUAL_CACHE = Duration.ofMinutes(1);
    private static final Duration SCAN_WINDOW = Duration.ofHours(6);
    private static final Duration COMMENT_INTERVAL = Duration.ofSeconds(90);
    private static final Duration STOCK_INTERVAL = Duration.ofMinutes(10);
    private static final Duration STOCK_VALID = Duration.ofMinutes(30);
    private static final Duration LINK_INTERVAL = Duration.ofMinutes(15);
    private static final int COMMENTS_PER_SOURCE = 4;
    private static final int STOCK_BATCH = 6;
    private static final int MAX_RESULTS = 600;
    private static final int MAX_COMMENTS = 40;
    private static final int MAX_HTML_BYTES = 1_500_000;
    private static final String UNKNOWN = "UNKNOWN";
    private static final String OPEN = "OPEN";
    private static final String ENDED = "ENDED";
    private static final Set<String> STOCK_SOURCES = Set.of("fmkorea", "arca", "quasarzone");
    private static final Set<String> STOCK_MARKETS = Set.of("11번가", "11st", "롯데on", "롯데온", "컬리", "마켓컬리");
    private static final Map<String, List<String>> IMAGE_ROOTS = Map.of(
            "arca", List.of("https://ac.arca.live/"),
            "fmkorea", List.of("https://image.fmkorea.com/files/attach/", "https://ext.fmkorea.org/files/attach/"),
            "quasarzone", List.of("https://img2.quasarzone.com/qb_saleinfo/", "https://img2.quasarzone.com/editor/"),
            "ruliweb", List.of("https://i1.ruliweb.com/ori/", "https://i2.ruliweb.com/ori/", "https://i3.ruliweb.com/ori/",
                    "https://i1.ruliweb.com/img/", "https://i2.ruliweb.com/img/", "https://i3.ruliweb.com/img/"),
            "clien", List.of("https://edgio.clien.net/F01/"));
    private static final Reactions NO_REACTIONS = new Reactions(0, 0, 0, 0, 0, 0, false);

    private static final Pattern JSON_LD = Pattern.compile(
            "<script\\b[^>]*\\btype\\s*=\\s*[\"']application/ld\\+json[\"'][^>]*>(.*?)</script\\s*>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern QZ_STATUS = Pattern.compile(
            "<h1\\b[^>]*class=\"v2-view-head__title[^\"]*\"[^>]*>\\s*<span\\b[^>]*class=\"label[^\"]*\"[^>]*>\\s*([^<]+)");
    private static final Pattern OG_TITLE = Pattern.compile(
            "<meta\\b[^>]*property=\"og:title\"\\s+content=\"([^\"]*)\"");
    private static final Pattern OG_IMAGE = Pattern.compile(
            "<meta\\b(?=[^>]*\\sproperty\\s*=\\s*[\"']og:image[\"'])"
                    + "[^>]*?\\scontent\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMG_SRC = Pattern.compile(
            "<img\\b[^>]*?\\ssrc\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_PATH = Pattern.compile(
            "/[a-z0-9_/-]+(?:\\.[a-z0-9_-]+)*\\.(?:avif|gif|jpe?g|png|webp)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENDED_TITLE = Pattern.compile(
            "^(?:\\[(?:품절|종료|마감|판매\\s*종료)\\]|(?:품절|판매\\s*종료)\\s*:)|(?:\\[(?:품절|종료|마감|판매\\s*종료)\\]|\\((?:품절|종료|마감|판매\\s*종료)\\))$");
    private static final Pattern WHATDEAL_STATE = Pattern.compile(
            "<section\\b[^>]*class=\"deal-sum\"[^>]*>.*?<dt>상태</dt>\\s*<dd>\\s*<span\\b[^>]*>([^<]+)",
            Pattern.DOTALL);
    private static final Pattern ARCA_MESSAGE = Pattern.compile(
            "<div\\b[^>]*class=\"message\"[^>]*>\\s*<div\\b[^>]*class=\"text[^\"]*\"[^>]*>(.*?)</div>",
            Pattern.DOTALL);
    private static final Pattern FMKOREA_MESSAGE = Pattern.compile(
            "<div\\b[^>]*class=\"comment_\\d+_\\d+\\s+xe_content[^\"]*\"[^>]*>(.*?)</div>",
            Pattern.DOTALL);
    private static final Pattern ARCA_OPTIONS = Pattern.compile(
            "<table\\b[^>]*class=\"[^\"]*\\barticle-options\\b[^\"]*\"[^>]*>(.*?)</table>", Pattern.DOTALL);
    private static final Pattern ARCA_LINK = Pattern.compile(
            "<tr\\b[^>]*>\\s*<td\\b[^>]*class=\"displayName\"[^>]*>\\s*<span>링크</span>.*?</td>"
                    + "\\s*<td\\b[^>]*>(.*?)</td>", Pattern.DOTALL);
    private static final Pattern FMKOREA_OPTIONS = Pattern.compile(
            "<table\\b[^>]*class=\"hotdeal_table\"[^>]*>(.*?)</table>", Pattern.DOTALL);
    private static final Pattern ARCA_PRICE_FIELD = Pattern.compile(
            "<td\\b[^>]*class=\"displayName\"[^>]*>\\s*<span>(가격|배송비)</span>\\s*</td>\\s*<td\\b[^>]*>(.*?)</td>",
            Pattern.DOTALL);
    private static final Pattern ARCA_BODY = Pattern.compile(
            "<div\\b[^>]*class=\"[^\"]*\\barticle-content\\b[^\"]*\"[^>]*>");
    private static final Pattern FMKOREA_BODY = Pattern.compile(
            "<div\\b[^>]*class=\"document_(\\d+)_\\d+\\s+xe_content[^\"]*\"[^>]*>");
    private static final Pattern DIV_TAG = Pattern.compile("</?div\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINE_BREAK = Pattern.compile("<br\\b[^>]*>|</(?:div|p|li)\\s*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANCHOR = Pattern.compile("<a\\b([^>]*)>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern HREF = Pattern.compile("\\bhref\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern FMKOREA_LINK_ID = Pattern.compile("\\bdata-document_srl=\"(\\d+)\"");
    private static final Pattern MARKUP = Pattern.compile("<[^>]*>");

    record Reactions(int sampled, int positive, int goodPrice, int bought, int goodTaste, int warning,
                     boolean recommended) {}
    record Result(String boardStatus, String statusBasis, String stock, String stockMarket,
                  Reactions reactions, Instant checkedAt, Instant stockCheckedAt,
                  Instant expiresAt, boolean saleExpired, MerchantStock.Price increasedPrice, String imageUrl) {}
    record Article(String status, Reactions reactions, URI merchant, Instant expiresAt,
                   boolean conditionalPrice, String imageUrl) {}
    record OriginalDeal(String body, String price, String shipping) {}
    private record Entry(Article article, String basis, Instant checkedAt, boolean manual, Instant merchantSeenAt) {}
    private record Stock(String status, Instant attemptedAt, Instant verifiedAt, MerchantStock.Price price) {}
    private record PriceWatch(URI product, String title, String priceKey, Instant postedAt) {}
    private record SalePrice(PriceWatch watch, MerchantStock.Price increasedPrice) {}
    private record StockCandidate(DealPost post, Instant lastAttempt) {}

    @FunctionalInterface
    interface PageReader {
        PublicPage.Response read(URI uri, int maxBytes, String accept) throws IOException;
    }

    private final RadarService radar;
    private final JsonMapper mapper;
    private final Clock clock;
    private final boolean autoRefresh;
    private final PageReader pages;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final LinkedHashMap<URI, Stock> stocks = new LinkedHashMap<>();
    private final LinkedHashMap<String, SalePrice> salePrices = new LinkedHashMap<>();
    private final Map<String, Instant> pauseUntil = new HashMap<>();
    private final AtomicBoolean reading = new AtomicBoolean();
    private final AtomicBoolean scanning = new AtomicBoolean();
    private Instant nextCommentScan = Instant.EPOCH;

    @Autowired
    DealEvidence(RadarService radar, JsonMapper mapper, Clock clock,
                 @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh) {
        this(radar, mapper, clock, autoRefresh, PublicPage::read);
    }

    DealEvidence(RadarService radar, JsonMapper mapper, Clock clock, boolean autoRefresh, PageReader pages) {
        this.radar = radar;
        this.mapper = mapper;
        this.clock = clock;
        this.autoRefresh = autoRefresh;
        this.pages = pages;
    }

    synchronized Map<String, Result> view(List<DealGroups.Group> deals) {
        return view(deals, Map.of());
    }

    synchronized Map<String, Result> view(List<DealGroups.Group> deals, Map<String, String> images) {
        var now = clock.instant();
        var results = new HashMap<String, Result>();
        for (var group : deals) {
            for (var post : group.posts()) {
                var entry = entries.get(post.id());
                var result = withImage(result(post, entry, now), images.get(post.id()));
                if ((entry != null && entry.checkedAt().isAfter(now.minus(RECENT))) || result.stockCheckedAt() != null
                        || result.expiresAt() != null || result.increasedPrice() != null || result.imageUrl() != null) {
                    results.put(post.id(), result);
                }
            }
        }
        return results;
    }

    static Result withImage(Result result, String imageUrl) {
        if (imageUrl == null) return result;
        if (result == null) {
            return new Result(UNKNOWN, null, UNKNOWN, null, NO_REACTIONS, null, null, null, false, null, imageUrl);
        }
        return new Result(result.boardStatus(), result.statusBasis(), result.stock(), result.stockMarket(),
                result.reactions(), result.checkedAt(), result.stockCheckedAt(), result.expiresAt(),
                result.saleExpired(), result.increasedPrice(), imageUrl);
    }

    @Scheduled(initialDelay = 8_000, fixedDelay = 45_000)
    void schedule() {
        if (!autoRefresh || !scanning.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                var groups = radar.status().deals();
                scanStock(groups);
                var now = clock.instant();
                if (!now.isBefore(nextCommentScan)) {
                    nextCommentScan = now.plus(COMMENT_INTERVAL);
                    scanComments(groups, now);
                }
            } finally {
                scanning.set(false);
            }
        });
    }

    void scanComments(List<DealGroups.Group> groups, Instant now) {
        var scannedBySource = new HashMap<String, Integer>();
        for (var post : commentCandidates(groups, now)) {
            var source = post.source();
            if (scannedBySource.getOrDefault(source, 0) >= COMMENTS_PER_SOURCE) continue;
            if (inspect(post, false) == null) return;
            scannedBySource.merge(source, 1, Integer::sum);
        }
    }

    private synchronized List<DealPost> commentCandidates(List<DealGroups.Group> groups, Instant now) {
        var cutoff = now.minus(SCAN_WINDOW);
        return groups.stream().flatMap(group -> group.posts().stream())
                .filter(post -> !post.source().equals("ppomppu") && !post.postedAt().isBefore(cutoff))
                .filter(post -> !articleRecent(post.id(), now))
                .sorted(Comparator.comparing((DealPost post) -> {
                    var entry = entries.get(post.id());
                    return entry == null ? Instant.EPOCH : entry.checkedAt();
                }).thenComparing(DealPost::postedAt, Comparator.reverseOrder()))
                .toList();
    }

    private synchronized boolean articleRecent(String id, Instant now) {
        var entry = entries.get(id);
        return entry != null && entry.checkedAt().isAfter(now.minus(RECENT));
    }

    void scanStock(List<DealGroups.Group> groups) {
        for (var candidate : stockCandidates(groups, clock.instant())) inspect(candidate.post(), false, true);
        synchronized (this) {
            var now = clock.instant();
            for (var group : groups) {
                for (var post : group.posts()) recordSalePrice(post, entries.get(post.id()), now);
            }
        }
    }

    private synchronized List<StockCandidate> stockCandidates(List<DealGroups.Group> groups, Instant now) {
        var candidates = new ArrayList<StockCandidate>();
        var products = new HashSet<URI>();
        var cutoff = now.minus(STOCK_INTERVAL);
        for (var group : groups) {
            for (var post : group.posts()) {
                if (!STOCK_SOURCES.contains(post.source())) continue;
                var entry = entries.get(post.id());
                var deadline = expiresAt(post, entry);
                if (deadline != null && !now.isBefore(deadline)) continue;
                if (entry != null && entry.article().status().equals(ENDED) && articleRecent(post.id(), now)) continue;
                var merchant = entry == null ? null : entry.article().merchant();
                if (merchant == null) {
                    if (!STOCK_MARKETS.contains(DealGroups.fold(post.market())) || articleRecent(post.id(), now)) continue;
                    candidates.add(new StockCandidate(post, entry == null ? Instant.EPOCH : entry.checkedAt()));
                } else {
                    var stock = stocks.get(merchant);
                    var lastAttempt = stock == null ? Instant.EPOCH : stock.attemptedAt();
                    if (!entry.merchantSeenAt().isAfter(now.minus(LINK_INTERVAL)) && !articleRecent(post.id(), now)) {
                        candidates.add(new StockCandidate(post, entry.checkedAt()));
                    } else if (entry.merchantSeenAt().isAfter(now.minus(STOCK_VALID))
                            && !lastAttempt.isAfter(cutoff) && products.add(merchant)) {
                        candidates.add(new StockCandidate(post, lastAttempt));
                    }
                }
            }
        }
        return candidates.stream().sorted(Comparator.comparing(StockCandidate::lastAttempt)
                        .thenComparing(candidate -> candidate.post().postedAt(), Comparator.reverseOrder()))
                .limit(STOCK_BATCH).toList();
    }

    Result inspect(DealPost post, boolean manual) {
        return inspect(post, manual, manual);
    }

    private Result inspect(DealPost post, boolean manual, boolean checkStock) {
        if (!DealPost.valid(post)) return null;
        if (!reading.compareAndSet(false, true)) return null;
        try {
            Entry entry;
            synchronized (this) {
                entry = entries.get(post.id());
            }
            var cutoff = clock.instant().minus(manual ? MANUAL_CACHE : RECENT);
            if (entry == null || !entry.checkedAt().isAfter(cutoff) || (manual && !entry.manual())) {
                entry = readArticle(post, manual, entry);
                synchronized (this) {
                    entries.putLast(post.id(), entry);
                    if (entries.size() > MAX_RESULTS) entries.pollFirstEntry();
                }
            }
            var merchant = entry.article().merchant();
            if (checkStock && merchant != null && entry.merchantSeenAt().isAfter(clock.instant().minus(STOCK_VALID))
                    && (manual || !entry.article().status().equals(ENDED))) {
                checkMerchant(merchant, manual);
            }
            synchronized (this) {
                var now = clock.instant();
                if (checkStock) recordSalePrice(post, entry, now);
                return result(post, entry, now);
            }
        } finally {
            reading.set(false);
        }
    }

    private Entry readArticle(DealPost post, boolean manual, Entry previous) {
        var expected = URI.create(post.url());
        var page = post.source().equals("ppomppu") ? null : request(expected);
        var loaded = page != null && page.status() == 200;
        var article = article(mapper, post.source(), expected, loaded ? page.body() : "", post.postedAt());
        var status = article.status();
        String basis = status.equals(UNKNOWN) ? null : "COMMUNITY";
        if (manual && status.equals(UNKNOWN)) {
            status = whatDealStatus(post);
            if (!status.equals(UNKNOWN)) basis = "WHATDEAL";
        }
        var now = clock.instant();
        var merchantSeenAt = article.merchant() == null ? null : now;
        if (!loaded && (page == null || page.status() == 429 || page.status() >= 500) && previous != null) {
            article = new Article(status, article.reactions(), previous.article().merchant(), previous.article().expiresAt(),
                    previous.article().conditionalPrice(), previous.article().imageUrl());
            merchantSeenAt = previous.merchantSeenAt();
        } else if (!article.status().equals(status)) {
            article = new Article(status, article.reactions(), article.merchant(), article.expiresAt(),
                    article.conditionalPrice(), article.imageUrl());
        }
        return new Entry(article, basis, now, manual, merchantSeenAt);
    }

    private void checkMerchant(URI merchant, boolean manual) {
        var now = clock.instant();
        Stock previous;
        synchronized (this) {
            previous = stocks.get(merchant);
        }
        var interval = manual ? MANUAL_CACHE : STOCK_INTERVAL;
        if (previous != null && previous.attemptedAt().isAfter(now.minus(interval))) return;
        var listing = merchantListing(mapper, merchant, html(merchant));
        var status = listing.stock();
        now = clock.instant();
        var stock = status.equals(UNKNOWN) && previous != null
                ? new Stock(previous.status(), now, previous.verifiedAt(), null)
                : new Stock(status, now, status.equals(UNKNOWN) ? null : now, listing.price());
        synchronized (this) {
            stocks.putLast(merchant, stock);
            if (stocks.size() > MAX_RESULTS) stocks.pollFirstEntry();
        }
    }

    private void recordSalePrice(DealPost post, Entry entry, Instant now) {
        var watch = priceWatch(post, entry);
        var previous = salePrices.get(post.id());
        if (previous != null && !previous.watch().equals(watch)) {
            salePrices.remove(post.id());
            previous = null;
        }
        if (watch == null || !entry.merchantSeenAt().isAfter(now.minus(STOCK_VALID))) return;
        var stock = stocks.get(watch.product());
        if (stock == null || stock.price() == null || stock.attemptedAt().isBefore(watch.postedAt())
                || !stock.attemptedAt().isAfter(now.minus(STOCK_VALID))) return;

        var price = stock.price();
        var priceKey = watch.priceKey().split(":", 2);
        if (!price.currency().equals(priceKey[0])) return;
        var increased = price.amount().compareTo(new BigDecimal(priceKey[1])) > 0;
        if (increased && previous == null) return;
        salePrices.putLast(post.id(), new SalePrice(watch, increased ? price : null));
        if (salePrices.size() > MAX_RESULTS) salePrices.pollFirstEntry();
    }

    private static PriceWatch priceWatch(DealPost post, Entry entry) {
        if (entry == null || entry.article().merchant() == null || entry.article().conditionalPrice()
                || !ProductIdentity.standardPrice(DealGroups.fold(post.title()))
                || DealGroups.fold(post.market()).contains("와우")) return null;
        var key = DealPost.priceKey(post.price());
        return key.isEmpty() || key.equals("KRW:0") ? null
                : new PriceWatch(entry.article().merchant(), post.title(), key, post.postedAt());
    }

    private static Instant expiresAt(DealPost post, Entry entry) {
        if (entry != null && entry.article().expiresAt() != null) return entry.article().expiresAt();
        return DealDeadline.fromTitle(post.title(), post.postedAt());
    }

    private Result result(DealPost post, Entry entry, Instant now) {
        var merchant = entry == null ? null : entry.article().merchant();
        var stock = stocks.get(merchant);
        var confirmed = stock != null && stock.verifiedAt() != null
                && entry.merchantSeenAt().isAfter(now.minus(STOCK_VALID))
                && stock.verifiedAt().isAfter(now.minus(STOCK_VALID));
        var recent = entry != null && entry.checkedAt().isAfter(now.minus(RECENT));
        var deadline = expiresAt(post, entry);
        var sale = salePrices.get(post.id());
        var increased = sale != null && sale.watch().equals(priceWatch(post, entry)) ? sale.increasedPrice() : null;
        return new Result(recent ? entry.article().status() : UNKNOWN, recent ? entry.basis() : null,
                confirmed ? stock.status() : UNKNOWN, MerchantStock.storeLabel(merchant),
                recent ? entry.article().reactions() : NO_REACTIONS, entry == null ? null : entry.checkedAt(),
                confirmed ? stock.verifiedAt() : null, deadline, deadline != null && !now.isBefore(deadline),
                increased, entry == null ? null : entry.article().imageUrl());
    }

    private String whatDealStatus(DealPost post) {
        var id = post.id().substring(post.id().indexOf(':') + 1);
        var prefix = post.source().equals("quasarzone") ? "quasarzone_sale" : post.source();
        var path = "/share/" + prefix + "_" + id;
        var address = URI.create("https://whatdeal.kr" + path);
        var response = request(address);
        if (response == null) return UNKNOWN;
        if (response.status() == 200) return state(capture(WHATDEAL_STATE, response.body()));
        if (response.status() < 300 || response.status() >= 400 || response.location() == null) return UNKNOWN;
        try {
            var canonical = address.resolve(response.location());
            if (!"https".equals(canonical.getScheme()) || !"whatdeal.kr".equals(canonical.getHost())
                    || canonical.getUserInfo() != null || canonical.getPort() != -1
                    || !canonical.getRawPath().startsWith(path + "/")) return UNKNOWN;
            return state(capture(WHATDEAL_STATE, html(canonical)));
        } catch (IllegalArgumentException invalid) {
            return UNKNOWN;
        }
    }

    private String html(URI uri) {
        var response = request(uri);
        return response != null && response.status() == 200 ? response.body() : "";
    }

    private PublicPage.Response request(URI uri) {
        var host = uri.getHost();
        synchronized (this) {
            if (pauseUntil.getOrDefault(host, Instant.EPOCH).isAfter(clock.instant())) return null;
        }
        try {
            var response = pages.read(uri, MAX_HTML_BYTES, "text/html");
            if (response.status() == 429 || response.status() == 503) {
                synchronized (this) {
                    pauseUntil.put(host, clock.instant().plus(retryDelay(response.retryAfter(), clock.instant())));
                }
            }
            return response;
        } catch (IOException failure) {
            return null;
        }
    }

    static Article article(JsonMapper mapper, String source, URI expected, String html) {
        return article(mapper, source, expected, html, null);
    }

    static Article article(JsonMapper mapper, String source, URI expected, String html, Instant postedAt) {
        var nodes = structured(mapper, html);
        var forum = nodes.stream().filter(node -> node.path("@type").asText().equals("DiscussionForumPosting")
                && sameArticle(source, expected, node.path("url").asText())).findFirst();
        var status = source.equals("quasarzone") ? state(capture(QZ_STATUS, html)) : UNKNOWN;
        var title = forum.map(node -> node.path("headline").asText()).orElseGet(() -> capture(OG_TITLE, html));
        title = clean(title).replaceFirst("\\s+- 핫딜 채널$", "");
        if (status.equals(UNKNOWN) && ENDED_TITLE.matcher(title).find()) {
            status = ENDED;
        }

        List<String> comments = switch (source) {
            case "arca" -> messages(ARCA_MESSAGE, html);
            case "fmkorea" -> messages(FMKOREA_MESSAGE, html);
            default -> forum.map(DealEvidence::forumComments).orElseGet(List::of);
        };
        var merchant = switch (source) {
            case "quasarzone" -> forum.isPresent() ? MerchantStock.linkedProduct(nodes) : null;
            case "arca" -> articleProduct(capture(ARCA_LINK, capture(ARCA_OPTIONS, html)), null);
            case "fmkorea" -> articleProduct(capture(FMKOREA_OPTIONS, html), expected.getPath());
            default -> null;
        };
        var body = dealBody(source, expected, html, forum.map(node -> node.path("text").asText()).orElse(""));
        var bodyText = HtmlUtils.htmlUnescape(MARKUP.matcher(LINE_BREAK.matcher(body).replaceAll("\n")).replaceAll(" "));
        var deadline = DealDeadline.fromTitle(title, postedAt);
        if (deadline == null) deadline = DealDeadline.fromBody(bodyText, postedAt);
        var conditionalPrice = !ProductIdentity.standardPrice(DealGroups.fold(title))
                || !ProductIdentity.standardPrice(DealGroups.fold(bodyText));
        return new Article(status, reactions(comments), merchant, deadline, conditionalPrice, articleImage(source, expected, html));
    }

    static String merchantStock(JsonMapper mapper, URI product, String html) {
        return merchantListing(mapper, product, html).stock();
    }

    static MerchantStock.Listing merchantListing(JsonMapper mapper, URI product, String html) {
        return MerchantStock.read(mapper, product, structured(mapper, html), html);
    }

    static OriginalDeal originalDeal(JsonMapper mapper, DealPost post, String html) {
        var expected = URI.create(post.url());
        var source = post.source();
        var forumText = switch (source) {
            case "arca", "fmkorea", "ppomppu" -> "";
            default -> structured(mapper, html).stream()
                    .filter(node -> "DiscussionForumPosting".equals(node.path("@type").asText())
                            && sameArticle(source, expected, node.path("url").asText()))
                    .map(node -> node.path("text").asText())
                    .findFirst().orElse("");
        };
        var price = "";
        var shipping = "";
        if (source.equals("arca")) {
            var fields = ARCA_PRICE_FIELD.matcher(capture(ARCA_OPTIONS, html));
            while (fields.find()) {
                if (fields.group(1).equals("가격")) price = clean(fields.group(2));
                else shipping = clean(fields.group(2));
            }
        }
        return new OriginalDeal(dealBody(source, expected, html, forumText), price, shipping);
    }

    private static String dealBody(String source, URI expected, String html, String forumText) {
        return switch (source) {
            case "arca" -> divContent(ARCA_BODY, html, null);
            case "fmkorea" -> divContent(FMKOREA_BODY, html, expected.getPath().substring(1));
            default -> forumText;
        };
    }

    private static String divContent(Pattern marker, String html, String id) {
        var start = marker.matcher(html);
        if (!start.find() || (id != null && !id.equals(start.group(1)))) return "";
        var tags = DIV_TAG.matcher(html).region(start.end(), html.length());
        int depth = 1;
        while (tags.find()) {
            depth += html.charAt(tags.start() + 1) == '/' ? -1 : 1;
            if (depth == 0) return html.substring(start.end(), tags.start());
        }
        return "";
    }

    static String imageSources() {
        return String.join(" ", java.util.stream.Stream.concat(
                IMAGE_ROOTS.values().stream().flatMap(List::stream),
                java.util.stream.Stream.of(WhatDealImages.IMAGE_ROOT, DealbagoTossDeals.IMAGE_ROOT)).sorted().toList());
    }

    private static String articleImage(String source, URI article, String html) {
        var roots = IMAGE_ROOTS.get(source);
        if (roots == null) return null;
        var images = OG_IMAGE.matcher(html);
        while (images.find()) {
            var image = imageAddress(article, images);
            if (image == null) continue;
            var url = image.toString();
            if (isSourceImage(source, image)) {
                return source.equals("clien") ? clienThumbnail(article, image, html) : url;
            }
        }
        return null;
    }

    static boolean isSourceImage(String source, URI image) {
        var roots = IMAGE_ROOTS.get(source);
        var path = image.getRawPath();
        return roots != null && path != null && image.normalize().equals(image) && IMAGE_PATH.matcher(path).matches()
                && roots.stream().anyMatch(image.toString()::startsWith);
    }

    private static String clienThumbnail(URI article, URI image, String html) {
        if (image.getRawQuery() == null) {
            var scaledPrefix = image.getScheme() + "://" + image.getRawAuthority() + image.getRawPath() + "?scale=";
            var images = IMG_SRC.matcher(html);
            while (images.find()) {
                var published = imageAddress(article, images);
                if (published != null && published.toString().startsWith(scaledPrefix)) return published.toString();
            }
        }
        return image.toString();
    }

    private static URI imageAddress(URI article, Matcher tag) {
        var value = tag.group(1) == null ? tag.group(2) : tag.group(1);
        try {
            return article.resolve(HtmlUtils.htmlUnescape(value).strip());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static Reactions reactions(List<String> comments) {
        return CommentReactions.analyze(comments);
    }

    static List<JsonNode> structured(JsonMapper mapper, String html) {
        var result = new ArrayList<JsonNode>();
        var scripts = JSON_LD.matcher(html);
        while (scripts.find()) {
            try {
                var node = mapper.readTree(scripts.group(1));
                if (node == null) continue;
                if (node.isArray()) node.forEach(result::add);
                else if (node.path("@graph").isArray()) node.path("@graph").forEach(result::add);
                else result.add(node);
            } catch (JacksonException ignored) {
                // Each JSON-LD block is independent.
            }
        }
        return result;
    }

    private static List<String> forumComments(JsonNode forum) {
        var texts = new ArrayList<String>();
        for (var comment : forum.path("comment")) {
            var text = comment.path("text").asText();
            if (!text.isBlank()) texts.add(text);
            if (texts.size() >= MAX_COMMENTS) break;
        }
        return texts;
    }

    private static List<String> messages(Pattern pattern, String html) {
        var texts = new ArrayList<String>();
        var matches = pattern.matcher(html);
        while (texts.size() < MAX_COMMENTS && matches.find()) texts.add(matches.group(1));
        return texts;
    }

    private static URI articleProduct(String section, String fmkoreaPath) {
        var products = new HashSet<URI>();
        var links = ANCHOR.matcher(section);
        while (links.find()) {
            var attributes = links.group(1);
            if (fmkoreaPath != null && !fmkoreaPath.equals("/" + capture(FMKOREA_LINK_ID, attributes))) continue;
            var textLink = MerchantStock.productLink(clean(links.group(2)));
            var hrefLink = MerchantStock.productLink(HtmlUtils.htmlUnescape(capture(HREF, attributes)));
            if (textLink != null) products.add(textLink);
            if (hrefLink != null) products.add(hrefLink);
        }
        return products.size() == 1 ? products.iterator().next() : null;
    }

    private static boolean sameArticle(String source, URI expected, String canonical) {
        try {
            var link = URI.create(canonical);
            var sameHost = expected.getHost().equals(link.getHost())
                    || (source.equals("ruliweb") && "m.ruliweb.com".equals(link.getHost()));
            return sameHost && expected.getPath().equals(link.getPath());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String state(String marker) {
        var text = clean(marker).replaceAll("\\s+", "");
        return switch (text) {
            case "진행중", "판매중" -> OPEN;
            case "종료", "품절", "마감", "판매종료" -> ENDED;
            default -> UNKNOWN;
        };
    }

    static String capture(Pattern pattern, String html) {
        var match = pattern.matcher(html);
        return match.find() ? match.group(1) : "";
    }

    static String clean(String html) {
        return HtmlUtils.htmlUnescape(MARKUP.matcher(html).replaceAll(" ")).replaceAll("(?U)\\s+", " ").strip();
    }

    static Duration retryDelay(String header, Instant now) {
        if (header == null) return Duration.ofMinutes(10);
        try {
            var wait = header.matches("\\d+") ? Duration.ofSeconds(Long.parseLong(header))
                    : Duration.between(now, ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            if (wait.isPositive()) return wait.compareTo(Duration.ofDays(1)) > 0 ? Duration.ofDays(1) : wait;
        } catch (java.time.DateTimeException | NumberFormatException ignored) {
            // Unrecognized retry dates use the default pause.
        }
        return Duration.ofMinutes(10);
    }
}
