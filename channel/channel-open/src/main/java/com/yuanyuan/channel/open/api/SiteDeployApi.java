package com.yuanyuan.channel.open.api;

/**
 * 站点重新构建（Cloudflare Pages deploy hook；设计 22-B2B 贸易站 §4.3，b2b-#6）。只被 b2b 模块调用。
 * 钩子地址等同密钥：只来自配置 shop.channel.site-deploy.hooks.*，不进库、日志、异常与返回值。
 */
public interface SiteDeployApi {

    /** 目前唯一支持的站点。 */
    String VOYAGESEEK = "voyageseek";

    /** 这个站点的钩子配好了没有（不发请求）。 */
    boolean configured(String site);

    /** 触发一次构建；不抛异常，不重试（调用方按结果处理）。不要在数据库事务里调用。 */
    DeployTriggerResult trigger(String site);

    /** @param detail ok、unknown-site、not-configured、http-{状态码}、timeout、unreachable、interrupted */
    record DeployTriggerResult(boolean accepted, String detail) {}
}
