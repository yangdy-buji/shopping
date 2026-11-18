package com.yuanyuan.plugin.taxstripe;

import com.yuanyuan.bmf.plugin.BusinessPlugin;

/** bmf 插件管理的加载单位（只提供能力，没有业务扩展）。 */
public class StripeTaxPlugin extends BusinessPlugin {

    public StripeTaxPlugin() {
        setName("tax-stripe");
    }
}
