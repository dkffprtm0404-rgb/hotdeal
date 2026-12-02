package com.example.hotdeal;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DealDeadline {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Pattern CUTOFF = Pattern.compile(
            "(?<![\\p{L}\\d/.])(?:"
                    + "(?<relative>오늘|내일|모레)"
                    + "|(?:(?<year>20\\d{2})[-/.])?(?<month>\\d{1,2})[-/.](?<day>\\d{1,2})"
                    + "|(?:(?<kyear>20\\d{2})\\s*년\\s*)?(?<kmonth>\\d{1,2})\\s*월\\s*(?<kday>\\d{1,2})\\s*일)"
                    + "\\s*(?:\\([월화수목금토일](?:요일)?\\)\\s*)?"
                    + "(?:(?<period>오전|오후)\\s*)?"
                    + "(?:(?<hour>\\d{1,2})(?::(?<minute>\\d{2})|\\s*시(?:\\s*(?<kminute>\\d{1,2})\\s*분)?)\\s*)?"
                    + "(?<suffix>까지|마감|종료)?");
    private static final String NON_SALE = "(?:무료\\s*)?배송|출고|발송|도착|수령|픽업|반품|교환|보증|유통\\s*기한|소비\\s*기한|"
            + "사용\\s*(?:기한|기간|가능)|등록\\s*기한|응모|적립|예약\\s*배송";
    private static final Pattern OTHER_BEFORE = Pattern.compile(
            "(?:" + NON_SALE + ")(?:\\s*(?:예정일?|일정|기간|기한|마감|일))?\\s*[:=~(]?\\s*$");
    private static final Pattern OTHER_AFTER = Pattern.compile(
            "^\\s*(?:였|었|(?:는|도|만)?\\s*[:=]?\\s*(?:" + NON_SALE + "))");
    private static final Pattern SALE_CONTEXT = Pattern.compile("행사|할인|특가|타임딜|판매|세일|쿠폰|프로모션");
    private static final Pattern END_LABEL = Pattern.compile("(?:마감|종료)(?:일|\\s*시각)?\\s*[:=]?\\s*$");
    private static final Pattern DATE_CONTINUES = Pattern.compile("^\\s*(?:\\d|[~/.:\\-]|오전|오후)");

    private DealDeadline() {}

    static Instant fromTitle(String text, Instant postedAt) {
        return read(text, postedAt, false);
    }

    static Instant fromBody(String text, Instant postedAt) {
        return read(text, postedAt, true);
    }

    private static Instant read(String text, Instant postedAt, boolean needsSaleContext) {
        if (postedAt == null || text.isBlank()) return null;
        var posted = postedAt.atZone(SEOUL).toLocalDate();
        Instant deadline = null;
        for (var line : Normalizer.normalize(text, Normalizer.Form.NFKC).split("\\R")) {
            if (needsSaleContext && !SALE_CONTEXT.matcher(line).find()) continue;
            var match = CUTOFF.matcher(line);
            while (match.find()) {
                var before = line.substring(0, match.start());
                var after = line.substring(match.end());
                if (OTHER_BEFORE.matcher(before).find() || OTHER_AFTER.matcher(after).find()) continue;
                if (match.group("suffix") == null
                        && (!END_LABEL.matcher(before).find() || DATE_CONTINUES.matcher(after).find())) continue;
                var parsed = at(match, posted);
                if (parsed == null) continue;
                if (deadline != null && !deadline.equals(parsed)) return null;
                deadline = parsed;
            }
        }
        return deadline;
    }

    private static Instant at(Matcher match, LocalDate posted) {
        try {
            var day = date(match, posted);
            var period = match.group("period");
            var rawHour = match.group("hour");
            if (rawHour == null) return period == null ? startOfDay(day.plusDays(1)) : null;
            var hour = Integer.parseInt(rawHour);
            var minute = number(match, "minute", "kminute", 0);
            if (period != null) {
                if (hour < 1 || hour > 12) return null;
                hour = hour % 12 + (period.equals("오후") ? 12 : 0);
            }
            if (hour == 24 && minute == 0) return startOfDay(day.plusDays(1));
            return day.atTime(hour, minute).atZone(SEOUL).toInstant();
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private static LocalDate date(Matcher match, LocalDate posted) {
        var relative = match.group("relative");
        if (relative != null) {
            return posted.plusDays(relative.equals("오늘") ? 0 : relative.equals("내일") ? 1 : 2);
        }
        var year = number(match, "year", "kyear", 0);
        var month = number(match, "month", "kmonth", 0);
        var day = number(match, "day", "kday", 0);
        if (year != 0) return LocalDate.of(year, month, day);
        if (month - posted.getMonthValue() < -6) year = posted.getYear() + 1;
        else if (month - posted.getMonthValue() > 6) year = posted.getYear() - 1;
        else year = posted.getYear();
        return LocalDate.of(year, month, day);
    }

    private static int number(Matcher match, String first, String second, int fallback) {
        var value = match.group(first);
        if (value == null) value = match.group(second);
        return value == null ? fallback : Integer.parseInt(value);
    }

    private static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(SEOUL).toInstant();
    }
}
