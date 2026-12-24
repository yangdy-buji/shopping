package com.yuanyuan.plugin.messagingses;

import com.yuanyuan.bmf.plugin.BusinessPlugin;

/** bmf 插件管理的加载单位（只提供能力，没有业务扩展）。 */
public class SesMessagingPlugin extends BusinessPlugin {

    public SesMessagingPlugin() {
        setName("messaging-ses");
    }
}
