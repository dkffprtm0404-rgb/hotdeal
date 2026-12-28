package com.example.hotdeal;

import static com.example.hotdeal.UsedMarket.SEOUL;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.slf4j.LoggerFactory;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Product;
import com.example.hotdeal.UsedMarket.Source;

final class UsedListingHistory {
    private static final int WEEKS = 4;
    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm");
    private final LocalData data;

    UsedListingHistory(LocalData data) {
        this.data = data;
    }

    record Trend(Product product, int count, Double average, int sampleDays, String until) {
        public double increase() { return average == null ? 0 : count - average; }
    }

    private record Scope(String area, String query, List<String> aliases, List<String> exclude) {
        Scope(Product product, String area) {
            this(area, product.query(), product.aliases(), product.exclude());
        }
    }

    private record Day(Instant checkedAt, Scope scope, Map<String, Instant> registrations) {
        Day {
            Objects.requireNonNull(checkedAt);
            Objects.requireNonNull(scope);
            registrations = Map.copyOf(registrations);
        }

        LocalTime checkedTime() { return checkedAt.atZone(SEOUL).toLocalTime(); }

        int countThrough(LocalTime until) {
            return (int) registrations.values().stream()
                    .filter(time -> !time.atZone(SEOUL).toLocalTime().isAfter(until)).count();
        }
    }

    private record History(Map<String, Day> days) {
        History { days = Map.copyOf(days); }
    }

    synchronized void observe(Product product, String area, Source source, Instant now) {
        if (source == null || !source.ready() || source.market() != Market.DAANGN || source.publishedOn() != null) return;
        var checkedAt = source.checkedAt();
        if (checkedAt == null || checkedAt.isAfter(now)) return;
        var date = localDate(checkedAt);
        var oldest = localDate(now).minusWeeks(WEEKS);
        if (date.isBefore(oldest)) return;

        var eligible = source.offers().stream().filter(product::matchesOffer).toList();
        var timed = eligible.stream().filter(offer -> offer.url() != null && !offer.url().isBlank())
                .filter(offer -> offer.exactPostedAt() != null && !offer.exactPostedAt().isAfter(checkedAt)).toList();
        if (!eligible.isEmpty() && timed.isEmpty()) return;

        var scope = new Scope(product, area);
        try {
            data.withLock("used-new-listings-" + product.id() + ".lock", () -> {
                var days = new HashMap<>(read(product));
                var key = date.toString();
                var previous = days.get(key);
                if (previous != null && !checkedAt.isAfter(previous.checkedAt())) return null;

                var registrations = new HashMap<String, Instant>();
                if (previous != null && previous.scope().equals(scope)) registrations.putAll(previous.registrations());
                for (var offer : timed) {
                    if (localDate(offer.exactPostedAt()).equals(date)) registrations.putIfAbsent(offer.url(), offer.exactPostedAt());
                }
                days.put(key, new Day(checkedAt, scope, registrations));
                var firstKeptDay = oldest.toString();
                days.keySet().removeIf(day -> day.compareTo(firstKeptDay) < 0);
                data.write(file(product), new History(days));
                return null;
            });
        } catch (IOException | OverlappingFileLockException ignored) {
            LoggerFactory.getLogger(UsedListingHistory.class).warn("중고 신규 매물 기록을 저장하지 못했습니다. ({})", product.id());
        }
    }

    Trend trend(Product product, String area, Instant now) {
        try {
            var days = read(product);
            var date = localDate(now);
            var today = days.get(date.toString());
            var scope = new Scope(product, area);
            if (today == null || today.checkedAt().isAfter(now) || !today.scope().equals(scope)) return null;

            var previous = IntStream.rangeClosed(1, WEEKS).mapToObj(weeks -> days.get(date.minusWeeks(weeks).toString()))
                    .filter(Objects::nonNull).filter(day -> day.scope().equals(scope)).toList();
            var until = Stream.concat(Stream.of(today), previous.stream()).map(Day::checkedTime).min(LocalTime::compareTo).orElseThrow();
            var average = previous.stream().mapToInt(day -> day.countThrough(until)).average();
            return new Trend(product, today.countThrough(until), average.isPresent() ? average.getAsDouble() : null,
                    previous.size(), HOUR_MINUTE.format(until));
        } catch (IOException ignored) {
            LoggerFactory.getLogger(UsedListingHistory.class).warn("중고 신규 매물 기록을 읽지 못했습니다. ({})", product.id());
            return null;
        }
    }

    private Map<String, Day> read(Product product) throws IOException {
        var history = data.read(file(product), History.class);
        return history == null ? Map.of() : history.days();
    }

    private static LocalDate localDate(Instant time) { return time.atZone(SEOUL).toLocalDate(); }

    private static String file(Product product) { return "used-new-listings-" + product.id() + ".json"; }
}
