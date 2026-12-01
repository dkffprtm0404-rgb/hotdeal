package com.example.hotdeal;

import java.net.URI;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MerchantStockTests {

    private final JsonMapper mapper = JsonMapper.builder().findAndAddModules().build();

    @Test
    void verifiesLotteOnAliasesAndRejectsAnotherProduct() {
        var address = URI.create("https://www.lotteon.com/product/LO2540804837");
        var offer = """
                <script type="application/ld+json">
                {"@type":"Product","offers":{"@type":"Offer","url":"https://www.lotteon.com/p/product/LO2540804837",
                  "availability":"https://schema.org/OutOfStock"}}
                </script>
                """;
        assertEquals("롯데ON", MerchantStock.storeLabel(address));
        assertEquals("OUT_OF_STOCK", DealEvidence.merchantStock(mapper, address, offer));
        assertEquals("UNKNOWN", DealEvidence.merchantStock(mapper, address, offer.replace("LO2540804837", "LO2540804838")));
        assertEquals("UNKNOWN", DealEvidence.merchantStock(mapper, address, offer.replace("OutOfStock", "PreOrder")));
        assertNull(MerchantStock.productLink("https://www.lotteon.com/product/LO2540804837?sitmNo=5"));
        assertNull(MerchantStock.productLink("https://www.lotteon.com@other.example/product/LO2540804837"));
    }

    @Test
    void checksKurlyOptionsAgainstTheProductNumber() {
        var address = URI.create("https://www.kurly.com/goods/5056512");
        var product = """
                <script id="__NEXT_DATA__" type="application/json">
                {"props":{"pageProps":{"product":{"no":5056512,"isSoldOut":false,"isPurchaseStatus":true,
                   "dealProducts":[{"isSoldOut":false,"isPurchaseStatus":true},{"isSoldOut":true,"isPurchaseStatus":false}]}}}}
                </script>
                """;
        assertEquals("컬리", MerchantStock.storeLabel(address));
        assertEquals("CHECK_OPTIONS", DealEvidence.merchantStock(mapper, address, product));
        assertEquals("IN_STOCK", DealEvidence.merchantStock(mapper, address,
                product.replace("\"isSoldOut\":true,\"isPurchaseStatus\":false", "\"isSoldOut\":false,\"isPurchaseStatus\":true")));
        assertEquals("UNKNOWN", DealEvidence.merchantStock(mapper, address, product.replace("5056512", "5056513")));
    }

    @Test
    void keepsProductLinksScopedToTheCommunityArticle() {
        var fm = URI.create("https://www.fmkorea.com/123");
        var html = """
                <a href="https://www.kurly.com/goods/1">배너</a>
                <table class="hotdeal_table"><tr><td>
                <a href="/out/1" class="hotdeal_url" data-document_srl="123">https://www.lotteon.com/product/LO2540804837</a>
                </td></tr></table>
                """;
        assertEquals(URI.create("https://www.lotteon.com/product/LO2540804837"),
                DealEvidence.article(mapper, "fmkorea", fm, html).merchant());
        assertNull(DealEvidence.article(mapper, "fmkorea", fm, html.replace("123", "234")).merchant());

        var arca = URI.create("https://arca.live/b/hotdeal/10");
        var arcaHtml = """
                <table class="table align-middle article-options"><tr><td class="displayName"><span>링크</span></td>
                <td><span><a href="https://unsafelink.com/https://www.kurly.com/goods/5056512">https://www.kurly.com/goods/5056512</a></span></td>
                </tr></table>
                <a href="https://www.lotteon.com/product/LO1">다른 글</a>
                """;
        assertEquals(URI.create("https://www.kurly.com/goods/5056512"),
                DealEvidence.article(mapper, "arca", arca, arcaHtml).merchant());
    }
}
