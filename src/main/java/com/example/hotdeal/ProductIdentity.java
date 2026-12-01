package com.example.hotdeal;

import java.math.BigDecimal;
import java.util.TreeSet;
import java.util.regex.Pattern;

final class ProductIdentity {

    private static final String MODEL_END = "(?:(?![a-z0-9])|(?=black|white|gr[ae]y|silver|blue|navy|pink|green|"
            + "ivory|beige|red|purple|graphite|cream|bluetooth|wireless))";
    private static final Pattern SAMSUNG_MODEL = Pattern.compile(
            "(?:(?<![a-z\\d])|(?<=samsung))sm[-_]?([a-z]\\d{3,4}[a-z0-9]{0,2})" + MODEL_END);
    private static final Pattern SONY_MODEL = Pattern.compile(
            "(?:(?<![a-z\\d])|(?<=sony))(w[fh])[-_]?1000xm([3-6])" + MODEL_END);
    private static final Pattern BUDS = Pattern.compile("(?:갤럭시)?버즈4(?!\\d)(프로)?|(?:galaxy)?buds4(?!\\d)(pro)?");
    private static final Pattern BUDS_ON = Pattern.compile(
            "(?:갤럭시)?버즈온(?!라인)|(?:galaxy)?budson(?=$|[^a-z0-9]|bluetooth|wireless|earbuds?|clip|black)");
    private static final String BUDS_ON_MODEL = "samsung:smu600n";
    private static final Pattern HARMAN_LUNA = Pattern.compile(
            "(?:하만[·/_-]?카돈|harman[·/_-]?kardon)[-_]?(?:luna|루나)(?:[-_]?([12]))?"
                    + "(?=$|[^a-z0-9]|portable|wireless|bluetooth|speaker|black|gr[ae]y)");
    private static final Pattern BOSE_QC_ULTRA = Pattern.compile(
            "(?:보스|bose)(?:quietcomfort|콰이어트컴포트|qc)[-_]?(?:ultra|울트라)");
    private static final Pattern CUSHION_BUNDLE = Pattern.compile(
            "\\+(?:정품)?(?:이어쿠션|이어패드|earcushions?)|(?:이어쿠션|이어패드|earcushions?)(?:포함|동봉)|withearcushions?");
    private static final Pattern SAMSUNG_SSD = Pattern.compile("(?<!\\d)([89]\\d{2})(pro|evoplus|evo|qvo)");
    private static final Pattern ASUS_DUAL = Pattern.compile("(?:asusdual|에이수스듀얼|아수스듀얼)(?:geforce)?rtx(\\d{4})(tisuper|ti|super)?");
    private static final Pattern LOGITECH = Pattern.compile(
            "(?:(?<![a-z\\d])|(?<=logitech))(g\\d{3}|mxmaster3s|mxanywhere3s)" + MODEL_END);
    private static final Pattern CAPACITY = Pattern.compile("(?<![\\d.])(\\d{1,4}(?:\\.\\d{1,2})?)(tb|gb)(?![a-z])");
    private static final Pattern DIMENSION = Pattern.compile("(?<![\\d.])(\\d{1,3}(?:\\.\\d{1,2})?)(인치|mm|cm|eu)(?![a-z])");
    private static final Pattern QUANTITY = Pattern.compile("(?<!\\d)(\\d{1,3})(?:개입|개|병|캔|봉|팩|족|세트)");
    private static final Pattern BONUS_PACK = Pattern.compile("(?<!\\d)(\\d{1,2})\\+(\\d{1,2})(?!\\d)");
    private static final Pattern BRAND = Pattern.compile("오리온|농심|오뚜기|롯데칠성|롯데제과|크라운|해태|삼양|빙그레|코카콜라");
    private static final Pattern PACKAGED = Pattern.compile(
            "(.+?)(?<![\\d.])(\\d{1,6}(?:\\.\\d{1,3})?)(kg|ml|g|l)[x×*]?(\\d{1,3})(개입|개|병|캔|봉|팩)"
                    + "(?:무료배송|무배|당일출고|특가|행사|한정|묶음|세일)*");
    private static final Pattern AMBIGUOUS = Pattern.compile(
            "호환|전용케이스|케이스|액정보호|보호필름|이어팁|키캡|택[1-9]|랜덤|증정|사은품|묶음선택|외\\d+종"
                    + "|완본체|조립pc|노트북|데스크톱|(?:옵션|색상|사이즈)선택|옵션별|택일|중택");
    private static final Pattern CONDITIONAL = Pattern.compile(
            "와우회원|와우전용|로켓와우|와우가|멤버십|네이버플러스|쿠폰|캐시백|포인트적립"
                    + "|카카오페이|페이코|간편결제|삼롯|카드|카할|청구할인|체감가|체감\\d");

    private ProductIdentity() {}

    static String fromTitle(String title) {
        var item = itemKey(title);
        if (item == null) return null;
        var terms = priceTerms(title);
        return terms == null ? null : item + "|" + terms;
    }

    static boolean standardPrice(String title) {
        return "standard".equals(priceTerms(title));
    }

    static String itemKey(String title) {
        if (title == null || title.isBlank() || AMBIGUOUS.matcher(title).find()) return null;
        if (BUDS_ON.matcher(title).find() && BUDS.matcher(title).find()) return null;

        var model = model(title);
        if (model == null) return packaged(title);
        var recognizedAudio = model.equals(BUDS_ON_MODEL) || model.startsWith("harman:luna")
                || model.startsWith("bose:qc-ultra-headphones-");
        if (recognizedAudio && contains(title, "교체용", "전용충전기", "충전독", "보호커버", "replacement",
                "case", "cover", "pouch", "speakerstand", "forbose", "forharmankardon", "forgalaxybudson")) return null;
        var variants = new TreeSet<String>();
        var capacityText = title;
        if (model.startsWith("asus-dual:")) {
            var gpu = ASUS_DUAL.matcher(title);
            if (gpu.find()) capacityText = title.substring(gpu.end());
        }
        var capacity = CAPACITY.matcher(capacityText);
        while (capacity.find()) variants.add("capacity:" + amount(capacity.group(1)) + capacity.group(2));
        if ((model.startsWith("ssd:") || model.startsWith("asus-dual:")) && variants.isEmpty()) return null;

        var dimension = DIMENSION.matcher(title);
        while (dimension.find()) variants.add("size:" + amount(dimension.group(1)) + dimension.group(2));
        var quantity = QUANTITY.matcher(title);
        while (quantity.find()) {
            if (!quantity.group(1).equals("1")) variants.add("quantity:" + quantity.group(1));
        }
        var bonus = BONUS_PACK.matcher(title);
        while (bonus.find()) variants.add("bonus:" + bonus.group());

        var colorText = title.replace("블루투스", "").replace("bluetooth", "")
                .replace("블랙프라이데이", "").replace("blackfriday", "");
        add(variants, colorText, "black", "블랙", "검정", "검은색", "black");
        add(variants, colorText, "white", "화이트", "흰색", "white");
        add(variants, colorText, "gray", "그레이", "회색", "gray", "grey");
        add(variants, colorText, "graphite", "그라파이트", "그래파이트", "graphite");
        add(variants, colorText, "silver", "실버", "은색", "silver");
        add(variants, colorText, "blue", "블루", "파란색", "blue");
        add(variants, colorText, "navy", "네이비", "navy");
        add(variants, colorText, "pink", "핑크", "분홍", "pink");
        add(variants, colorText, "green", "그린", "녹색", "green");
        add(variants, colorText, "ivory", "아이보리", "ivory");
        add(variants, colorText, "cream", "크림", "cream");
        add(variants, colorText, "beige", "베이지", "beige");
        add(variants, colorText, "red", "레드", "빨강", "빨간색");
        add(variants, colorText, "purple", "퍼플", "보라", "purple");
        if (model.equals(BUDS_ON_MODEL)) variants.add("black");
        if (model.startsWith("bose:qc-ultra-headphones-")) {
            if (CUSHION_BUNDLE.matcher(title).find()) variants.add("ear-cushions");
            add(variants, colorText, "white-smoke", "화이트스모크", "whitesmoke");
            add(variants, colorText, "midnight-violet", "미드나잇바이올렛", "midnightviolet");
            add(variants, colorText, "desert-gold", "데저트골드", "desertgold");
            add(variants, colorText, "driftwood-sand", "드리프트우드샌드", "driftwoodsand");
            add(variants, colorText, "moonstone-blue", "문스톤블루", "moonstoneblue");
            add(variants, title, "kidsuper", "키드수퍼", "키드슈퍼", "kidsuper");
        }
        add(variants, title, "limited", "리미티드", "한정판", "limitededition", "에디션");
        add(variants, title, "refurbished", "리퍼", "refurb");
        add(variants, title, "used", "중고", "used");
        add(variants, title, "display", "전시품", "전시상품", "전시");
        add(variants, title, "open-box", "개봉품", "박스훼손", "openbox");
        add(variants, title, "import", "직구", "병행수입", "해외판");
        add(variants, title, "domestic", "국내정발", "국내판", "정식발매");
        add(variants, title, "region:latin-america", "라틴아메리칸", "라틴아메리카", "중남미판", "latinamerican");
        add(variants, title, "region:us", "미국판", "미국버전", "usversion", "usaedition");
        add(variants, title, "region:jp", "일본판", "일본버전", "japanversion");
        add(variants, title, "region:cn", "중국판", "중국버전", "중국내수", "chinaversion");
        add(variants, title, "region:eu", "유럽판", "유럽버전", "euversion");
        add(variants, title, "region:global", "글로벌판", "글로벌버전", "globalversion");
        add(variants, title, "heatsink", "방열판", "heatsink");
        add(variants, title, "without-heatsink", "방열판미포함", "방열판제외", "방열판없");
        if (model.startsWith("asus-dual:")) add(variants, capacityText, "oc", "oc", "오버클럭");
        return model + "|" + String.join(",", variants);
    }

    private static String model(String title) {
        var code = SAMSUNG_MODEL.matcher(title);
        if (code.find()) {
            var first = code.group(1);
            while (code.find()) {
                if (!code.group(1).equals(first)) return null;
            }
            var alias = buds(title);
            return alias != null && !alias.equals("samsung:sm" + first) ? null : "samsung:sm" + first;
        }
        var buds = buds(title);
        if (buds != null) return buds;

        var sony = SONY_MODEL.matcher(title);
        if (sony.find()) {
            var model = "sony:" + sony.group(1) + "1000xm" + sony.group(2);
            return sony.find() ? null : model;
        }
        if (contains(title, "삼성", "samsung")) {
            var ssd = SAMSUNG_SSD.matcher(title);
            if (ssd.find()) {
                var model = "ssd:samsung:" + ssd.group(1) + ssd.group(2);
                return ssd.find() ? null : model;
            }
        }
        var dual = ASUS_DUAL.matcher(title);
        if (dual.find()) {
            var model = "asus-dual:rtx" + dual.group(1) + (dual.group(2) == null ? "" : dual.group(2));
            return dual.find() ? null : model;
        }
        if (contains(title, "로지텍", "logitech")) {
            var logitech = LOGITECH.matcher(title);
            if (logitech.find()) {
                var model = "logitech:" + logitech.group(1);
                return logitech.find() ? null : model;
            }
        }

        var luna = HARMAN_LUNA.matcher(title);
        if (luna.find() && !contains(title, "전용", "거치대", "스탠드", "파우치")) {
            return "2".equals(luna.group(1)) ? "harman:luna2" : "harman:luna";
        }
        return boseHeadphones(title);
    }

    private static String buds(String title) {
        if (BUDS_ON.matcher(title).find()) return BUDS_ON_MODEL;
        var name = BUDS.matcher(title);
        if (!name.find()) return null;
        return "samsung:sm" + (name.group(1) != null || name.group(2) != null ? "r640" : "r540");
    }

    private static String boseHeadphones(String title) {
        if (!BOSE_QC_ULTRA.matcher(title).find() || !contains(title, "헤드폰", "headphone")
                || contains(title, "이어버드", "earbuds", "교체용", "전용이어쿠션", "전용이어패드")) return null;
        if (contains(title, "이어쿠션", "이어패드", "earcushion") && !CUSHION_BUNDLE.matcher(title).find()) return null;

        var first = contains(title, "1세대", "1stgen", "1gen", "gen1");
        var second = contains(title, "2세대", "2ndgen", "2gen", "gen2");
        if (first == second) return null;
        return first ? "bose:qc-ultra-headphones-1" : "bose:qc-ultra-headphones-2";
    }

    private static String packaged(String title) {
        var brand = BRAND.matcher(title);
        if (!brand.find()) return null;
        var remainder = title.substring(brand.end()).replaceAll("[\\[\\]()_·,-]", "");
        var pack = PACKAGED.matcher(remainder);
        if (!pack.matches()) return null;

        var name = pack.group(1).replaceFirst("(?:과자|스낵)$", "");
        if (name.equals("황치즈미쯔")) name = "미쯔황치즈";
        if (name.isBlank()) return null;
        var unit = pack.group(3);
        var size = new BigDecimal(pack.group(2));
        if (unit.equals("kg") || unit.equals("l")) {
            size = size.movePointRight(3);
            unit = unit.equals("kg") ? "g" : "ml";
        }
        var quantityUnit = pack.group(5).equals("개입") ? "개" : pack.group(5);
        return "pack:" + brand.group() + ":" + name + "|" + size.stripTrailingZeros().toPlainString() + unit
                + "|" + pack.group(4) + quantityUnit;
    }

    private static String priceTerms(String title) {
        title = title.replace("그래픽카드", "").replace("메모리카드", "").replace("캡처카드", "");
        if (!CONDITIONAL.matcher(title).find()) return "standard";
        if (contains(title, "쿠폰", "캐시백", "포인트적립", "카카오페이", "페이코", "간편결제", "삼롯", "카할")
                || title.contains("체감가") || title.matches(".*체감\\d.*")) return null;
        var terms = new TreeSet<String>();
        for (var bank : new String[]{"신한", "삼성", "롯데", "국민", "현대", "하나", "우리", "농협", "비씨"}) {
            if (title.contains(bank + "카드")) terms.add("card:" + bank);
        }
        if (title.contains("카드") && terms.isEmpty()) return null;
        if (title.contains("청구할인")) {
            if (terms.isEmpty()) return null;
            terms.add("statement-discount");
        }
        if (contains(title, "와우회원", "와우전용", "로켓와우", "와우가")) terms.add("coupang-wow");
        if (title.contains("네이버플러스")) terms.add("naver-plus");
        if (title.contains("멤버십") && terms.isEmpty()) return null;
        return terms.isEmpty() ? null : String.join(",", terms);
    }

    private static String amount(String value) {
        return new BigDecimal(value).stripTrailingZeros().toPlainString();
    }

    private static void add(TreeSet<String> markers, String title, String marker, String... parts) {
        if (contains(title, parts)) markers.add(marker);
    }

    private static boolean contains(String title, String... parts) {
        for (var part : parts) if (title.contains(part)) return true;
        return false;
    }
}
