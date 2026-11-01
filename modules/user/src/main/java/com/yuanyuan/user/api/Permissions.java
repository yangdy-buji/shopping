package com.yuanyuan.user.api;

import java.util.List;

/**
 * 权限点目录（随代码发布，启动时同步到 permission 表）。管理后台菜单（admin-web menu.tsx）与接口注解
 * {@code @RequirePermission} 引用这里的 code；新增页面须先在此登记。
 */
public final class Permissions {

    public static final String PRODUCT_CATEGORY = "product:category";
    public static final String PRODUCT_OFFER = "product:offer";
    public static final String PRODUCT_PRICE = "product:price";
    public static final String PRODUCT_REVIEW = "product:review";
    public static final String INVENTORY_ADJUST = "inventory:adjust";
    public static final String LISTING_SUBMISSION = "listing:submission";
    public static final String CMS_HOME = "cms:home";
    public static final String TRADE_ORDER_READ = "trade:order:read";
    public static final String AFTERSALE_HANDLE = "aftersale:handle";
    public static final String CS_CASE = "cs:case";
    public static final String FULFILLMENT_SHIP = "fulfillment:ship";
    public static final String USER_READ = "user:read";
    public static final String SETTLEMENT_READ = "settlement:read";
    public static final String PRIVACY_HANDLE = "privacy:handle";
    public static final String SYSTEM_ACCOUNT = "system:account";
    public static final String SYSTEM_ROLE = "system:role";
    public static final String SYSTEM_AUDIT = "system:audit";
    public static final String SYSTEM_CONFIG = "system:config";
    /** 发品协议 API Key 的签发、轮换与吊销（设计“用户、商家与权限 / open-auth”：open:manage）。 */
    public static final String OPEN_MANAGE = "open:manage";
    /** 仓库管理与选仓规则（管理后台 #6、#7；迭代 2 切片 1 新增，变更 #48）。 */
    public static final String INVENTORY_WAREHOUSE = "inventory:warehouse";
    /** 物流与发货设置（管理后台 #8：运费模板等；迭代 2 切片 1 新增，变更 #48）。 */
    public static final String FULFILLMENT_SETTING = "fulfillment:setting";
    /** 用户与风控：六类黑名单、频率阈值、判定记录（设计未给权限点 code，iteration-2 #73）。 */
    public static final String RISK_MANAGE = "risk:manage";

    public record Definition(String code, String name, boolean sensitive) {}

    public static final List<Definition> ALL = List.of(
            new Definition(PRODUCT_CATEGORY, "类目与属性", false),
            new Definition(PRODUCT_OFFER, "商品管理", false),
            new Definition(PRODUCT_PRICE, "价格管理", false),
            new Definition(PRODUCT_REVIEW, "商品审核", false),
            new Definition(INVENTORY_ADJUST, "库存调整", false),
            new Definition(LISTING_SUBMISSION, "发品提交记录", false),
            new Definition(CMS_HOME, "首页配置", false),
            new Definition(TRADE_ORDER_READ, "订单查看", false),
            new Definition(AFTERSALE_HANDLE, "售后处理", false),
            new Definition(CS_CASE, "客服工单", false),
            new Definition(FULFILLMENT_SHIP, "发货", false),
            new Definition(USER_READ, "用户查询", true),
            new Definition(SETTLEMENT_READ, "资金查看", true),
            new Definition(PRIVACY_HANDLE, "隐私请求处理", true),
            new Definition(SYSTEM_ACCOUNT, "员工账号", true),
            new Definition(SYSTEM_ROLE, "角色与权限", true),
            new Definition(SYSTEM_AUDIT, "审计日志", true),
            new Definition(SYSTEM_CONFIG, "参数与功能开关", true),
            new Definition(OPEN_MANAGE, "发品协议 API Key", true),
            new Definition(INVENTORY_WAREHOUSE, "仓库与选仓规则", false),
            new Definition(FULFILLMENT_SETTING, "物流与发货设置", false),
            new Definition(RISK_MANAGE, "风控名单与阈值", true));

    private Permissions() {}
}
