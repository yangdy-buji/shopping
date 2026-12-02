package com.yuanyuan.app.site;

import com.yuanyuan.bmf.config.BizConfigSnapshot;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import java.util.ArrayList;
import java.util.List;

/**
 * 启动时整身份校验（中国站设计 §5.3 第 2 条，变更 cn-#5、cn-#19）：本部署的站点身份已登记且启用；站点子树下每个启用的、能下单的身份
 * （站点身份之下的商家与形态身份，如 {@code self.<站点>}、{@code dropship.self.<站点>}）在支付、物流、税三项能力上都绑定了提供方，且每个
 * 提供方的连接能解析（身份上的 {@code settings.<code>.connection}，否则该提供方的默认连接或隐式沙箱连接）。
 *
 * <p>只校验配置（cn-#19）：包是否加载、外部服务是否可达属于运行时就绪，不在这里拦（接入包不是启动必需）。不看 2b 等其他根：
 * 一个部署只服务一个站点（设计 §4），B2B 身份由各自模块负责。
 */
public final class SiteIdentityCheck {

    /** 能下单的身份必须绑定的能力。 */
    static final List<String> REQUIRED_CAPABILITIES = List.of("payment", "logistics", "tax");

    /** 注册表里的一行。 */
    public record Identity(String code, boolean active) {}

    private SiteIdentityCheck() {}

    /**
     * @param configured 配置项 {@code shop.biz.site-identity} 的原值（未配置为 {@code null}）
     * @param site 进程里的站点身份（{@code SiteIdentity.code()}）
     * @return 所有问题，空表示通过
     */
    public static List<String> violations(
            String configured,
            String site,
            List<Identity> registered,
            BizConfigSnapshot config,
            SpiConnections connections) {
        List<String> violations = new ArrayList<>();
        if (configured == null || configured.isBlank()) {
            violations.add("shop.biz.site-identity is not configured (each deployment must declare its site)");
        }
        Identity siteRow = registered.stream()
                .filter(i -> i.code().equals(site))
                .findFirst()
                .orElse(null);
        if (siteRow == null) {
            violations.add("site identity " + site + " is not registered in biz_identity");
            return violations;
        }
        if (!siteRow.active()) {
            violations.add("site identity " + site + " is disabled");
            return violations;
        }
        for (Identity identity : registered) {
            if (!identity.active() || !identity.code().endsWith("." + site)) {
                continue;
            }
            String code = identity.code();
            var effective = config.config(code);
            for (String capability : REQUIRED_CAPABILITIES) {
                List<String> providers = effective.getStringList("capabilities", capability, "providers");
                if (providers.isEmpty()) {
                    violations.add(code + ": capabilities." + capability + ".providers is empty");
                    continue;
                }
                for (String provider : providers) {
                    Object conn = effective
                            .getMap("capabilities", capability, "settings", provider)
                            .get("connection");
                    String identityConnection = conn instanceof String s && !s.isBlank() ? s : null;
                    try {
                        connections.resolve(capability, provider, null, identityConnection);
                    } catch (SpiException e) {
                        violations.add(code + ": " + capability + "." + provider + " -> " + e.getMessage());
                    }
                }
            }
        }
        return violations;
    }

    /** 给错误信息用。 */
    static String describe(String site, List<String> violations) {
        StringBuilder sb = new StringBuilder("site identity check failed for ")
                .append(site)
                .append(" (design 23 §5.3, cn-#5):");
        violations.forEach(v -> sb.append("\n  - ").append(v));
        return sb.toString();
    }
}
