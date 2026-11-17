package com.yuanyuan.plugin.template;

import com.yuanyuan.bmf.plugin.BusinessPlugin;

/**
 * bmf 插件管理的加载单位：每个包须有一个 {@link BusinessPlugin} 服务（{@code META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin}），
 * 只提供能力（接入包）时用空的子类即可。包里有业务扩展时，在构造器里 {@code withBusinessExtension(身份, 优先级, 实现类…)}。
 */
public class TemplatePlugin extends BusinessPlugin {

    public TemplatePlugin() {
        setName("template");
    }
}
