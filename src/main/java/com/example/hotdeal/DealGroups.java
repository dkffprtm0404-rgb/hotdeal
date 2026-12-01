package com.example.hotdeal;

import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class DealGroups {

    private static final Duration MATCH_WINDOW = Duration.ofHours(24);
    private static final Pattern MALL_PREFIX = Pattern.compile("^\\[([^\\]]+)]\\s*", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern PRICE_SUFFIX = Pattern.compile(
            "(?:\\s+|\\s*\\()([\\d,]+\\s*원)(?:\\s*/\\s*([\\d,]+\\s*원|무료배송|무료|무배))?\\)?\\s*$",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Set<String> FREE_SHIPPING = Set.of("무료", "무배", "배송비무료", "무료배송", "0원");
    private static final Map<String, String> MALL_ALIASES =
            Map.of("g마켓", "지마켓", "gmarket", "지마켓", "11st", "11번가", "coupang", "쿠팡",
                    "네이버쇼핑", "네이버");

    record Group(String id, List<DealPost> posts) {}

    record MatchKey(String title, String market, String price, String shipping) {}

    private DealGroups() {}

    static List<Group> combine(List<DealPost> posts) {
        var groups = new ArrayList<List<DealPost>>();
        var candidates = new HashMap<MatchKey, List<List<DealPost>>>();
        var sorted = posts.stream().sorted(Comparator.comparing(DealPost::postedAt).reversed()).toList();

        for (var post : sorted) {
            var key = matchKey(post);
            List<List<DealPost>> peers = key == null ? List.of()
                    : candidates.computeIfAbsent(key, ignored -> new ArrayList<>());
            var match = peers.stream().filter(group ->
                    Duration.between(post.postedAt(), group.getFirst().postedAt()).compareTo(MATCH_WINDOW) <= 0
                            && group.stream().noneMatch(member -> member.source().equals(post.source())))
                    .findFirst();

            if (match.isPresent()) {
                match.get().add(post);
            } else {
                var group = new ArrayList<DealPost>(2);
                group.add(post);
                groups.add(group);
                if (key != null) peers.add(group);
            }
        }
        return groups.stream().map(group -> new Group(group.getFirst().id(), List.copyOf(group))).toList();
    }

    static List<Group> combineForBrowse(List<Group> groups) {
        var cards = new LinkedHashMap<String, List<DealPost>>();
        for (var group : groups) {
            var lead = group.posts().getFirst();
            var product = itemKey(lead);
            var key = product == null ? "post:" + group.id() : "product:" + product;
            cards.computeIfAbsent(key, ignored -> new ArrayList<>()).addAll(group.posts());
        }
        return cards.entrySet().stream().map(card -> new Group(card.getKey(), card.getValue().stream()
                .sorted(Comparator.comparing(DealPost::postedAt).reversed()).toList())).toList();
    }

    static String itemKey(DealPost post) {
        var match = matchKey(post);
        return ProductIdentity.itemKey(match == null ? fold(post.title()) : match.title());
    }

    static MatchKey matchKey(DealPost post) {
        var market = marketKey(post.market());
        var price = DealPost.priceKey(post.price());
        if (market.isEmpty() || market.equals("기타") || price.isEmpty()) return null;

        var title = post.title();
        var prefix = MALL_PREFIX.matcher(title);
        if (prefix.find() && marketKey(prefix.group(1)).equals(market)) title = title.substring(prefix.end());

        var shipping = shippingKey(post.shipping());
        var suffix = PRICE_SUFFIX.matcher(title);
        if (suffix.find() && DealPost.priceKey(suffix.group(1)).equals(price)) {
            var writtenShipping = suffix.group(2) == null ? "" : shippingKey(suffix.group(2));
            if (writtenShipping.isEmpty() || shipping.isEmpty() || writtenShipping.equals(shipping)) {
                title = title.substring(0, suffix.start());
                if (shipping.isEmpty()) shipping = writtenShipping;
            }
        }

        var name = fold(title).replaceAll("[,·]", "");
        return name.isEmpty() ? null : new MatchKey(name, market, price, shipping);
    }

    private static String shippingKey(String value) {
        var shipping = fold(value);
        if (FREE_SHIPPING.contains(shipping)) return "무료";
        return shipping.endsWith("원") ? shipping.replace(",", "") : shipping;
    }

    private static String marketKey(String value) {
        var market = fold(value);
        return MALL_ALIASES.getOrDefault(market, market);
    }

    static String fold(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", "");
    }
}
