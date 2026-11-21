/**
 * 引流（平台 SPI 计划 G2 起）。设计分页：19-引流与流量分析「AI 内容生成、人工编辑与审核」「发布 SPI 与排期发布」「来源归因 → 链接规范、短链」
 * 「模块与数据表」；20-子系统联通性评审 A6、A8。
 * G2：社媒账号、活动、帖子创意与各平台变体（AI 只经 agent :: api）、模板出图（买家站 next/og）、自动检查（红线与素材授权经 agent :: api，
 * 价格与库存经 product、inventory 的 api）、审核与排期；每个变体一个短链（analytics :: api）。发布队列 grw_publish_task 只能由审核通过写入。
 * G4：商品下架 / 无货暂停排期帖（订阅 product、inventory 的事件）、link-in-bio（买家站 /bio）、帖子效果报表（analytics 渠道日汇总 + 平台指标）、
 * 渠道券码（promotion :: api 的发码能力，promotion 不改）。
 */
@org.springframework.modulith.ApplicationModule(
        id = "growth",
        displayName = "引流",
        allowedDependencies = {
            "config :: api",
            "analytics :: api",
            "agent :: api",
            "product :: api",
            "inventory :: api",
            "promotion :: api"
        })
package com.yuanyuan.growth;
