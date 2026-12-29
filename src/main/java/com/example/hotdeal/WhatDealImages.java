package com.example.hotdeal;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class WhatDealImages {

    static final String IMAGE_ROOT = "https://whatdeal.kr/static/thumbcache/";
    private static final String LIST_URL = "https://whatdeal.kr/api/deals?per_page=100&page=";
    private static final int MAX_BYTES = 1_048_576;
    private static final int MAX_PAGES = 10;
    private static final Duration REFRESH = Duration.ofMinutes(3);
    private static final Duration FULL_REFRESH = Duration.ofHours(1);
    private static final Set<String> IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "avif", "gif");

    private final RadarService radar;
    private final JsonMapper mapper;
    private final Clock clock;
    private final boolean autoRefresh;
    private final DealEvidence.PageReader pages;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Map<String, String> images = Map.of();
    private volatile Instant nextRefresh = Instant.EPOCH;
    private Instant nextFullRefresh = Instant.EPOCH;
    private Instant pausedUntil = Instant.EPOCH;

    @Autowired
    WhatDealImages(RadarService radar, JsonMapper mapper, Clock clock,
                   @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh) {
        this(radar, mapper, clock, autoRefresh, PublicPage::read);
    }

    WhatDealImages(RadarService radar, JsonMapper mapper, Clock clock, boolean autoRefresh,
                   DealEvidence.PageReader pages) {
        this.radar = radar;
        this.mapper = mapper;
        this.clock = clock;
        this.autoRefresh = autoRefresh;
        this.pages = pages;
    }

    Map<String, String> view() {
        return images;
    }

    @Scheduled(initialDelay = 1_500, fixedDelay = 15_000)
    void schedule() {
        if (!autoRefresh || clock.instant().isBefore(nextRefresh)) return;
        var groups = radar.status().deals();
        if (groups.isEmpty() || !refreshing.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                refresh(groups);
            } finally {
                nextRefresh = clock.instant().plus(REFRESH);
                refreshing.set(false);
            }
        });
    }

    void refresh(List<DealGroups.Group> groups) {
        var now = clock.instant();
        if (now.isBefore(pausedUntil)) return;

        var wanted = new HashMap<String, DealPost>();
        var activeIds = new HashSet<String>();
        for (var group : groups) {
            for (var post : group.posts()) {
                var source = post.source().equals("quasarzone") ? "quasarzone_sale" : post.source();
                wanted.put(source + "_" + post.id().substring(post.id().indexOf(':') + 1), post);
                activeIds.add(post.id());
            }
        }
        var updated = new HashMap<>(images);
        updated.keySet().retainAll(activeIds);
        images = Map.copyOf(updated);
        if (wanted.isEmpty()) return;

        boolean fullRefresh = !now.isBefore(nextFullRefresh);
        int pageLimit = fullRefresh ? MAX_PAGES : 1;
        for (int page = 1; page <= pageLimit; page++) {
            try {
                var response = pages.read(URI.create(LIST_URL + page), MAX_BYTES, "application/json");
                if (response.status() == 403 || response.status() == 429 || response.status() == 503) {
                    var delay = DealEvidence.retryDelay(response.retryAfter(), now);
                    if (response.status() == 403 && delay.compareTo(Duration.ofHours(1)) < 0) {
                        delay = Duration.ofHours(1);
                    }
                    pausedUntil = now.plus(delay);
                    return;
                }
                if (response.status() != HttpURLConnection.HTTP_OK) return;
                var json = mapper.readTree(response.body());
                if (!json.path("success").asBoolean() || !json.path("data").isArray()) return;
                for (var item : json.path("data")) {
                    var publicId = item.path("id").asText();
                    var post = wanted.get(publicId);
                    if (post == null) continue;
                    var image = imageUrl(post.source(), publicId, item.path("thumbnail").asText());
                    if (image == null) image = imageUrl(post.source(), publicId, item.path("images").asText());
                    if (image != null) updated.put(post.id(), image);
                }
                images = Map.copyOf(updated);
                if (!json.path("pagination").path("has_more").asBoolean()) break;
            } catch (IOException | JacksonException failure) {
                return;
            }
        }
        if (fullRefresh) nextFullRefresh = clock.instant().plus(FULL_REFRESH);
    }

    private static String imageUrl(String source, String publicId, String value) {
        if (value == null || value.isBlank()) return null;
        try {
            var image = URI.create(value.strip()).normalize();
            var cachedPrefix = "/static/thumbcache/" + publicId + ".";
            if ("https".equals(image.getScheme()) && "whatdeal.kr".equals(image.getHost())
                    && image.getUserInfo() == null && image.getPort() == -1
                    && image.getRawPath() != null && image.getRawPath().startsWith(cachedPrefix)
                    && IMAGE_EXTENSIONS.contains(image.getRawPath().substring(cachedPrefix.length()))) {
                return image.toString();
            }
            return DealEvidence.isSourceImage(source, image) ? image.toString() : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
