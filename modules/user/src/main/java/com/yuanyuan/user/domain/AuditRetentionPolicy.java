package com.yuanyuan.user.domain;

import java.util.List;

/**
 * 审计日志留存分类（隐私与合规“留存期限”，变更 iteration-4 #308 遗留，iteration-5 #547）：一般操作 1 年，资金类 7 年。
 * 只有明确列在 {@link #ONE_YEAR} 的才 1 年；其余（包括没分类的新 action）一律 7 年：少删一条没有代价，多删一条资金审计是事故。
 * 代码里的每个审计 action 都要在两张表之一，AuditRetentionPolicyTest 扫源码守护。
 */
public final class AuditRetentionPolicy {

    /** 与钱无关的配置与运营操作。 */
    private static final List<String> ONE_YEAR = List.of(
            "cms:",
            "notification:",
            "search:",
            "ext:",
            "listing:",
            "merchant:",
            "open:key:",
            "cs:case:",
            "cs:settings:",
            "cs:sidebar:",
            "cs:contact:",
            "cs:guest:",
            "review:",
            "service:",
            "fulfillment:",
            "inventory:safety-stock",
            "inventory:warehouse:",
            "inventory:sourcing",
            "product:attribute:",
            "product:brand",
            "product:category:",
            "product:family:",
            "product:frontend-category:",
            "product:offer:",
            "product:product:",
            "product:submission:",
            "product:warranty:",
            "system:job:",
            "system:",
            // B2B 贸易站步 1：商品展示内容、类目与站点发布（不含价格与资金）
            "b2b:",
            // 在线聊天（B2B 步 3）：接待、转接与设置
            "chat:");

    /** 资金、税务、库存计价、裁决与法定记录。比 ONE_YEAR 先判定（前缀可能重叠）。 */
    private static final List<String> SEVEN_YEARS = List.of(
            "payment:",
            "settlement:",
            "report:",
            "tax:",
            // 中国站电子发票（C3-4c，cn-#39）：重试开票与人工红冲回填是税务记录（发票数据本身按会计档案留存 30 年，数据清单 6003）
            "invoice:",
            // 商家登记的发票与涉税报送导出（iteration-5 #1073）同样是税务记录
            "seller:invoice:",
            "seller:tax-report:",
            "aftersale:",
            "cs:compensation",
            "cs:complaint:",
            "cs:notice:",
            "inventory:opening-balance",
            "inventory:adjustment:",
            "inventory:allocation",
            "product:price:",
            "product:recall:",
            "promotion:",
            "privacy:",
            "risk:",
            "trade:",
            "user:",
            "admin:",
            // 面单购买与作废是承运商支出；核销影响收入确认；系统参数能改退款阈值等资金规则
            "fulfillment:label:",
            "fulfillment:voucher:",
            // 即时配送叫骑手是配送支出（cn-#170）
            "fulfillment:instant:",
            "system:config:",
            // 平台 SPI 计划 R6（变更 platform-spi #277）：启停包会改变支付等能力走哪家实现；业务身份决定选实现、选配置与算账归属
            "spi:",
            "biz-identity:",
            // 平台 SPI 计划 S4（变更 platform-spi #358）：接单录入的是采购实付（成本入账依据），收件信息明文查看与供应商、绑定维护同样按资金类保留
            "supply:",
            // 平台 SPI 计划 G1（变更 platform-spi #700–#719）：素材授权范围与撤销是版权依据；N2 起 AI 动作的批准、撤销与级别调整同属此前缀
            "agent:",
            // 平台 SPI 计划 G2（变更 platform-spi #710–#729）：帖子审核、排期与社媒账号是对外广告内容的审批依据（广告宣称的证明材料）
            "growth:",
            // B2B 贸易站步 2 T7：采购商联系方式明文的查看、导出与匿名化（其余 b2b: 仍 1 年）
            "b2b:contact:");

    private AuditRetentionPolicy() {}

    public enum RetentionClass {
        ONE_YEAR,
        SEVEN_YEARS,
        /** 没有分类：按 7 年，由守护测试拦住。 */
        UNCLASSIFIED
    }

    public static RetentionClass classify(String action) {
        if (action == null) {
            return RetentionClass.UNCLASSIFIED;
        }
        if (SEVEN_YEARS.stream().anyMatch(action::startsWith)) {
            return RetentionClass.SEVEN_YEARS;
        }
        if (ONE_YEAR.stream().anyMatch(action::startsWith)) {
            return RetentionClass.ONE_YEAR;
        }
        return RetentionClass.UNCLASSIFIED;
    }

    public static boolean oneYear(String action) {
        return classify(action) == RetentionClass.ONE_YEAR;
    }
}
