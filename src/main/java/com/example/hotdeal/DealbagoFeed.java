package com.example.hotdeal;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import org.w3c.dom.Element;

import static com.example.hotdeal.PublicPage.rssText;

@Component
class DealbagoFeed {

    private static final URI SITE = URI.create("https://dealbago.com/");
    private static final URI RSS = SITE.resolve("feed.xml");
    private static final String SOURCE = "fmkorea";
    private static final int RSS_BYTES = 512_000;
    private static final int HTML_BYTES = 1_048_576;
    private static final int DETAIL_LIMIT = 12;
    private static final int CACHE_LIMIT = 256;
    private static final Duration DETAIL_BUDGET = Duration.ofSeconds(5);
    private static final Pattern DETAIL_URL = Pattern.compile("https://(?:www\\.)?dealbago\\.com/deal/(\\d{1,16})");
    private static final Pattern LISTING_LINK = Pattern.compile(
            "(?is)<a\\b[^<>]*\\shref\\s*=\\s*([\"'])(/deal/\\d{1,16})\\1[^<>]*>(.*?)</a>");
    private static final Pattern FMKOREA_BADGE = Pattern.compile("(?is)<span\\b[^<>]*>\\s*(?:펨코|에펨코리아)\\s*</span>");
    private static final Pattern ORIGINAL_LINK = Pattern.compile(
            "(?i)<a\\b[^<>]*\\shref\\s*=\\s*([\"'])([^\"']+)\\1[^<>]*>\\s*원본\\s*글\\s*↗?\\s*</a>");
    private static final Pattern FMKOREA_URL = Pattern.compile(
            "(?i)https://(?:(?:www|m)\\.)?fmkorea\\.com/(?:hotdeal/)?(\\d{1,16})/?(?:[?#][^\\s]*)?");
    private static final Pattern MARKET_TITLE = Pattern.compile("\\[([^\\]]+)\\] (.+)");

    private record Item(URI address, String title, String price, String market, Instant postedAt) {
        DealPost post(String number) {
            return new DealPost(SOURCE + ":" + number, SOURCE, DealPost.urlFor(SOURCE, number),
                    title, price, market, "", postedAt);
        }
    }

    private final Clock clock;
    private final DealEvidence.PageReader pages;
    private final LinkedHashMap<URI, String> originalNumbers = new LinkedHashMap<>();
    private Instant pausedUntil = Instant.EPOCH;

    @Autowired
    DealbagoFeed(Clock clock) {
        this(clock, PublicPage::read);
    }

    DealbagoFeed(Clock clock, DealEvidence.PageReader pages) {
        this.clock = clock;
        this.pages = pages;
    }

    List<DealPost> read(Instant cutoff) throws IOException {
        if (pausedUntil.isAfter(clock.instant())) return List.of();
        var response = request(RSS, RSS_BYTES, "application/rss+xml");
        if (response.status() != HttpURLConnection.HTTP_OK) {
            throw new IOException("HTTP " + response.status());
        }

        var nodes = PublicPage.rssItems(response.body().getBytes(StandardCharsets.UTF_8));
        var items = new ArrayList<Item>();
        for (int index = 0; index < nodes.getLength(); index++) {
            var item = parseItem((Element) nodes.item(index));
            if (item != null && !item.postedAt().isBefore(cutoff)) items.add(item);
        }
        if (items.stream().anyMatch(item -> !originalNumbers.containsKey(item.address()))) {
            var preferred = fmkoreaListings();
            items.sort(Comparator.comparing(item -> !preferred.contains(item.address())));
        }

        var posts = new LinkedHashMap<String, DealPost>();
        var deadline = System.nanoTime() + DETAIL_BUDGET.toNanos();
        int remaining = DETAIL_LIMIT;
        for (var item : items) {
            var number = originalNumbers.get(item.address());
            if (number == null && remaining > 0 && System.nanoTime() < deadline
                    && !pausedUntil.isAfter(clock.instant())) {
                remaining--;
                try {
                    number = verifyOriginal(item.address());
                } catch (IOException ignored) {
                    // Try again on a later refresh if the entry is still in the feed.
                }
            }
            if (number != null && !number.isEmpty()) posts.putIfAbsent(number, item.post(number));
        }
        return List.copyOf(posts.values());
    }

    private Set<URI> fmkoreaListings() {
        try {
            var page = request(SITE, HTML_BYTES, "text/html");
            if (page.status() != HttpURLConnection.HTTP_OK) return Set.of();
            var preferred = new HashSet<URI>();
            var listings = LISTING_LINK.matcher(page.body());
            while (listings.find()) {
                if (FMKOREA_BADGE.matcher(listings.group(3)).find()) {
                    preferred.add(SITE.resolve(listings.group(2)));
                }
            }
            return preferred;
        } catch (IOException unavailable) {
            return Set.of();
        }
    }

    private PublicPage.Response request(URI address, int maxBytes, String accept) throws IOException {
        var response = pages.read(address, maxBytes, accept);
        if (response.status() == 429 || response.status() == HttpURLConnection.HTTP_UNAVAILABLE
                || response.status() == HttpURLConnection.HTTP_FORBIDDEN) {
            var now = clock.instant();
            pausedUntil = now.plus(DealEvidence.retryDelay(response.retryAfter(), now));
        }
        return response;
    }

    private String verifyOriginal(URI address) throws IOException {
        var response = request(address, HTML_BYTES, "text/html");
        String number;
        switch (response.status()) {
            case HttpURLConnection.HTTP_OK -> {
                var link = ORIGINAL_LINK.matcher(response.body());
                number = "";
                if (link.find()) {
                    var original = FMKOREA_URL.matcher(HtmlUtils.htmlUnescape(link.group(2)));
                    if (original.matches()) number = original.group(1);
                }
            }
            case HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE -> number = "";
            default -> {
                return null;
            }
        }
        originalNumbers.put(address, number);
        if (originalNumbers.size() > CACHE_LIMIT) originalNumbers.pollFirstEntry();
        return number;
    }

    private static Item parseItem(Element element) {
        var location = DETAIL_URL.matcher(rssText(element, "link"));
        var title = rssText(element, "title");
        if (!location.matches() || title.isEmpty()) return null;
        Instant postedAt;
        try {
            postedAt = DateTimeFormatter.RFC_1123_DATE_TIME.parse(rssText(element, "pubDate"), Instant::from);
        } catch (DateTimeParseException invalid) {
            return null;
        }

        var fields = List.of(rssText(element, "description").split("\\s*·\\s*", -1));
        var price = DealPost.priceKey(fields.getLast()).isEmpty() ? null : fields.getLast();
        var market = "";
        var labeledTitle = MARKET_TITLE.matcher(title);
        if (labeledTitle.matches() && fields.contains(labeledTitle.group(1))) {
            market = labeledTitle.group(1);
            title = labeledTitle.group(2);
        }
        if (price != null && title.endsWith(" " + price)) {
            title = title.substring(0, title.length() - price.length() - 1).strip();
        }
        return new Item(SITE.resolve("deal/" + location.group(1)), title, price, market, postedAt);
    }
}
