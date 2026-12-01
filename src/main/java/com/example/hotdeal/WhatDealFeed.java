package com.example.hotdeal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

@Component
class WhatDealFeed {

    private static final URI FEED = URI.create("https://whatdeal.kr/rss.xml");
    private static final int MAX_BYTES = 512_000;
    private static final int RSS_READ_TIMEOUT_MS = 30_000;
    private static final Duration DETAIL_BUDGET = Duration.ofSeconds(4);
    private static final int MAX_CACHED_BOARDS = 512;
    private static final String QUASARZONE_USER_BOARD = "qb_saleinfo";
    private static final String USER_AGENT = "HotdealRadar/1.0 (local RSS reader)";
    private static final Pattern SHARE_LINK = Pattern.compile(
            "^https://whatdeal\\.kr/share/(fmkorea|arca|quasarzone_sale|ppomppu|ruliweb|clien)_(\\d+)(?:/|$)");
    private static final Pattern QUASARZONE_LINK = Pattern.compile(
            "\\bhref\\s*=\\s*[\"']https://(?:www\\.)?quasarzone\\.com/bbs/(qb_saleinfo|qb_partnersaleinfo)/views/(\\d+)(?=[/?#\"'])");
    private static final DateTimeFormatter RSS_DATE = DateTimeFormatter.RFC_1123_DATE_TIME;

    private final LinkedHashMap<String, String> quasarzoneBoards = new LinkedHashMap<>();

    List<DealPost> read() throws IOException {
        var connection = (HttpURLConnection) FEED.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(7_000);
        connection.setReadTimeout(RSS_READ_TIMEOUT_MS);
        connection.setRequestProperty("Accept", "application/rss+xml");
        connection.setRequestProperty("User-Agent", USER_AGENT);

        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                var wait = status == 429 || status == 503 ? retryAfter(connection.getHeaderField("Retry-After")) : Duration.ZERO;
                throw new FeedException("왓딜 RSS 응답 오류 (HTTP " + status + ")", wait);
            }
            try (var body = connection.getInputStream()) {
                byte[] bytes = body.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new FeedException("왓딜 RSS 응답이 너무 큽니다.");
                var deadline = System.nanoTime() + DETAIL_BUDGET.toNanos();
                return parse(bytes, (shareLink, number) -> isQuasarzoneUserDeal(shareLink, number, deadline));
            }
        } catch (FeedException error) {
            throw error;
        } catch (SocketTimeoutException timeout) {
            throw new FeedException("왓딜 RSS 응답 대기 시간이 초과됐습니다.");
        } catch (IOException error) {
            throw new FeedException("왓딜 RSS에 연결하지 못했거나 응답을 끝까지 받지 못했습니다.");
        } finally {
            connection.disconnect();
        }
    }

    static List<DealPost> parse(byte[] bytes, BiPredicate<String, String> verifyQuasarzone) throws FeedException {
        Element rss;
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            rss = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
        } catch (SAXException | IOException | ParserConfigurationException error) {
            throw new FeedException("왓딜 RSS 형식을 읽을 수 없습니다.");
        }
        var channels = rss.getElementsByTagName("channel");
        if (!"rss".equals(rss.getTagName()) || channels.getLength() != 1) {
            throw new FeedException("왓딜 RSS 형식을 읽을 수 없습니다.");
        }
        var channel = (Element) channels.item(0);
        var items = channel.getElementsByTagName("item");
        var posts = new LinkedHashMap<String, DealPost>();
        for (int index = 0; index < items.getLength(); index++) {
            var item = (Element) items.item(index);
            var post = readItem(item, verifyQuasarzone);
            if (post != null) posts.put(post.id(), post);
        }
        return List.copyOf(posts.values());
    }

    private static String text(Element root, String tag) {
        var element = root.getElementsByTagName(tag).item(0);
        return element == null ? "" : element.getTextContent().replaceAll("(?U)\\s+", " ").strip();
    }

    private static DealPost readItem(Element item, BiPredicate<String, String> verifyQuasarzone) {
        var shareLink = text(item, "link");
        var link = SHARE_LINK.matcher(shareLink);
        var title = text(item, "title");
        if (!link.find() || title.isEmpty()) return null;

        Instant published;
        try {
            published = RSS_DATE.parse(text(item, "pubDate"), Instant::from);
        } catch (DateTimeParseException error) {
            return null;
        }
        var fields = Arrays.stream(text(item, "description").split("\\s*·\\s*"))
                .filter(field -> !field.isEmpty()).toList();
        var first = fields.isEmpty() ? "" : fields.getFirst();
        boolean hasPrice = !DealPost.priceKey(first).isEmpty() && (!first.equals("무료") || fields.size() > 2);
        int marketIndex = hasPrice ? 1 : 0;
        String market = fields.size() > marketIndex ? fields.get(marketIndex) : "";
        String shipping = fields.size() > marketIndex + 1
                ? String.join(" · ", fields.subList(marketIndex + 1, fields.size())) : "";

        var source = link.group(1);
        var number = link.group(2);
        if (source.equals("quasarzone_sale")) {
            // 왓딜은 일반 핫딜과 업체 게시판에 같은 접두사를 사용합니다.
            if (!verifyQuasarzone.test(shareLink, number)) return null;
            source = "quasarzone";
        }
        return new DealPost(source + ":" + number, source, DealPost.urlFor(source, number), title,
                hasPrice ? first : null, market, shipping, published);
    }

    private boolean isQuasarzoneUserDeal(String shareLink, String number, long deadline) {
        var cached = quasarzoneBoards.get(number);
        if (cached != null) return cached.equals(QUASARZONE_USER_BOARD);
        long remaining = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
        if (remaining <= 0) return false;

        try {
            var connection = (HttpURLConnection) URI.create(shareLink).toURL().openConnection();
            try {
                int timeout = (int) Math.min(1_500, remaining);
                connection.setConnectTimeout(timeout);
                connection.setReadTimeout(timeout);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept", "text/html");
                if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return false;
                try (var body = connection.getInputStream()) {
                    var html = new String(body.readNBytes(MAX_BYTES), StandardCharsets.UTF_8);
                    var board = quasarzoneBoard(html, number);
                    if (board == null) return false;
                    quasarzoneBoards.put(number, board);
                    if (quasarzoneBoards.size() > MAX_CACHED_BOARDS) quasarzoneBoards.pollFirstEntry();
                    return board.equals(QUASARZONE_USER_BOARD);
                }
            } finally {
                connection.disconnect();
            }
        } catch (IOException | IllegalArgumentException error) {
            return false;
        }
    }

    static String quasarzoneBoard(String html, String number) {
        var links = QUASARZONE_LINK.matcher(html);
        while (links.find()) {
            if (links.group(2).equals(number)) return links.group(1);
        }
        return null;
    }

    private static Duration retryAfter(String header) {
        if (header != null) {
            try {
                long seconds = header.matches("\\d+")
                        ? Long.parseLong(header)
                        : Duration.between(Instant.now(), RSS_DATE.parse(header, Instant::from)).toSeconds();
                if (seconds > 0) return Duration.ofSeconds(Math.min(seconds, 86_400));
            } catch (NumberFormatException | DateTimeParseException ignored) {
                // An invalid delay uses the local retry interval.
            }
        }
        return Duration.ofMinutes(5);
    }

    static class FeedException extends IOException {
        private final Duration retryAfter;

        FeedException(String message) {
            this(message, Duration.ZERO);
        }

        FeedException(String message, Duration retryAfter) {
            super(message);
            this.retryAfter = retryAfter;
        }

        Duration retryAfter() {
            return retryAfter;
        }
    }
}
