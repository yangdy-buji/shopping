package com.yuanyuan.aftersale.api;

import java.time.Instant;
import java.util.List;

/**
 * 写操作的返回：当前状态、节点截止时间与可执行动作（与详情页同一套 AftersaleActionPolicy 判定）。
 */
public record AftersaleView(String aftersaleNo, AftersaleStatus status, Instant nodeDeadlineAt, List<String> actions) {}
