package com.yuanyuan.spi.ai;

/** 模型档位（AI 自动化页「组成」：轻任务用小模型加批量接口，重任务用大模型）。档位到模型名的映射在平台 sys_config 与连接参数里。 */
public enum ModelTier {
    /** 轻任务（分类、抽取、初筛）。 */
    LIGHT,
    /** 重任务（分析、撰写、诊断）。 */
    STANDARD
}
