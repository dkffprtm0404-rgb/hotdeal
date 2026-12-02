package com.example.hotdeal;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class MerchantStock {

    private static final String UNKNOWN = "UNKNOWN";
    private static final String IN_STOCK = "IN_STOCK";
    private static final String OUT_OF_STOCK = "OUT_OF_STOCK";
    private static final String CHECK_OPTIONS = "CHECK_OPTIONS";
    private static final Pattern TRACKING = Pattern.compile(
            "(?:utm_[a-z_]+|tracking(?:cd)?|collectioncode|trtypecd|trctgrno|trno|napm|ref)");
    private static final Pattern KURLY_PAGE_DATA = Pattern.compile(
            "<script\\b[^>]*\\bid=\"__NEXT_DATA__\"[^>]*>(.*?)</script\\s*>", Pattern.DOTALL);
    private static final Pattern MONEY = Pattern.compile("\\d{1,12}(?:\\.\\d{1,4})?");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    private enum Store {
        ELEVEN_ST("11번가", "www.11st.co.kr", "/products/(\\d{1,24})(?:/share)?/?", "/products/"),
        LOTTE_ON("롯데ON", "www.lotteon.com", "/(?:p/)?product/(LO\\d{1,24})/?", "/product/"),
        KURLY("컬리", "www.kurly.com", "/goods/(\\d{1,24})/?", "/goods/");

        private final String label;
        private final String host;
        private final Pattern path;
        private final String prefix;

        Store(String label, String host, String path, String prefix) {
            this.label = label;
            this.host = host;
            this.path = Pattern.compile(path);
            this.prefix = prefix;
        }
    }

    private record Product(Store store, String code) {
        URI address() {
            return URI.create("https://" + store.host + store.prefix + code);
        }
    }

    record Price(String currency, BigDecimal amount) {}
    record Listing(String stock, Price price) {}

    private MerchantStock() {}

    static URI productLink(String value) {
        var product = parse(value);
        return product == null ? null : product.address();
    }

    static String storeLabel(URI address) {
        var product = address == null ? null : parse(address.toString());
        return product == null ? null : product.store().label;
    }

    static URI linkedProduct(List<JsonNode> nodes) {
        var products = new HashSet<Product>();
        for (var node : nodes) {
            if (!node.path("@type").asText().equals("Product")) continue;
            for (var offer : offers(node.path("offers"))) {
                var url = offer.path("url").asText();
                if (url.isBlank()) continue;
                var product = parse(url);
                if (product == null) return null;
                products.add(product);
            }
        }
        return products.size() == 1 ? products.iterator().next().address() : null;
    }

    static Listing read(JsonMapper mapper, URI address, List<JsonNode> nodes, String html) {
        var expected = parse(address.toString());
        if (expected == null) return new Listing(UNKNOWN, null);

        var states = new HashSet<String>();
        var prices = new HashSet<Price>();
        for (var node : nodes) {
            if (!node.path("@type").asText().equals("Product")) continue;
            for (var offer : offers(node.path("offers"))) {
                if (!expected.equals(parse(offer.path("url").asText()))) continue;
                var type = offer.path("@type").asText();
                if (type.equals("Offer")) {
                    states.add(availability(offer));
                } else if (type.equals("AggregateOffer") && expected.store() == Store.KURLY) {
                    var status = availability(offer);
                    states.add(status.equals(IN_STOCK) && offer.path("offerCount").asInt(0) != 1 ? CHECK_OPTIONS : status);
                }
                prices.add(price(offer, type, expected.store()));
            }
        }
        var stock = states.size() == 1 ? states.iterator().next() : UNKNOWN;
        if (expected.store() == Store.KURLY && states.size() <= 1) {
            stock = reconcileKurlyStock(stock, kurlyOptions(mapper, expected, html));
        }
        var price = stock.equals(IN_STOCK) && prices.size() == 1 ? prices.iterator().next() : null;
        return new Listing(stock, price);
    }

    private static String reconcileKurlyStock(String structured, String page) {
        if (page == null) return structured;
        if (page.equals(UNKNOWN)) return UNKNOWN;
        if (structured.equals(UNKNOWN) || structured.equals(page)) return page;
        if (structured.equals(CHECK_OPTIONS) && !page.equals(OUT_OF_STOCK)) return page;
        return UNKNOWN;
    }

    private static Price price(JsonNode offer, String type, Store store) {
        if (!availability(offer).equals(IN_STOCK)) return null;
        var currency = offer.path("priceCurrency").asText();
        if (!CURRENCY.matcher(currency).matches()) return null;
        if (type.equals("Offer")) {
            var amount = amount(offer.path("price").asText());
            return amount == null ? null : new Price(currency, amount);
        }
        if (!type.equals("AggregateOffer") || store != Store.KURLY || offer.path("offerCount").asInt(0) != 1) return null;
        var low = amount(offer.path("lowPrice").asText());
        return low != null && low.equals(amount(offer.path("highPrice").asText())) ? new Price(currency, low) : null;
    }

    private static BigDecimal amount(String value) {
        if (!MONEY.matcher(value).matches()) return null;
        var amount = new BigDecimal(value).stripTrailingZeros();
        return amount.signum() > 0 ? amount : null;
    }

    private static String kurlyOptions(JsonMapper mapper, Product expected, String html) {
        var data = KURLY_PAGE_DATA.matcher(html);
        if (!data.find()) return null;
        try {
            var product = mapper.readTree(data.group(1)).path("props").path("pageProps").path("product");
            if (!expected.code().equals(product.path("no").asText())) return null;
            if (product.path("isSoldOut").isBoolean() && product.path("isSoldOut").asBoolean()) return OUT_OF_STOCK;

            var options = product.path("dealProducts");
            if (!options.isArray() || options.isEmpty()) return available(product) ? IN_STOCK : UNKNOWN;
            int available = 0;
            int soldOut = 0;
            for (var option : options) {
                var out = option.path("isSoldOut");
                if (out.isBoolean() && out.asBoolean()) soldOut++;
                else if (available(option)) available++;
            }
            if (available == options.size() && available(product)) return IN_STOCK;
            if (soldOut == options.size()) return OUT_OF_STOCK;
            return available > 0 ? CHECK_OPTIONS : UNKNOWN;
        } catch (JacksonException invalid) {
            return null;
        }
    }

    private static boolean available(JsonNode product) {
        var out = product.path("isSoldOut");
        var enabled = product.path("isPurchaseStatus");
        return out.isBoolean() && !out.asBoolean() && enabled.isBoolean() && enabled.asBoolean();
    }

    private static String availability(JsonNode offer) {
        return switch (offer.path("availability").asText()) {
            case "https://schema.org/InStock", "http://schema.org/InStock" -> IN_STOCK;
            case "https://schema.org/OutOfStock", "http://schema.org/OutOfStock",
                 "https://schema.org/SoldOut", "http://schema.org/SoldOut",
                 "https://schema.org/Discontinued", "http://schema.org/Discontinued" -> OUT_OF_STOCK;
            default -> UNKNOWN;
        };
    }

    private static List<JsonNode> offers(JsonNode value) {
        if (!value.isArray()) return List.of(value);
        var entries = new ArrayList<JsonNode>();
        value.forEach(entries::add);
        return entries;
    }

    private static Product parse(String value) {
        try {
            var uri = URI.create(value.strip());
            if ((!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()))
                    || uri.getUserInfo() != null || uri.getPort() != -1 || uri.getRawPath() == null
                    || !trackingOnly(uri.getRawQuery())) return null;
            for (var store : Store.values()) {
                if (!store.host.equals(uri.getHost())) continue;
                var match = store.path.matcher(uri.getRawPath());
                return match.matches() ? new Product(store, match.group(1)) : null;
            }
            return null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean trackingOnly(String query) {
        if (query == null || query.isBlank()) return true;
        for (var parameter : query.split("&")) {
            var key = parameter.split("=", 2)[0].toLowerCase(Locale.ROOT);
            if (!TRACKING.matcher(key).matches()) return false;
        }
        return true;
    }
}
