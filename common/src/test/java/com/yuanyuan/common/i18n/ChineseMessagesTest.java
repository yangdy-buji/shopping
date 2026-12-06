package com.yuanyuan.common.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 中文文案只给管理后台用（错误提示，变更 iteration-5 #770；商品上架原因 SHELF_BLOCKER.* 与产品保存提示 PRODUCT_ISSUE.*，#779）：只含大写前缀的 key，每个 key 在英文基础文件里存在，
 * 占位符与英文一致；买家侧的价格提示、购物车等 key 不翻译（一期买家站只有英文）。
 * 中国站（cn-#43）另放买家站地址字段错误 {@code user.address.cn.*}（按请求语言返回，见 BuyerService）。
 * 中国站买家侧提示（C4-2e，cn-#48）：价格与购物车提示、优惠码提示、地址校验与 Bean Validation 缺省文案（中国站 profile 的
 * shop.i18n.supported-locales 为 zh-CN，买家接口按中文取；美国站买家仍只有英文）。
 */
class ChineseMessagesTest {

    private static final Pattern ERROR_KEY = Pattern.compile("^[A-Z][A-Z0-9_]+(\\..+)?$");
    private static final Pattern CHINA_SITE_KEY = Pattern.compile("^user\\.address\\.cn\\.[A-Za-z0-9]+$");
    private static final Pattern CHINA_BUYER_KEY = Pattern.compile(
            "^(price\\.warning|price\\.change|cart\\.adjustment|promo\\.code|promo\\.nudge|user\\.address|checkout\\.group)\\.[A-Za-z0-9_.]+$"
                    + "|^jakarta\\.validation\\.constraints\\.[A-Za-z]+\\.message$");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d+[^}]*}");

    private static Properties load(String name) throws IOException {
        Properties p = new Properties();
        try (var in = ChineseMessagesTest.class.getClassLoader().getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }

    private static java.util.List<String> placeholders(String text) {
        Matcher m = PLACEHOLDER.matcher(text);
        java.util.List<String> out = new java.util.ArrayList<>();
        while (m.find()) {
            out.add(m.group());
        }
        java.util.Collections.sort(out);
        return out;
    }

    @Test
    void chineseFileHasOnlyErrorKeysThatExistInEnglishWithTheSamePlaceholders() throws IOException {
        Properties en = load("i18n/messages.properties");
        Properties zh = load("i18n/messages_zh_CN.properties");
        assertThat(zh).isNotEmpty();
        for (String key : zh.stringPropertyNames()) {
            assertThat(ERROR_KEY.matcher(key).matches()
                            || CHINA_SITE_KEY.matcher(key).matches()
                            || CHINA_BUYER_KEY.matcher(key).matches())
                    .as("只翻译错误码与中国站买家提示：" + key)
                    .isTrue();
            assertThat(en.getProperty(key)).as("英文基础文件缺 " + key).isNotNull();
            assertThat(placeholders(zh.getProperty(key))).as("占位符 " + key).isEqualTo(placeholders(en.getProperty(key)));
        }
    }
}
