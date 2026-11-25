package com.yuanyuan.agent.api;

/**
 * 个人信息检查模式（b2b-#21）。
 *
 * <ul>
 *   <li>{@code STRICT}：默认，全部规则（变量名姓名 / 邮箱 / 电话 / 地址、值里的邮箱 / 电话 / 卡号 / 街道）。
 *   <li>{@code CONVERSATION}：对话文本用，只查邮箱、电话、卡号；不查街道地址（「500 totes to place an order」会被街道规则误拦）与变量名姓名规则。
 *       对话历史按同一模式查。只对 {@code domain.ConversationSkill} 登记的技能与角色开放，其余调用方用它得 {@code AGT_PII_MODE_NOT_ALLOWED}。
 * </ul>
 */
public enum PiiMode {
    STRICT,
    CONVERSATION
}
