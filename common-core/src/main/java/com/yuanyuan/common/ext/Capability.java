package com.yuanyuan.common.ext;

import java.util.Map;

/**
 * 标签可影响的能力（专题“模型扩展与打标”§6）。位号与 ext_capability_bit、offer.cap_flags 一致，一经分配不复用；置位表示被拒绝。
 */
public enum Capability {
    SEARCHABLE(0),
    CARTABLE(1),
    BUYABLE(2),
    SHOW_PRICE(3);

    private final int bit;

    Capability(int bit) {
        this.bit = bit;
    }

    public long mask() {
        return 1L << bit;
    }

    /** cap_flags 位图 → 被拒绝的能力。 */
    public static java.util.Set<Capability> deniedBy(long flags) {
        java.util.Set<Capability> out = java.util.EnumSet.noneOf(Capability.class);
        for (Capability c : values()) {
            if ((flags & c.mask()) != 0) {
                out.add(c);
            }
        }
        return out;
    }

    /** 定义的 capabilities（如 {"SEARCHABLE": false}）转位图：值为 false 的能力被拒绝，未知能力忽略。 */
    public static long denyMask(Map<String, Boolean> capabilities) {
        long out = 0;
        if (capabilities == null) {
            return out;
        }
        for (Capability c : values()) {
            if (Boolean.FALSE.equals(capabilities.get(c.name()))) {
                out |= c.mask();
            }
        }
        return out;
    }
}
