package com.yuanyuan.app.site;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 站点初始化命令的参数（{@code shop.site-init.*}，中国站 profile {@code cn} 设置；变更 cn-#25）。
 *
 * @param disableRoots 整棵停用的根身份（中国站 {@code [2b]}：B2B 贸易站只在美国站）
 * @param flagsOff 要关闭的功能开关
 * @param sysConfig 要写入的站点参数（键须已由迁移登记），如 {@code site.icp-no}
 * @param exit 完成后退出进程（命令角色）；测试里设 false 在同一上下文里断言
 */
@ConfigurationProperties("shop.site-init")
public record SiteInitProperties(
        List<String> disableRoots, List<String> flagsOff, Map<String, String> sysConfig, Boolean exit) {

    public SiteInitProperties {
        disableRoots = disableRoots == null ? List.of() : List.copyOf(disableRoots);
        flagsOff = flagsOff == null ? List.of() : List.copyOf(flagsOff);
        sysConfig = sysConfig == null ? Map.of() : Map.copyOf(sysConfig);
        exit = exit == null ? Boolean.TRUE : exit;
    }
}
