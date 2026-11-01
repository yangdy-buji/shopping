package com.yuanyuan.common.testing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 测试数据构造的公共基础（工程与交付规范 §6）。各领域模块的场景构造器（商品、库存、用户、订单）
 * 建在本类之上，放在各模块的 test 目录，例如 {@code ProductFixtures.offer().price("19.99").build()}。
 *
 * <p>约定：
 * <ul>
 *   <li>id 与单号单调递增、互不重复，同一测试内可预测；不同测试类之间不要依赖具体数值</li>
 *   <li>邮箱用保留域名 example.test，电话用 555-01xx 虚构号段，永远不会触达真人</li>
 *   <li>金额、数量只用字符串构造，避免 double</li>
 * </ul>
 */
public final class TestData {

    private static final AtomicLong SEQ = new AtomicLong(1_000_000);
    private static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");

    /** 自营卖家（总纲：一期 seller_id = 1）。 */
    public static final long SELF_SELLER_ID = 1L;

    private TestData() {}

    public static long nextId() {
        return SEQ.incrementAndGet();
    }

    /** 与生产 IdGenerator 同接口的顺序发号器，供不启动 Spring 的单元测试使用。 */
    public static IdGenerator sequentialIds() {
        return TestData::nextId;
    }

    /** 单号：前缀 + yyMMdd + 4 位序号，形如 P2611090001（总纲 §11 对外单号）。 */
    public static String bizNo(String prefix, LocalDate day) {
        return prefix + day.format(YYMMDD) + String.format("%04d", SEQ.incrementAndGet() % 10_000);
    }

    public static String bizNo(String prefix) {
        return bizNo(prefix, LocalDate.of(2026, 11, 9));
    }

    public static Money usd(String amount) {
        return Money.usd(amount);
    }

    public static Quantity qty(String value) {
        return Quantity.of(value);
    }

    /** 不会投递的测试邮箱（RFC 2606 保留域名）。 */
    public static String email() {
        return "buyer" + SEQ.incrementAndGet() + "@example.test";
    }

    /** 美国虚构号码段 555-0100 至 555-0199。 */
    public static String usPhone() {
        return "+1415555" + String.format("%04d", 100 + SEQ.incrementAndGet() % 100);
    }
}
