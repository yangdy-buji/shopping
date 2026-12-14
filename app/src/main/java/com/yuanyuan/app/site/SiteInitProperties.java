package com.yuanyuan.app.site;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 站点初始化命令的参数（{@code shop.site-init.*}，中国站 profile {@code cn} 设置；变更 cn-#25）。
 *
 * @param disableRoots 整棵停用的根身份（中国站 {@code [2b]}：B2B 贸易站只在美国站）
 * @param flagsOff 要关闭的功能开关
 * @param flagsOnInitial 站点上线要打开的功能开关（如中国站支付宝、微信支付日对账，全局 review 2026-12-13 M2）：只在开关从未被改过
 *     （version = 0）且关着时打开，之后运营在后台关掉的不会被 site-init 再打开（同 {@code sysConfigInitial}）
 * @param sysConfig 要写入的站点参数（键须已由迁移登记），如 {@code site.icp-no}
 * @param sysConfigInitial 站点的初始阈值（键须已登记）：只在参数从未被改过（version = 0）时写入，之后运营在后台调整的值不会被
 *     site-init 覆盖（变更 iteration-5 #820）。与 {@code sysConfig}（每次运行都写回）区分
 * @param exit 完成后退出进程（命令角色）；测试里设 false 在同一上下文里断言
 * @param cmsPages 要发布到 CMS 的页面（中国站中文政策页与帮助中心，C5-2c，cn-#52），见 {@link SiteInitCms}
 */
@ConfigurationProperties("shop.site-init")
public record SiteInitProperties(
        List<String> disableRoots,
        List<String> flagsOff,
        List<String> flagsOnInitial,
        Map<String, String> sysConfig,
        Map<String, String> sysConfigInitial,
        Boolean exit,
        List<CmsPage> cmsPages) {

    public SiteInitProperties {
        disableRoots = disableRoots == null ? List.of() : List.copyOf(disableRoots);
        flagsOff = flagsOff == null ? List.of() : List.copyOf(flagsOff);
        flagsOnInitial = flagsOnInitial == null ? List.of() : List.copyOf(flagsOnInitial);
        sysConfig = sysConfig == null ? Map.of() : Map.copyOf(sysConfig);
        sysConfigInitial = sysConfigInitial == null ? Map.of() : Map.copyOf(sysConfigInitial);
        exit = exit == null ? Boolean.TRUE : exit;
        cmsPages = cmsPages == null ? List.of() : List.copyOf(cmsPages);
    }

    /**
     * @param type POLICY 或 HELP
     * @param category 分组；空则不改
     * @param sortOrder 排序；空则不改
     * @param file 正文的 classpath 路径（政策页是受限 HTML 模板，帮助页是 Markdown）
     */
    public record CmsPage(String slug, String type, String title, String category, Integer sortOrder, String file) {}
}
