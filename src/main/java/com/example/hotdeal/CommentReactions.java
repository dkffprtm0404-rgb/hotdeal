package com.example.hotdeal;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.web.util.HtmlUtils;

final class CommentReactions {

    private static final int MAX_COMMENTS = 40;

    private static final Pattern BLOCK_QUOTE = Pattern.compile("(?is)<blockquote\\b[^>]*>.*?</blockquote\\s*>");
    private static final Pattern HTML_BREAK = Pattern.compile("(?i)<(?:br\\b[^>]*|/(?:p|div|li)\\s*)>");
    private static final Pattern MARKUP = Pattern.compile("<[^<>]*>");
    private static final Pattern QUOTED_LINE = Pattern.compile("(?m)^\\h*>[^\\r\\n]*");
    private static final Pattern INLINE_QUOTE = Pattern.compile("\"[^\"\\r\\n]+\"|“[^”\\r\\n]+”|‘[^’\\r\\n]+’");
    private static final Pattern DECORATION = Pattern.compile("[ᄏ휴ᅮᄃ\\p{Cf}\\uFE0E\\uFE0F]|ᄀᄉ|ᄉᄉ");
    private static final Pattern KEY_DECORATION = Pattern.compile("[^\\p{L}\\p{N}?.]+|(?<!\\d)\\.|\\.(?!\\d)");
    private static final Pattern REPEATED_QUESTION = Pattern.compile("\\?{2,}");

    private static final Pattern CLAUSE_BREAK = Pattern.compile(
            "(?<=[!?])\\h*|\\R+|(?<!\\d)[.,]|[.,](?!\\d)|[。;]+|\\h+(?=(?:근데|다만|그런데|하지만)\\h)");
    private static final Pattern QUESTION = Pattern.compile(
            "\\?|(?:인가(?:요)?|건가(?:요)?|건지|는지|[을ㄹ]까(?:요)?|까요|습니까|[되됐좋있없싸았었했]나요|싼가요|냐|맞죠)\\h*[~…]*$");
    private static final Pattern CONDITION = Pattern.compile(
            "(?:있|없|싸|맞|되|풀리|오|좋|먹|쓰|내려가)(?:으)?면(?:\\h|$)|(?:다면|라면)(?:\\h|$)");
    private static final Pattern QUALIFIER = Pattern.compile(
            "퍽이나|개뿔|비꼬는|비꼼|이\\h*가격에\\h*누가|싸서.{0,8}(?:무섭|쌔하|쎄하)");
    private static final Pattern PREVIOUS_OFFER = Pattern.compile(
            "(?:^|\\h)(?:예전에|저번(?:에|엔|에는|에도)|이전(?:에|엔)|지난\\h*번(?:에|엔)?|전에|전에는"
                    + "|지난\\h*(?:주|달|해)(?:에|엔)?|당시|그때(?:에|는)?)(?=\\h|$)");
    private static final Pattern CURRENT_OFFER = Pattern.compile(
            "(?:^|\\h)(?:이번(?:에|엔|에는)|오늘(?:은|도)?|지금(?:은|도)?|방금|현재|이\\h*딜(?:은|로|도)?)(?=\\h|$)");

    private static final Pattern NEGATION_BEFORE = Pattern.compile("(?:^|[^\\p{L}\\p{N}])(?:안|못)\\h*$");
    private static final Pattern NEGATION_AFTER = Pattern.compile(
            "^(?:하?(?:지(?:는|도)?|진)\\h*(?:않|못)|[은는이]?\\h*(?:(?:건|게|거는?|이)\\h*)?(?:아니|아닌|아님))");
    private static final Pattern NON_ASSERTED = Pattern.compile(
            "^(?:[을를]|겠|(?:으)?면|다면|[는은인]?\\h*줄\\h*알|[다라](?:고|는|던|니)"
                    + "|[어나]?\\h*보(?:이|여|였|네|임)|(?:긴|진|기(?:는)?)\\h*한데"
                    + "|\\h*(?:같(?:아|습|음)|듯|예정|비교|검색)|게\\h*사(?:는|려))");

    private static final String PRICE_SUBJECT = "(?:가격(?:대)?|가성비)(?:이|가|은|는|도|만)?\\h*";
    private static final Pattern GOOD_PRICE = Pattern.compile(
            "(?<![비감러휩])(?:싸(?=다|네|요|고|서|지|진|긴|기|면|구|겠|더|게|죠|\\W|$)|싼(?=데|가|\\W|$))"
                    + "|저렴(?=하|했|한|합|해|허|\\W|$)|역대\\h*(?:최저가|가)"
                    + "|" + PRICE_SUBJECT + "(?:(?:진짜|너무|넘|정말|꽤|참|완전|좀)\\h*)?(?:좋|괜찮|착하)");
    private static final Pattern BOUGHT = Pattern.compile(
            "샀|(?<!소리\\h{0,3}|고함\\h{0,3})질렀|질러\\h*(?:봤|봄)|사\\h*(?:봤|봣|봄)"
                    + "|(?:구매|주문|결제)\\h*(?:했|햇|함|완료)|(?:^|\\h)구매$"
                    + "|(?:저도|나도|일단|그냥|바로|하나|박스|개|팩|봉|병)\\h*삼(?=\\h|$)");
    private static final Pattern GOOD_TASTE = Pattern.compile(
            "맛\\h*(?:있|(?:이|은|도)?\\h*좋)|맛나(?=다|네|요|지|고|면|겠|\\W|$)");

    private static final Pattern PRICE_WARNING = Pattern.compile(
            "비싸|비싼(?=데|\\W|$)|" + PRICE_SUBJECT + "(?:세|쎄)(?=다|네|요|긴|\\W|$)"
                    + "|" + PRICE_SUBJECT + "안\\h*(?:좋|괜찮)|(?:가격|금액).{0,8}(?:올랐|올렸|인상)");
    private static final Pattern OTHER_WARNING = Pattern.compile(
            "맛\\h*없|맛(?:이|은|도)?\\h*안\\h*좋|비추|가품(?!용)|바이럴"
                    + "|(?<!\\p{L})낚시(?=[^\\p{L}\\p{N}]|$|글|예요|네요|임|입니다)"
                    + "|별로(?=\\h*(?:$|[.!?~]|네요|예요|였|임|입니다))"
                    + "|쿠폰.{0,12}(?:안\\h*(?:되|돼|됨|먹|들어가)|끝났|종료|마감)"
                    + "|(?:사용\\h*(?:가능\\h*)?기간|(?:유통|소비)\\h*기한)(?:이|은)?\\h*짧"
                    + "|(?:반품|환불|주문\\h*취소)\\h*(?:했|합|함|할|신청|완료)");
    private static final Pattern SOLD_OUT = Pattern.compile(
            "품절(?!\\h*(?:풀|해제|되기\\h*전|이었|됐었|되었었))"
                    + "|재고(?:가|는|도)?\\h*(?:없(?!었)|소진|0\\h*(?:개|$))");
    private static final Pattern RESTOCK = Pattern.compile("품절.{0,12}(?:풀렸|풀림|해제됐|재입고됐)");

    private CommentReactions() {}

    static DealEvidence.Reactions analyze(List<String> comments) {
        var seen = new HashSet<String>();
        int positive = 0, goodPrice = 0, bought = 0, goodTaste = 0, warnings = 0;
        boolean soldOut = false;
        for (var raw : comments) {
            if (seen.size() == MAX_COMMENTS) break;
            if (raw == null || raw.isBlank()) continue;

            var comment = normalize(raw);
            var key = KEY_DECORATION.matcher(comment.toLowerCase(Locale.ROOT)).replaceAll("");
            key = REPEATED_QUESTION.matcher(key).replaceAll("?");
            if (key.isEmpty() || !seen.add(key)) continue;

            var signals = classify(comment);
            soldOut |= signals.soldOut();
            if (signals.warning()) {
                warnings++;
                continue;
            }
            if (signals.price()) goodPrice++;
            if (signals.purchase()) bought++;
            if (signals.taste()) goodTaste++;
            if (signals.price() || signals.purchase() || signals.taste()) positive++;
        }
        return new DealEvidence.Reactions(seen.size(), positive, goodPrice, bought, goodTaste, warnings,
                !soldOut && positive >= 2 && positive > warnings * 2);
    }

    private static Signals classify(String comment) {
        boolean price = false, purchase = false, taste = false, warning = false, soldOut = false;
        for (var raw : CLAUSE_BREAK.split(comment)) {
            var clause = raw.strip();
            if (clause.isEmpty() || QUESTION.matcher(clause).find() || CONDITION.matcher(clause).find()) continue;

            boolean currentOffer = !PREVIOUS_OFFER.matcher(clause).find() || CURRENT_OFFER.matcher(clause).find();
            soldOut |= currentOffer && !RESTOCK.matcher(clause).find() && hasSignal(clause, SOLD_OUT, false);
            warning |= (currentOffer && (hasSignal(clause, PRICE_WARNING, false) || hasSignal(clause, GOOD_PRICE, true)))
                    || hasSignal(clause, OTHER_WARNING, false) || hasSignal(clause, GOOD_TASTE, true);
            if (QUALIFIER.matcher(clause).find()) continue;

            price |= currentOffer && hasSignal(clause, GOOD_PRICE, false);
            purchase |= currentOffer && hasSignal(clause, BOUGHT, false);
            taste |= hasSignal(clause, GOOD_TASTE, false);
        }
        return new Signals(price, purchase, taste, warning || soldOut, soldOut);
    }

    private static boolean hasSignal(String clause, Pattern signal, boolean negated) {
        var matches = signal.matcher(clause);
        while (matches.find()) {
            var after = clause.substring(matches.end());
            if (NON_ASSERTED.matcher(after).find()) continue;
            boolean negationBefore = NEGATION_BEFORE.matcher(clause.substring(0, matches.start())).find();
            boolean negationAfter = NEGATION_AFTER.matcher(after).find();
            if (!(negationBefore && negationAfter) && (negationBefore || negationAfter) == negated) return true;
        }
        return false;
    }

    private static String normalize(String raw) {
        var text = BLOCK_QUOTE.matcher(raw).replaceAll("\n");
        text = HTML_BREAK.matcher(text).replaceAll("\n");
        text = MARKUP.matcher(text).replaceAll("");
        text = Normalizer.normalize(HtmlUtils.htmlUnescape(text), Normalizer.Form.NFKC);
        text = QUOTED_LINE.matcher(text).replaceAll("");
        text = INLINE_QUOTE.matcher(text).replaceAll(" ");
        return DECORATION.matcher(text).replaceAll("").strip();
    }

    private record Signals(boolean price, boolean purchase, boolean taste, boolean warning, boolean soldOut) {}
}
