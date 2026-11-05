package com.yuanyuan.config.api;

import java.util.Map;
import java.util.Optional;

/**
 * 读取扩展定义（各模块，进程内缓存，变更最迟 30 秒生效；本实例修改后立即生效）。设计用 Redis 版本号失效缓存，一期沿用 sys_config 的 30 秒快照，效果一致。
 */
public interface ExtDefinitionQueryApi {

    /** 全部定义（code → 定义）。 */
    Map<String, ExtDefinitionView> all();

    Optional<ExtDefinitionView> find(String code);
}
