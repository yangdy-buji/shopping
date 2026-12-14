package com.yuanyuan.app.site;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.inventory.api.SourcingSiteApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.PaymentRouteSiteApi;
import com.yuanyuan.search.api.CmsPageApi;
import com.yuanyuan.user.api.AuditApi;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 站点初始化（中国站设计 §5.4 第 3 条，变更 cn-#5、cn-#19、cn-#25）：一次性命令角色 {@code site-init} 在迁移之后、web / worker 启动之前运行，幂等。
 *
 * <ol>
 *   <li>从根往下启用本站点子树（站点身份及以它结尾的身份）
 *   <li>从叶往上停用 {@code 2c} 下其他站点的子树，以及 {@code shop.site-init.disable-roots} 列出的根（中国站为 {@code 2b}）的子树
 *   <li>关闭 {@code shop.site-init.flags-off} 列出的功能开关
 *   <li>按 {@code shop.site-init.sys-config} 写站点参数（键须已由迁移登记）
 *   <li>支付路由对齐站点币种：启用币种含站点币种的 {@code provider_route} 行、停用其余（cn-#29）
 *   <li>选仓规则对齐站点国家：中国站自营商家规则链加按省份就近 NEAREST_PROVINCE（cn-#35）
 *   <li>按 {@code shop.site-init.cms-pages} 发布 CMS 页面（中国站中文政策页与帮助中心，cn-#52；规则见 {@link SiteInitCms}）
 * </ol>
 *
 * 已在目标状态的跳过、不写审计；每一项变更与审计（SYSTEM / 0）同一事务。
 */
public class SiteInitService {

    static final String ACTION_IDENTITY_ENABLE = "biz-identity:enable";
    static final String ACTION_IDENTITY_DISABLE = "biz-identity:disable";
    static final String ACTION_CONFIG = "system:config:update";
    static final String ACTION_ROUTE = "payment:route:update";
    static final String ACTION_SOURCING = "inventory:sourcing-rule:update";
    static final String ACTION_CMS = "cms:page:publish";

    private final BizIdentityApi identities;
    private final ConfigAdminApi config;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final SiteInitProperties props;
    private final PaymentRouteSiteApi routes;
    private final SourcingSiteApi sourcing;
    private final CmsPageApi cms;

    public SiteInitService(
            BizIdentityApi identities,
            ConfigAdminApi config,
            AuditApi audit,
            TransactionTemplate tx,
            SiteInitProperties props,
            PaymentRouteSiteApi routes,
            SourcingSiteApi sourcing,
            CmsPageApi cms) {
        this.identities = identities;
        this.config = config;
        this.audit = audit;
        this.tx = tx;
        this.props = props;
        this.routes = routes;
        this.sourcing = sourcing;
        this.cms = cms;
    }

    /** @return 做了的变更（每行一项），空表示库里已是目标状态 */
    public List<String> run() {
        String site = SiteIdentity.code();
        List<String> done = new ArrayList<>();
        List<BizIdentityView> all = identities.list();
        Plan plan = plan(site, all, props.disableRoots());
        applyIdentities(plan, done);
        turnFlagsOff(done);
        turnInitialFlagsOn(done);
        Map<String, ConfigAdminApi.SysConfigView> existing = new LinkedHashMap<>();
        config.listConfigs().forEach(c -> existing.put(c.key(), c));
        writeSysConfig(existing, done);
        // 初始阈值：只写从未改过的参数（version = 0），运营在后台调过的值保留（变更 iteration-5 #820）
        writeInitialSysConfig(existing, done);
        alignRoutes(done);
        alignSourcing(done);
        publishCmsPages(done);
        return done;
    }

    /** 启用本站点子树（从根往下）、停用其他子树（从叶往上）。 */
    private void applyIdentities(Plan plan, List<String> done) {
        for (BizIdentityView v : plan.enable()) {
            setStatus(v, true);
            done.add("enabled " + v.code());
        }
        for (BizIdentityView v : plan.disable()) {
            setStatus(v, false);
            done.add("disabled " + v.code());
        }
    }

    /** 关闭 {@code shop.site-init.flags-off} 列出且当前开着的功能开关。 */
    private void turnFlagsOff(List<String> done) {
        for (ConfigAdminApi.FeatureFlagView f : config.listFlags()) {
            if (f.enabled() && props.flagsOff().contains(f.key())) {
                tx.executeWithoutResult(s -> {
                    var c = config.updateFlag(
                            new ConfigAdminApi.UpdateFlagCommand(f.key(), false, f.rules(), f.version(), 0));
                    record(
                            ACTION_CONFIG,
                            c.kind(),
                            f.key(),
                            Map.of("old", String.valueOf(c.oldValue()), "new", String.valueOf(c.newValue())));
                });
                done.add("flag off " + f.key());
            }
        }
    }

    /** 打开 {@code shop.site-init.flags-on-initial} 列出、关着且从未改过（version = 0）的功能开关；没登记的键报错。 */
    private void turnInitialFlagsOn(List<String> done) {
        if (props.flagsOnInitial().isEmpty()) {
            return;
        }
        Map<String, ConfigAdminApi.FeatureFlagView> flags = new LinkedHashMap<>();
        config.listFlags().forEach(f -> flags.put(f.key(), f));
        for (String key : props.flagsOnInitial()) {
            ConfigAdminApi.FeatureFlagView f = flags.get(key);
            if (f == null) {
                throw new IllegalStateException(
                        "shop.site-init.flags-on-initial " + key + " is not a registered feature flag");
            }
            if (!initialFlagApplies(f, props.flagsOff())) {
                continue;
            }
            tx.executeWithoutResult(s -> {
                var c = config.updateFlag(new ConfigAdminApi.UpdateFlagCommand(key, true, f.rules(), f.version(), 0));
                record(
                        ACTION_CONFIG,
                        c.kind(),
                        key,
                        Map.of(
                                "old",
                                String.valueOf(c.oldValue()),
                                "new",
                                String.valueOf(c.newValue()),
                                "initial",
                                true));
            });
            done.add("flag on " + key);
        }
    }

    /** 初始打开是否要做：同时列在 flags-off 的以关闭为准，开着的或运营改过（version ≠ 0）的不动。 */
    static boolean initialFlagApplies(ConfigAdminApi.FeatureFlagView f, List<String> forcedOff) {
        return !forcedOff.contains(f.key()) && !f.enabled() && f.version() == 0;
    }

    /** 按 {@code shop.site-init.sys-config} 写站点参数（键须已登记，值相同跳过）。 */
    private void writeSysConfig(Map<String, ConfigAdminApi.SysConfigView> existing, List<String> done) {
        for (Map.Entry<String, String> e : props.sysConfig().entrySet()) {
            ConfigAdminApi.SysConfigView current = existing.get(e.getKey());
            if (current == null) {
                throw new IllegalStateException(
                        "shop.site-init.sys-config." + e.getKey() + " is not a registered sys_config key");
            }
            String value = e.getValue() == null ? "" : e.getValue();
            if (value.equals(current.value())) {
                continue;
            }
            tx.executeWithoutResult(s -> {
                var c = config.updateConfig(
                        new ConfigAdminApi.UpdateConfigCommand(e.getKey(), value, current.version(), 0));
                // 值可能是敏感参数，审计只记键
                record(ACTION_CONFIG, c.kind(), e.getKey(), Map.of("source", "site-init"));
            });
            done.add("config " + e.getKey());
        }
    }

    /** 按 {@code shop.site-init.sys-config-initial} 写初始阈值（只写 version = 0 的参数）。 */
    private void writeInitialSysConfig(Map<String, ConfigAdminApi.SysConfigView> existing, List<String> done) {
        for (Map.Entry<String, String> e : props.sysConfigInitial().entrySet()) {
            ConfigAdminApi.SysConfigView current = existing.get(e.getKey());
            if (current == null) {
                throw new IllegalStateException(
                        "shop.site-init.sys-config-initial." + e.getKey() + " is not a registered sys_config key");
            }
            String value = e.getValue() == null ? "" : e.getValue();
            if (!initialApplies(e.getKey(), value, current, props.sysConfig())) {
                continue;
            }
            tx.executeWithoutResult(s -> {
                var c = config.updateConfig(
                        new ConfigAdminApi.UpdateConfigCommand(e.getKey(), value, current.version(), 0));
                record(ACTION_CONFIG, c.kind(), e.getKey(), Map.of("source", "site-init", "initial", true));
            });
            done.add("config " + e.getKey());
        }
    }

    /**
     * 初始阈值是否要写：同一键已在 {@code sys-config} 强制写过的以强制值为准（上一步已改，快照里的 version 已过时），
     * 运营调过（version ≠ 0）或值相同的不写。
     */
    static boolean initialApplies(
            String key, String value, ConfigAdminApi.SysConfigView current, Map<String, String> forced) {
        return !forced.containsKey(key) && current.version() == 0 && !value.equals(current.value());
    }

    /** 支付路由对齐站点币种（cn-#29）。 */
    private void alignRoutes(List<String> done) {
        tx.executeWithoutResult(st -> {
            for (PaymentRouteSiteApi.RouteChange c : routes.alignToCurrency(SiteContext.currencyCode())) {
                record(
                        ACTION_ROUTE,
                        "PROVIDER_ROUTE",
                        String.valueOf(c.id()),
                        Map.of("provider", c.provider(), "enabled", c.enabled()));
                done.add((c.enabled() ? "route on " : "route off ") + c.id() + " " + c.provider());
            }
        });
    }

    /** 自营商家选仓规则对齐站点国家（cn-#35）。 */
    private void alignSourcing(List<String> done) {
        tx.executeWithoutResult(st -> {
            for (SourcingSiteApi.RuleChange c :
                    sourcing.alignToCountry(SiteContext.country(), MerchantApi.SELF_SELLER_ID)) {
                record(
                        ACTION_SOURCING,
                        "SOURCING_RULE",
                        c.sellerId() + ":" + c.ruleCode(),
                        Map.of("sortOrder", c.sortOrder(), "enabled", c.enabled()));
                done.add("sourcing rule " + c.ruleCode() + " for seller " + c.sellerId());
            }
        });
    }

    /** 按 {@code shop.site-init.cms-pages} 发布 CMS 页面（cn-#52）。 */
    private void publishCmsPages(List<String> done) {
        SiteInitCms step = new SiteInitCms(cms);
        for (SiteInitProperties.CmsPage p : props.cmsPages()) {
            SiteInitCms.Content c = SiteInitCms.load(p);
            tx.executeWithoutResult(st -> step.apply(c, cms.listPages()).ifPresent(d -> {
                record(ACTION_CMS, "CMS_PAGE", c.slug(), Map.of("source", "site-init", "digest", c.digest()));
                done.add(d);
            }));
        }
    }

    private void setStatus(BizIdentityView v, boolean active) {
        tx.executeWithoutResult(s -> {
            var c = identities.setStatus(new BizIdentityApi.SetStatusCommand(v.code(), active, v.version(), 0));
            record(
                    active ? ACTION_IDENTITY_ENABLE : ACTION_IDENTITY_DISABLE,
                    "BIZ_IDENTITY",
                    v.code(),
                    Map.of("oldStatus", c.oldStatus(), "newStatus", c.newStatus(), "version", c.version()));
        });
    }

    private void record(String action, String targetType, String targetId, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                "site-init-" + UUID.randomUUID(),
                "SYSTEM",
                0,
                MerchantApi.SELF_SELLER_ID,
                action,
                targetType,
                targetId,
                detail,
                "site-init",
                null));
    }

    /** 要启用与停用的身份（已在目标状态的不列）；启用从根往下，停用从叶往上。 */
    record Plan(List<BizIdentityView> enable, List<BizIdentityView> disable) {}

    static Plan plan(String site, List<BizIdentityView> all, List<String> disableRoots) {
        Comparator<BizIdentityView> byDepth =
                Comparator.comparingInt((BizIdentityView v) -> depth(v.code())).thenComparing(BizIdentityView::code);
        List<BizIdentityView> enable = all.stream()
                .filter(v -> inTree(v.code(), site) && !v.active())
                .sorted(byDepth)
                .toList();
        String mode = site.substring(site.lastIndexOf('.') + 1);
        List<BizIdentityView> disable = all.stream()
                .filter(BizIdentityView::active)
                .filter(v -> !inTree(v.code(), site))
                .filter(v -> (depth(v.code()) >= 2 && inTree(v.code(), mode))
                        || disableRoots.stream().anyMatch(r -> inTree(v.code(), r)))
                .sorted(byDepth.reversed())
                .toList();
        return new Plan(enable, disable);
    }

    static boolean inTree(String code, String root) {
        return code.equals(root) || code.endsWith("." + root);
    }

    static int depth(String code) {
        return code.split("\\.").length;
    }
}
