package com.example.hotdeal;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommentReactionsTests {

    @Test
    void ignoresQuestionsHearsayAndHypotheticalPraise() {
        var comments = List.of("맛있나요?", "싼가요", "맛있어 보이네요", "싸면 샀을 텐데요",
                "가격 좋다고 누가 그러던데요", "가성비 비교해 봤어요", "쿠폰이 있으면 저렴하네요");

        assertEquals(new DealEvidence.Reactions(7, 0, 0, 0, 0, 0, false), DealEvidence.reactions(comments));
    }

    @Test
    void recognizesPriceTasteAndCouponCautions() {
        var comments = List.of("안 싸요", "저렴하지 않아요", "맛있지는 않아요", "생각보다 가격이 올랐네요",
                "쿠폰 적용이 안 되네요", "사용가능 기간이 짧네요", "가격 세네..");

        assertEquals(new DealEvidence.Reactions(7, 0, 0, 0, 0, 7, false), DealEvidence.reactions(comments));
    }

    @Test
    void recognizesColloquialPurchasesAndCountsEachSignalOncePerComment() {
        var comments = List.of("난 한박스 삼 운동전에 먹어야지",
                "두박스 걍질러봄. 욕심나는데 딱 두박스만 질렀다...",
                "사봤어요 ㄱㅅ", "존나 싸네", "가격 좋고 맛도 좋아요", "맛있네요",
                "정말 저렴하네요. 싸다 싸다.");

        assertEquals(new DealEvidence.Reactions(7, 7, 3, 3, 2, 0, true), DealEvidence.reactions(comments));
    }

    @Test
    void ignoresQuotedTextAndDeduplicatesDecoratedCopies() {
        var comments = List.of("가격 좋네요", "<b>가격</b>&nbsp; 좋네요!! ㅋㅋㅋ",
                "가격 좋네요♥️", "<blockquote>맛있네요</blockquote>",
                "&gt; 맛있네요\n가격 좋네요", "가격 좋나요?", "  ");

        assertEquals(new DealEvidence.Reactions(2, 1, 1, 0, 0, 0, false), DealEvidence.reactions(comments));
    }

    @Test
    void limitsPriceAndPurchaseSignalsToTheCurrentOffer() {
        var comments = List.of("예전에 저렴했어요", "저번에 3만원에 샀어요", "퍽이나 싸네요",
                "가격 좋긴 한데 고민되네요", "전에 먹어봤는데 맛있어요",
                "저번에 이어 이번엔 바로 구매했어요");

        assertEquals(new DealEvidence.Reactions(6, 2, 0, 1, 1, 0, true), DealEvidence.reactions(comments));
    }

    @Test
    void ignoresNegatedWarningsAndKeywordsInsideUnrelatedNames() {
        var comments = List.of("판매자: (주)드림낚시", "낚시용품 브랜드인듯", "비싸지 않아요",
                "품절 풀렸네요", "품절 아닌 것 같아요", "품절되기 전에 샀어요", "가품 아니에요");

        assertEquals(new DealEvidence.Reactions(7, 0, 0, 0, 0, 0, false), DealEvidence.reactions(comments));
    }

    @Test
    void keepsEvidenceInSeparateSentencesAndDiscountsMixedPraise() {
        var comments = List.of("가격 좋네요. 쿠폰은 어디서 받아요?", "방금 주문했어요! 맛있나요?",
                "맛있네요. 가격은 비싸요.");

        assertEquals(new DealEvidence.Reactions(3, 2, 1, 1, 0, 1, false), DealEvidence.reactions(comments));
    }

    @Test
    void aConfirmedSoldOutReportBlocksRecommendation() {
        var comments = List.of("가격 좋네요", "방금 구매했어요", "맛있네요", "싸다", "품절 떴네요", "품절인가요?");

        assertEquals(new DealEvidence.Reactions(6, 4, 2, 1, 1, 1, false), DealEvidence.reactions(comments));
    }

    @Test
    void discountsReturnedOrdersAndRecognizesRestocks() {
        var comments = List.of("저도 샀다가 반품했어요", "품절됐다가 풀렸네요", "방금 주문했어요", "가격 좋네요",
                "맛있네요");
        assertEquals(new DealEvidence.Reactions(5, 3, 1, 1, 1, 1, true), DealEvidence.reactions(comments));
    }

    @Test
    void boundsTheNumberOfDistinctCommentsAnalyzed() {
        var comments = new ArrayList<>(IntStream.range(0, 40).mapToObj(i -> "배송 문의 " + i).toList());
        comments.add("가격 좋네요");

        assertEquals(new DealEvidence.Reactions(40, 0, 0, 0, 0, 0, false), DealEvidence.reactions(comments));
    }
}
