package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 后台按订单号筛选：父单号、子单号同一个入口，按前缀判断（变更 iteration-5 #1075）。 */
class AdminOrderNoFilterTest {

    @ParameterizedTest
    @CsvSource({
        // 完整单号：现行 13 位、旧 22 位、大小写与空格
        "S261230137314, order_no =, S261230137314",
        "P261230137314, parent_order_no =, P261230137314",
        "S199887766554433221100, order_no =, S199887766554433221100",
        "' p261230137314 ', parent_order_no =, P261230137314",
        // 不完整：按开头
        "S261230, order_no LIKE, S261230%",
        "P2612, parent_order_no LIKE, P2612%",
        // 不足 4 位数字不放宽
        "S26, order_no =, S26",
    })
    void prefixPicksOneColumn(String keyword, String condition, String value) {
        QueryWrapper<TradeOrderRow> q = filter(keyword);
        assertThat(q.getSqlSegment()).startsWith("(" + condition).doesNotContain(" OR ");
        assertThat(q.getParamNameValuePairs().values()).containsOnly(value);
    }

    @ParameterizedTest
    @CsvSource({"7314, LIKE, %7314", "261230137314, LIKE, %261230137314", "731, =, 731"})
    void digitsMatchEitherNumber(String keyword, String operator, String value) {
        QueryWrapper<TradeOrderRow> q = filter(keyword);
        assertThat(q.getSqlSegment()).contains("order_no " + operator, " OR ", "parent_order_no " + operator);
        assertThat(q.getParamNameValuePairs().values()).containsOnly(value);
    }

    @Test
    void blankMeansNoFilter() {
        assertThat(filter(null).getSqlSegment()).isEmpty();
        assertThat(filter("  ").getSqlSegment()).isEmpty();
    }

    private static QueryWrapper<TradeOrderRow> filter(String keyword) {
        QueryWrapper<TradeOrderRow> q = new QueryWrapper<>();
        AdminOrderServices.orderNo(q, keyword);
        return q;
    }
}
