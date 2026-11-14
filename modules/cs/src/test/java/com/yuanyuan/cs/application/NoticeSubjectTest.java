package com.yuanyuan.cs.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 举报与侵权通知工单主题的商品数（变更 iteration-5 #770）。 */
class NoticeSubjectTest {

    @Test
    void anOfferAndItsLinkCountAsOneListing() {
        assertThat(NoticeService.subject("TRADEMARK", 1, 1)).isEqualTo("Trademark notice (1 listing)");
    }

    @Test
    void countsTheLargerOfOffersAndLinks() {
        assertThat(NoticeService.subject("COPYRIGHT", 2, 1)).isEqualTo("Copyright notice (2 listings)");
        assertThat(NoticeService.subject("COUNTERFEIT", 0, 3)).isEqualTo("Report: counterfeit item (3 listings)");
    }
}
