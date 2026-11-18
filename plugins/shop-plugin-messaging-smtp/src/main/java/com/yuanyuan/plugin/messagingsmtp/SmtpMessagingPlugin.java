package com.yuanyuan.plugin.messagingsmtp;

import com.yuanyuan.bmf.plugin.BusinessPlugin;

/** bmf 插件管理的加载单位（只提供能力，没有业务扩展）。 */
public class SmtpMessagingPlugin extends BusinessPlugin {

    public SmtpMessagingPlugin() {
        setName("messaging-smtp");
    }
}
