package com.example.hotdeal;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class DaangnUsedListings {
    private static final String ORIGIN = "https://www.daangn.com";
    static final String SEARCH_PATH = "/kr/search/buy-sell/";
    private static final String PAGE_DATA = "window.__remixContext = ";
    private static final String GRADE_WORD = "(?<grade>미개봉(?:급)?+|s{1,2}\\h*(?:등\\h*)?급)";
    private static final Pattern TITLE_GRADE = Pattern.compile("(?iu)(?<![a-z0-9])" + GRADE_WORD
            + "(?!\\h*(?:[이은는가]\\h*)?(?:아[님닌니]|x\\b|으로\\h*구매))");
    private static final Pattern DESCRIPTION_GRADE = Pattern.compile("(?imu)(?:^|\\s|[\\[(])" + GRADE_WORD
            + "(?=\\h*(?:입니다|이고|이며|이에요|예요|상태(?:입니다|예요)|새\\h*(?:상품|제품)|판매합니다|팝니다|[.!)]?\\h*$))");
    // The search page can return nearby neighborhoods. Its listings identify the neighborhood by name.
    private static final Set<String> ILSAN = Set.of("식사동", "중산동", "백석동", "장항동", "풍동", "정발산동", "백석1동", "마두동",
            "장항1동", "마두1동", "장항2동", "성석동", "백석2동", "풍산동", "마두2동", "사리현동", "설문동", "고봉동", "산황동",
            "문봉동", "지영동", "대화동", "탄현동", "덕이동", "주엽동", "일산동", "일산3동", "주엽1동", "일산1동", "가좌동",
            "주엽2동", "일산2동", "송포동", "송산동", "구산동", "법곳동");
    private static final Set<String> MAPO = Set.of("상암동", "서교동", "합정동", "공덕동", "망원동", "성산동", "연남동", "아현동",
            "동교동", "도화동", "대흥동", "염리동", "상수동", "신수동", "성산제2동", "노고산동", "신공덕동", "창전동", "마포동",
            "성산제1동", "용강동", "망원제1동", "망원제2동", "서강동", "현석동", "당인동", "구수동", "토정동", "하중동");

    @FunctionalInterface
    interface Reader {
        PublicPage.Response read(URI url, CookieManager cookies) throws IOException;
    }

    private final JsonMapper mapper;
    private final Reader reader;

    DaangnUsedListings(JsonMapper mapper, Reader reader) {
        this.mapper = mapper;
        this.reader = reader;
    }

    JsonNode search(String regionId, String regionName, List<String> terms) {
        var allowed = switch (regionId) {
            case "1559", "1566" -> ILSAN;
            case "231" -> MAPO;
            default -> Set.of(regionName);
        };
        var rows = mapper.createArrayNode();
        boolean blocked = false;
        for (var term : terms) {
            if (blocked) {
                rows.addObject().put("query", term).put("status", "ERROR");
                continue;
            }
            try {
                // The Mapo search can fall back to nationwide results when a region parameter is present.
                var address = "231".equals(regionId)
                        ? URI.create(ORIGIN + SEARCH_PATH + "?only_on_sale=true&q=" + encode("합정 " + term))
                        : searchAddress(regionId, regionName, term);
                var response = readSearch(address);
                blocked = response.status() == 403 || response.status() == 429;
                var articles = response.status() == 200 ? articles(response.body()) : mapper.missingNode();
                if (!articles.isArray()) {
                    rows.addObject().put("query", term).put("status", "ERROR");
                    continue;
                }
                var count = rows.size();
                for (var article : articles) {
                    var area = article.path("region").path("name").asText();
                    var href = article.path("href").asText();
                    if (!allowed.contains(area) || !"Ongoing".equals(article.path("status").asText())
                            || !href.startsWith("/kr/buy-sell/")) continue;
                    var title = article.path("title").asText();
                    rows.addObject().put("query", term).put("status", "OK").put("listingStatus", "Ongoing")
                            .put("availability", "available").put("region", area).put("url", ORIGIN + href)
                            .put("title", title).put("price", article.path("price").asLong(0))
                            .put("condition", declaredGrade(title, article.path("content").asText()))
                            .put("postedAt", article.path("createdAt").asText()).put("boostedAt", article.path("boostedAt").asText());
                }
                if (rows.size() == count) rows.addObject().put("query", term).put("status", "NOT_FOUND");
            } catch (IOException | JacksonException | IllegalArgumentException ignored) {
                rows.addObject().put("query", term).put("status", "ERROR");
            }
        }
        return rows;
    }

    private PublicPage.Response readSearch(URI address) throws IOException {
        // Daangn sets the chosen neighborhood during the canonical search redirect.
        var cookies = new CookieManager();
        var response = reader.read(address, cookies);
        if (response.status() < 300 || response.status() >= 400 || response.location() == null) return response;
        var redirect = address.resolve(response.location());
        if (!ORIGIN.equals(redirect.getScheme() + "://" + redirect.getRawAuthority())
                || !SEARCH_PATH.equals(redirect.getPath())) return response;
        return reader.read(redirect, cookies);
    }

    private JsonNode articles(String html) {
        int offset = html.indexOf(PAGE_DATA);
        if (offset < 0) return mapper.missingNode();
        int start = offset + PAGE_DATA.length();
        int end = html.indexOf("</script>", start);
        if (end < 0) return mapper.missingNode();
        var json = html.substring(start, end).strip();
        if (json.endsWith(";")) json = json.substring(0, json.length() - 1);
        return mapper.readTree(json).path("state").path("loaderData").path("routes/_buy-sell-shell").path("buySellArticles");
    }

    static URI searchAddress(String regionId, String regionName, String term) {
        return URI.create(ORIGIN + SEARCH_PATH + "?in=" + encode(regionName) + "-" + regionId
                + "&q=" + encode(term) + "&only_on_sale=true");
    }

    static String declaredGrade(String title, String description) {
        var grade = TITLE_GRADE.matcher(title);
        if (grade.find()) return grade.group("grade").startsWith("미개봉") ? "미개봉" : "S급";
        grade = DESCRIPTION_GRADE.matcher(description);
        return grade.find() ? (grade.group("grade").startsWith("미개봉") ? "미개봉" : "S급") : "";
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
