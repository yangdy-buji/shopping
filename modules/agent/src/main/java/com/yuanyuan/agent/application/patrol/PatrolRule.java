package com.yuanyuan.agent.application.patrol;

import com.yuanyuan.agent.domain.PatrolFinding;
import java.time.Instant;
import java.util.List;

/**
 * 一条巡检规则（平台 SPI 计划 AI1 第二批步骤 5）：只经各模块的只读接口取数，由代码判定是否异常。规则抛错只跳过这条规则，不影响其他规则。
 * 新规则：实现为 Spring bean、编码全局唯一、在 {@code PatrolRules} 里写清数据来源与阈值（sys_config {@code agent.patrol.*}）。
 */
public interface PatrolRule {

    /** 规则编码（大写下划线）。 */
    String code();

    /** 后台显示名。 */
    String name();

    /** AI 自动化页「主动巡检」的六类之一：TRAFFIC / MARGIN / STOCK / OVERDUE / AFTERSALE / SPEND。 */
    String family();

    List<PatrolFinding> find(Instant now);
}
