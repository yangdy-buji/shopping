package com.yuanyuan.agent.api;

/**
 * 风险四问（AI 自动化页「每个动作的起始级别怎么定」）：任何一项为高，起始级别不超过 L1、不自动升级（升级须由人在后台显式操作）。
 *
 * @param irreversible 做了就收不回（退款、付款、发出去的邮件）
 * @param money 单次金额超过上限或不封顶
 * @param buyerVisible 买家看得到（价格、标题、帖子、客服回复）
 * @param legal 有法律或平台规则风险
 */
public record RiskProfile(boolean irreversible, boolean money, boolean buyerVisible, boolean legal) {

    public boolean anyHigh() {
        return irreversible || money || buyerVisible || legal;
    }
}
