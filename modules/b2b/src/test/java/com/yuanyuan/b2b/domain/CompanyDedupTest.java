package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CompanyDedupTest {

    @ParameterizedTest
    @ValueSource(
            strings = {"Acme Gifts Inc.", "ACME  GIFTS, INC", "acme-gifts", "Ａcme Gifts, L.L.C.", "Acme Gifts Co., Ltd."
            })
    void spellingVariantsOfTheSameCompanyShareAKey(String name) {
        assertThat(CompanyDedup.key(name, "jane@acme-gifts.com"))
                .isEqualTo(CompanyDedup.key("Acme Gifts", "BOB@ACME-GIFTS.COM"))
                .isPresent();
    }

    @Test
    void differentNamesOrDomainsAreDifferentCompanies() {
        assertThat(CompanyDedup.key("Acme Gifts", "a@acme.com"))
                .isNotEqualTo(CompanyDedup.key("Acme Toys", "a@acme.com"));
        assertThat(CompanyDedup.key("Acme Gifts", "a@acme.com"))
                .isNotEqualTo(CompanyDedup.key("Acme Gifts", "a@acme.de"));
    }

    @Test
    void chineseSuffixesAreIgnored() {
        assertThat(CompanyDedup.normalize("义乌某某礼品有限公司")).isEqualTo(CompanyDedup.normalize("义乌某某礼品"));
    }

    @Test
    void companyNameThatIsOnlyASuffixStaysAName() {
        assertThat(CompanyDedup.normalize("Company")).isEqualTo("company");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a@gmail.com",
                "a@QQ.com",
                "a@yahoo.co.uk",
                "a@hotmail.fr",
                "a@163.com",
                "a@proton.me",
                "a@outlook.jp",
                "a@wp.pl",
                "a@bigpond.com",
                "a@comcast.net",
                "a@vip.sina.com"
            })
    void freeMailNeverDeduplicates(String email) {
        assertThat(CompanyDedup.key("Acme Gifts", email)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a@yahoo.acme.com", "a@gmail.acme.com", "a@livestock.com", "a@outlook-travel.com"})
    void companyDomainsThatLookLikeFreeMailStillCount(String email) {
        assertThat(CompanyDedup.key("Acme Gifts", email)).isPresent();
    }

    @Test
    void namesWithoutLettersOrDigitsNeverDeduplicate() {
        assertThat(CompanyDedup.key("---", "a@acme.com")).isEmpty();
        assertThat(CompanyDedup.key(null, "a@acme.com")).isEmpty();
        assertThat(CompanyDedup.key("Acme", "not-an-email")).isEmpty();
    }
}
