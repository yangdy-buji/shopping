package com.yuanyuan.b2b.domain;

import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityStatus;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 商机状态迁移与可用动作的唯一判定（展示与执行共用；设计 22-B2B 贸易站 §5.3）。
 *
 * <ul>
 *   <li>{@code NEW → FOLLOWING → QUOTED → SAMPLING → NEGOTIATING → WON}：只能前进，可跳级
 *   <li>任一未关闭 → {@code LOST | INVALID}，原因必填
 *   <li>关闭后（WON / LOST / INVALID）主管可重开，只到 {@code FOLLOWING}
 *   <li>已被合并的（merged_into 非空）没有任何动作
 * </ul>
 */
public final class OpportunityActionPolicy {

    private OpportunityActionPolicy() {}

    /** 能不能从 from 迁到 to。同一状态不算迁移。 */
    public static boolean canMove(OpportunityStatus from, OpportunityStatus to, boolean lead) {
        if (from == null || to == null || from == to) {
            return false;
        }
        if (from.closed()) {
            return lead && to == OpportunityStatus.FOLLOWING;
        }
        if (to == OpportunityStatus.LOST || to == OpportunityStatus.INVALID) {
            return true;
        }
        return to.ordinal() > from.ordinal();
    }

    /** 这次迁移要不要填原因。 */
    public static boolean reasonRequired(OpportunityStatus to) {
        return to == OpportunityStatus.LOST || to == OpportunityStatus.INVALID;
    }

    /** 当前可以迁到的状态（按漏斗顺序）。 */
    public static List<OpportunityStatus> targets(OpportunityStatus from, boolean lead) {
        List<OpportunityStatus> out = new ArrayList<>();
        for (OpportunityStatus to : OpportunityStatus.values()) {
            if (canMove(from, to, lead)) {
                out.add(to);
            }
        }
        return List.copyOf(out);
    }

    /** 发送报价之后的状态：在 QUOTED 之前的置 QUOTED，其余不变。已关闭的不能发报价（见 {@link #actions}）。 */
    public static OpportunityStatus afterQuoteSent(OpportunityStatus current) {
        return canMove(current, OpportunityStatus.QUOTED, false) ? OpportunityStatus.QUOTED : current;
    }

    public static Set<OpportunityAction> actions(OpportunityStatus status, boolean lead) {
        return actions(status, lead, false);
    }

    /** @param merged 已被合并到另一条 */
    public static Set<OpportunityAction> actions(OpportunityStatus status, boolean lead, boolean merged) {
        EnumSet<OpportunityAction> out = EnumSet.noneOf(OpportunityAction.class);
        if (merged) {
            return out;
        }
        out.add(OpportunityAction.NOTE);
        if (status.closed()) {
            if (lead) {
                out.add(OpportunityAction.REOPEN);
            }
            return out;
        }
        out.add(OpportunityAction.ADVANCE);
        out.add(OpportunityAction.LOSE);
        out.add(OpportunityAction.INVALIDATE);
        out.add(OpportunityAction.SCHEDULE_FOLLOW_UP);
        out.add(OpportunityAction.TRANSFER);
        out.add(OpportunityAction.QUOTE);
        if (lead) {
            out.add(OpportunityAction.MERGE);
        }
        return out;
    }

    /** 查看人与商机的归属关系。 */
    public enum Ownership {
        MINE,
        UNASSIGNED,
        OTHERS
    }

    /** @param ownerId 负责人，未分派为 null */
    public static Ownership ownership(Long ownerId, long staffId) {
        if (ownerId == null) {
            return Ownership.UNASSIGNED;
        }
        return ownerId == staffId ? Ownership.MINE : Ownership.OTHERS;
    }

    /** 员工可见范围：主管看全部；业务员看自己负责的与未分派的。列表的 SQL 条件与它一致。 */
    public static boolean visible(Ownership ownership, boolean lead) {
        return lead || ownership != Ownership.OTHERS;
    }

    /**
     * 后台详情与执行用的判定：在 {@link #actions(OpportunityStatus, boolean, boolean)} 之上再看归属。未分派的未关闭商机可领取；
     * 业务员对未分派的先领取，领取前不能做别的；看不到的没有任何动作。
     */
    public static Set<OpportunityAction> actions(
            OpportunityStatus status, boolean lead, boolean merged, Ownership ownership) {
        if (merged || !visible(ownership, lead)) {
            return EnumSet.noneOf(OpportunityAction.class);
        }
        Set<OpportunityAction> out = lead || ownership == Ownership.MINE
                ? actions(status, lead, false)
                : EnumSet.noneOf(OpportunityAction.class);
        if (ownership == Ownership.UNASSIGNED && !status.closed()) {
            out.add(OpportunityAction.CLAIM);
        }
        return out;
    }

    /** 迁移对应的动作（执行时按它查 {@link #actions}）。 */
    public static OpportunityAction actionOf(OpportunityStatus from, OpportunityStatus to) {
        if (from.closed()) {
            return OpportunityAction.REOPEN;
        }
        return switch (to) {
            case LOST -> OpportunityAction.LOSE;
            case INVALID -> OpportunityAction.INVALIDATE;
            default -> OpportunityAction.ADVANCE;
        };
    }

    /** 能不能被并到另一条：没被合并过、也不是成交的（成交记录不能变成“重复”）。 */
    public static boolean canBeMergedAway(OpportunityStatus status, boolean merged) {
        return !merged && status != OpportunityStatus.WON;
    }
}
