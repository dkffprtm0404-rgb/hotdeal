package com.example.hotdeal;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

record DealPost(String id, String source, String url, String title, String price,
                String market, String shipping, Instant postedAt) {

    private static final Pattern ID = Pattern.compile("([a-z]+):(\\d+)");
    private static final Map<String, String> ARTICLE_URLS = Map.of(
            "fmkorea", "https://www.fmkorea.com/",
            "arca", "https://arca.live/b/hotdeal/",
            "quasarzone", "https://quasarzone.com/bbs/qb_saleinfo/views/",
            "ppomppu", "https://www.ppomppu.co.kr/zboard/view.php?id=ppomppu&no=",
            "ruliweb", "https://bbs.ruliweb.com/market/board/1020/read/",
            "clien", "https://www.clien.net/service/board/jirum/");
    private static final Pattern WON = Pattern.compile("(?:(\\d+)원|₩(\\d+))");
    private static final Pattern FOREIGN = Pattern.compile("(US\\$|\\$|USD|JPY|¥|€|EUR|£|GBP)(\\d+(?:\\.\\d+)?)");
    private static final Map<String, String> CURRENCIES = Map.of(
            "US$", "USD", "$", "USD", "¥", "JPY", "€", "EUR", "£", "GBP");

    static String urlFor(String source, String number) {
        var prefix = ARTICLE_URLS.get(source);
        return prefix == null ? null : prefix + number;
    }

    static boolean valid(DealPost post) {
        if (post == null || post.id == null || post.title == null || post.title.isBlank()
                || post.market == null || post.shipping == null || post.postedAt == null) return false;
        var id = ID.matcher(post.id);
        if (!id.matches() || !id.group(1).equals(post.source)) return false;
        var expectedUrl = urlFor(id.group(1), id.group(2));
        return expectedUrl != null && expectedUrl.equals(post.url);
    }

    static String priceKey(String price) {
        if (price == null) return "";
        var value = Normalizer.normalize(price, Normalizer.Form.NFKC)
                .replaceAll("(?U)[,\\s]", "").toUpperCase(Locale.ROOT);
        if (value.equals("무료")) return "KRW:0";
        var won = WON.matcher(value);
        if (won.matches()) {
            return "KRW:" + numberValue(won.group(1) != null ? won.group(1) : won.group(2));
        }
        var foreign = FOREIGN.matcher(value);
        if (!foreign.matches()) return "";
        var currency = CURRENCIES.getOrDefault(foreign.group(1), foreign.group(1));
        return currency + ":" + numberValue(foreign.group(2));
    }

    private static String numberValue(String value) {
        return new BigDecimal(value).stripTrailingZeros().toPlainString();
    }
}
