package com.example.hotdeal;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.json.JsonMapper;

@Component
class WhatDealHistory {

    private static final URI SITE = URI.create("https://whatdeal.kr");
    private static final int MAX_HTML = 1_000_000;
    private static final int MAX_PAST_PAGES = 16;
    private static final Duration RETRY = Duration.ofMinutes(5);
    private static final Duration INDEX_RETRY = Duration.ofMinutes(20);
    private static final Pattern SHARE_PATH = Pattern.compile(
            "/share/(fmkorea|arca|quasarzone_sale|ppomppu|ruliweb|clien)_(\\d{1,16})(?:/[^/]*)?");
    private static final Pattern PAST = Pattern.compile(
            "<section\\b[^>]*\\sid=[\"']past[\"'][^>]*>(.*?)</section>", Pattern.DOTALL);
    private static final Pattern PAST_LIST = Pattern.compile(
            "<ul\\b[^>]*\\bclass=[\"']pd-list[\"'][^>]*>(.*?)</ul>", Pattern.DOTALL);
    private static final Pattern LINK = Pattern.compile("<a\\b[^>]*\\shref=[\"']([^\"']+)[\"']");
    private static final Pattern TITLE = Pattern.compile(
            "<h1\\b[^>]*\\bclass=[\"']bb-title[\"'][^>]*>(.*?)</h1>", Pattern.DOTALL);
    private static final Pattern PRICE = Pattern.compile(
            "<div\\b[^>]*\\bclass=[\"']bb-price(?:\\s[^\"']*)?[\"'][^>]*>(.*?)</div>", Pattern.DOTALL);
    private static final Pattern CHIPS = Pattern.compile(
            "<div\\b[^>]*\\bclass=[\"']bb-chips[\"'][^>]*>(.*?)</div>", Pattern.DOTALL);
    private static final Pattern SHIPPING = Pattern.compile(
            ">local_shipping</span>\\s*([^<]+)</span>");
    private static final Pattern EXCERPT = Pattern.compile(
            "<blockquote\\b[^>]*\\bclass=[\"']src-text[\"'][^>]*\\scite=[\"']([^\"']+)[\"'][^>]*>(.*?)</blockquote>",
            Pattern.DOTALL);
    private static final Pattern STANDARD_TERMS = Pattern.compile(
            "별도(?:카드(?:할인)?|쿠폰|멤버십)(?:적용)?없이|(?:쿠폰|카드할인|멤버십)(?:적용)?(?:없이|필요없[이음])"
                    + "|(?:결제수단|카드)(?:무관|상관없이)|누구나(?=\\d|구매|결제|가격|동일)|일반(?:할인|판매|결제)?가");
    private static final Pattern SPECIAL_TERMS = Pattern.compile(
            "와우|(?:티|t)멤|스마일클럽|유니버스클럽|스클|로켓프레시|네이버페이|네페|삼성페이|토스페이|스마일페이"
                    + "|회원가|회원전용|회원만|멤버십|신규|첫구매|첫결제|앱전용|앱에서만|전용쿠폰|쿠폰|즉시할인코드"
                    + "|할인코드|프로모션코드|캐시백|적립|카할|카드할인|카드결제|카드있|카드없|농카|청구할인|현금가"
                    + "|체감|카카오페이|간편결제|결제시|결제방법|이상구매|이상무료|장바구니|합배송|착불|일부계정"
                    + "|조건부|대상자|구매불가|[가원](?:아님|아니)|별도할인|자동할인|상세조건|가격은이미지");
    private static final Pattern MONEY = Pattern.compile(
            "(?:\\d[\\d,]*원|₩[\\d,]+|(?:us\\$|\\$|usd|jpy|¥|eur|€|gbp|£)[\\d,.]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIT_PRICE = Pattern.compile(
            "(?:개|팩|캔|봉|병|세트|\\d{1,4}(?:kg|g|ml|l))당(?:약)?\\d[\\d,]*원");
    private static final Pattern PURCHASE_PRICE = Pattern.compile(
            "원(?:에)?(?:판매(?:가|합니다|중|됩니다)|구매(?:가능|할수있|됩니다)|결제(?:가능|됩니다))");
    private static final Pattern MEDIA = Pattern.compile("<(?:img|picture|iframe|video|object|embed)\\b", Pattern.CASE_INSENSITIVE);

    private record Attempt(DealPost post, Instant retryAt, boolean retried) {}
    private record Share(DealPost post, String excerpt, List<String> past) {}

    private final RadarService radar;
    private final DealPrices prices;
    private final JsonMapper mapper;
    private final Clock clock;
    private final boolean autoRefresh;
    private final DealEvidence.PageReader pages;
    private final Map<String, Attempt> attempts = new HashMap<>();
    private final Map<String, Instant> paused = new HashMap<>();
    private final AtomicBoolean scanning = new AtomicBoolean();

    @Autowired
    WhatDealHistory(RadarService radar, DealPrices prices, JsonMapper mapper, Clock clock,
                    @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh) {
        this(radar, prices, mapper, clock, autoRefresh, PublicPage::read);
    }

    WhatDealHistory(RadarService radar, DealPrices prices, JsonMapper mapper, Clock clock, boolean autoRefresh,
                    DealEvidence.PageReader pages) {
        this.radar = radar;
        this.prices = prices;
        this.mapper = mapper;
        this.clock = clock;
        this.autoRefresh = autoRefresh;
        this.pages = pages;
    }

    @Scheduled(initialDelay = 12_000, fixedDelay = 5_000)
    void schedule() {
        if (!autoRefresh || !scanning.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                scanNext();
            } finally {
                scanning.set(false);
            }
        });
    }

    void scanNext() {
        var now = clock.instant();
        if (paused(SITE.getHost()) || paused("www.whatdeal.kr")) return;
        var activeIds = new HashSet<String>();
        DealPost next = null;
        for (var group : radar.status().deals()) {
            for (var post : group.posts()) {
                activeIds.add(post.id());
                var tried = attempts.get(post.id());
                if (tried != null && tried.post().equals(post) && now.isBefore(tried.retryAt())) continue;
                if (!DealPrices.canVerify(post) || post.postedAt().isAfter(now)) continue;
                if (next == null || post.postedAt().isAfter(next.postedAt())) next = post;
            }
        }
        attempts.keySet().retainAll(activeIds);
        if (next == null) return;
        var previous = attempts.get(next.id());
        boolean retried = previous != null && previous.post().equals(next) && previous.retried();
        var found = new ArrayList<DealPrices.VerifiedPrice>();
        Instant retryAt = Instant.MAX;
        try {
            if (!lookup(next, found) && !retried) retryAt = clock.instant().plus(INDEX_RETRY);
        } catch (IOException failure) {
            var hostRetry = paused.getOrDefault(SITE.getHost(), Instant.EPOCH);
            var wwwRetry = paused.getOrDefault("www.whatdeal.kr", Instant.EPOCH);
            if (wwwRetry.isAfter(hostRetry)) hostRetry = wwwRetry;
            retryAt = hostRetry.isAfter(clock.instant()) ? hostRetry : clock.instant().plus(RETRY);
        }
        prices.captureVerified(found, clock.instant());
        attempts.put(next.id(), new Attempt(next, retryAt, retried || !retryAt.equals(Instant.MAX)));
    }

    private boolean lookup(DealPost current, List<DealPrices.VerifiedPrice> found) throws IOException {
        var currentId = shareId(current);
        var detail = share(currentId);
        if (detail == null || !detail.post().postedAt().equals(current.postedAt())) return false;
        var anchor = verify(detail);
        if (anchor == null) return conditional(detail.post().title()) || conditional(detail.excerpt());
        if (!DealPrices.matchesVerifiedPost(current, anchor.post())) return false;
        found.add(anchor);
        if (detail.past().isEmpty()) return false;

        var pending = new LinkedHashSet<>(detail.past());
        var visited = new HashSet<String>();
        visited.add(currentId);
        Share oldest = null;
        boolean expanded = false;
        for (int read = 0; read < MAX_PAST_PAGES && !pending.isEmpty(); read++) {
            var id = pending.removeFirst();
            visited.add(id);
            var cached = prices.verifiedPrice(postId(id));
            var previous = cached == null ? share(id) : new Share(cached.post(), "", List.of());
            if (previous != null && DealPrices.isVerifiedPrior(anchor.post(), previous.post())) {
                var verified = cached == null ? verify(previous) : cached;
                if (verified != null && DealPrices.isVerifiedPrior(anchor.post(), verified.post())) found.add(verified);
                if (!previous.past().isEmpty() && (oldest == null
                        || previous.post().postedAt().isBefore(oldest.post().postedAt()))) oldest = previous;
            }
            // Some public lists show only their recent rows. Follow one related list for older candidates.
            if (pending.isEmpty() && detail.past().size() >= 10 && !expanded && oldest != null) {
                oldest.past().stream().filter(link -> !visited.contains(link)).forEach(pending::add);
                expanded = true;
            }
        }
        return true;
    }

    private Share share(String id) throws IOException {
        var address = shareUri(id);
        var answer = read(address);
        if (answer.status() >= 300 && answer.status() < 400 && answer.location() != null) {
            var redirected = resolve(address, answer.location());
            if (!id.equals(shareId(redirected)) || address.equals(redirected)) return null;
            answer = read(redirected);
        }
        if (answer.status() != 200) return null;

        var html = answer.body();
        var rows = DealEvidence.structured(mapper, html);
        var article = rows.stream().filter(node -> "Article".equals(node.path("@type").asText())
                && id.equals(shareId(resolve(address, node.path("url").asText())))).findFirst().orElse(null);
        var product = rows.stream().filter(node -> "Product".equals(node.path("@type").asText())
                && id.equals(shareId(resolve(address, node.path("url").asText())))).findFirst().orElse(null);
        if (article == null || product == null) return null;

        var postId = postId(id);
        var source = postId.substring(0, postId.indexOf(':'));
        var number = postId.substring(postId.indexOf(':') + 1);
        var original = URI.create(DealPost.urlFor(source, number));
        if (!sameOrigin(original, resolve(address, article.path("isBasedOn").path("url").asText()), source, number)) return null;
        Instant postedAt;
        try {
            postedAt = Instant.parse(article.path("datePublished").asText());
        } catch (DateTimeException invalid) {
            return null;
        }
        var title = DealEvidence.clean(DealEvidence.capture(TITLE, html));
        var price = DealEvidence.clean(DealEvidence.capture(PRICE, html));
        var offer = product.path("offers");
        var market = offer.path("seller").path("name").asText();
        var shipping = DealEvidence.clean(DealEvidence.capture(SHIPPING, DealEvidence.capture(CHIPS, html)))
                .replaceFirst("^배송비\\s*", "");
        var priceKey = DealPost.priceKey(price);
        if (title.isBlank() || title.length() > 500 || market.isBlank() || market.length() > 60
                || !DealGroups.fold(title).equals(DealGroups.fold(article.path("headline").asText()))
                || !DealGroups.fold(title).equals(DealGroups.fold(product.path("name").asText()))
                || priceKey.isEmpty() || !matchesAmount(priceKey, offer.path("priceCurrency").asText(), offer.path("price").asText())) {
            return null;
        }

        var links = new LinkedHashSet<String>();
        var anchors = LINK.matcher(DealEvidence.capture(PAST_LIST, DealEvidence.capture(PAST, html)));
        while (links.size() < MAX_PAST_PAGES && anchors.find()) {
            var linked = shareId(resolve(address, anchors.group(1)));
            if (linked != null && !id.equals(linked)) links.add(linked);
        }
        var post = new DealPost(postId, source, original.toString(), title, price, market, shipping, postedAt);
        var excerpt = EXCERPT.matcher(html);
        var proof = excerpt.find() && sameOrigin(original, resolve(address, excerpt.group(1)), source, number)
                ? excerpt.group(2) : "";
        return new Share(post, proof, List.copyOf(links));
    }

    private DealPrices.VerifiedPrice verify(Share share) {
        var post = share.post();
        if (conditional(post.title()) || conditional(post.market()) || conditional(share.excerpt())) return null;
        if (DealPrices.hasConfirmedShipping(post) && standardPayment(post, share.excerpt(), false)) {
            return new DealPrices.VerifiedPrice(post, false);
        }
        if (post.source().equals("ppomppu")) return null;
        try {
            var answer = read(URI.create(post.url()));
            if (answer.status() != 200) return null;
            var original = DealEvidence.originalDeal(mapper, post, answer.body());
            if (!original.price().isBlank() && !DealPost.priceKey(original.price()).equals(DealPost.priceKey(post.price()))) {
                return null;
            }
            var resolved = original.shipping().isBlank() ? post
                    : new DealPost(post.id(), post.source(), post.url(), post.title(), post.price(), post.market(),
                            original.shipping(), post.postedAt());
            if (!DealPrices.matchesVerifiedPost(post, resolved) || !DealPrices.hasConfirmedShipping(resolved)) return null;
            boolean originalProof = standardPayment(resolved, original.body(), true);
            boolean excerptProof = !conditional(original.body()) && standardPayment(resolved, share.excerpt(), false);
            return originalProof || excerptProof ? new DealPrices.VerifiedPrice(resolved, true) : null;
        } catch (IOException failure) {
            return null;
        }
    }

    private static boolean standardPayment(DealPost post, String markup, boolean complete) {
        var text = DealGroups.fold(DealEvidence.clean(markup));
        if (text.isEmpty() || conditional(text)) return false;
        var expected = DealPost.priceKey(post.price());
        var prices = MONEY.matcher(UNIT_PRICE.matcher(text).replaceAll(""));
        boolean sawPrice = false;
        while (prices.find()) {
            if (!expected.equals(DealPost.priceKey(prices.group()))) return false;
            sawPrice = true;
        }
        return (sawPrice && STANDARD_TERMS.matcher(text).find()) || text.contains("누구나가격")
                || (complete && sawPrice && PURCHASE_PRICE.matcher(text).find() && !MEDIA.matcher(markup).find());
    }

    private static boolean conditional(String value) {
        var remaining = STANDARD_TERMS.matcher(DealGroups.fold(DealEvidence.clean(value))).replaceAll("");
        return SPECIAL_TERMS.matcher(remaining).find() || !ProductIdentity.standardPrice(remaining);
    }

    private PublicPage.Response read(URI address) throws IOException {
        var host = address.getHost();
        if (paused(host)) throw new IOException("공개 페이지 재조회 대기 중");
        var response = pages.read(address, MAX_HTML, "text/html");
        if (response.status() == 429 || response.status() == 503) {
            var now = clock.instant();
            paused.put(host, now.plus(DealEvidence.retryDelay(response.retryAfter(), now)));
            throw new IOException("공개 페이지 재조회 대기 중");
        }
        if ((response.status() == 403 || response.status() == 430) && !host.endsWith("whatdeal.kr")) {
            paused.put(host, clock.instant().plus(RETRY));
        }
        return response;
    }

    private boolean paused(String host) {
        return clock.instant().isBefore(paused.getOrDefault(host, Instant.EPOCH));
    }

    static URI shareUri(DealPost post) {
        return shareUri(shareId(post));
    }

    private static URI shareUri(String id) {
        return SITE.resolve("/share/" + id);
    }

    private static String shareId(DealPost post) {
        var prefix = post.source().equals("quasarzone") ? "quasarzone_sale" : post.source();
        return prefix + "_" + post.id().substring(post.id().indexOf(':') + 1);
    }

    private static String shareId(URI uri) {
        if (!secure(uri) || !("whatdeal.kr".equals(uri.getHost()) || "www.whatdeal.kr".equals(uri.getHost()))
                || uri.getRawQuery() != null || uri.getRawFragment() != null) return null;
        var match = SHARE_PATH.matcher(uri.getRawPath());
        return match.matches() ? match.group(1) + "_" + match.group(2) : null;
    }

    private static String postId(String id) {
        var separator = id.lastIndexOf('_');
        var source = id.substring(0, separator);
        return (source.equals("quasarzone_sale") ? "quasarzone" : source) + ":" + id.substring(separator + 1);
    }

    private static boolean secure(URI uri) {
        return uri != null && "https".equals(uri.getScheme()) && uri.getHost() != null
                && uri.getUserInfo() == null && uri.getPort() == -1;
    }

    private static URI resolve(URI base, String value) {
        if (value.isBlank() || value.length() > 2_000) return null;
        try {
            return base.resolve(HtmlUtils.htmlUnescape(value));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean sameOrigin(URI expected, URI linked, String source, String number) {
        if (!secure(linked) || !expected.getRawPath().equals(linked.getRawPath()) || linked.getRawFragment() != null) return false;
        var host = linked.getHost();
        if (!host.equals(expected.getHost()) && !(source.equals("ruliweb") && host.equals("m.ruliweb.com"))
                && !(source.equals("quasarzone") && host.equals("www.quasarzone.com"))) return false;
        if (!source.equals("ppomppu")) return true;
        if (linked.getRawQuery() == null) return false;
        var fields = List.of(linked.getRawQuery().split("&"));
        var ids = fields.stream().filter(field -> field.startsWith("id=")).toList();
        var numbers = fields.stream().filter(field -> field.startsWith("no=")).toList();
        return ids.equals(List.of("id=ppomppu")) && numbers.equals(List.of("no=" + number));
    }

    private static boolean matchesAmount(String priceKey, String currency, String amount) {
        var parts = priceKey.split(":", 2);
        return parts[0].equals(currency) && amount.matches("\\d{1,12}(?:\\.\\d{1,4})?")
                && new BigDecimal(parts[1]).compareTo(new BigDecimal(amount)) == 0;
    }
}
