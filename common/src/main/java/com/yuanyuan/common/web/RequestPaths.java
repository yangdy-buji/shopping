package com.yuanyuan.common.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

/**
 * 按“处理器匹配时看到的路径”判断接口区域（/api/admin、/api/buyer 等）。
 *
 * <p>{@code getRequestURI()} 是未解码、含分号路径参数的原始串；Spring MVC 匹配处理器时会解码并忽略分号参数，
 * 所以 {@code /api;x/admin/v1/…}、{@code /api/%61dmin/v1/…} 仍会路由到 /api/admin 的控制器。鉴权、CSRF 等安全判断若用原始串做前缀比较，
 * 就能被这些写法绕过。这里统一解码、去掉分号参数、合并重复斜杠，并去掉 context path。
 */
public final class RequestPaths {

    private RequestPaths() {}

    /** 规范化后的应用内路径（解码、去分号参数、合并 //）。 */
    public static String of(HttpServletRequest request) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    }
}
