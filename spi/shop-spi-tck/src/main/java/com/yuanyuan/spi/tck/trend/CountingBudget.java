package com.yuanyuan.spi.tck.trend;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallBudget;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** 计数型预算替身：记下每次申请（操作、单位），可切换为拒绝（模拟额度用完）。 */
public final class CountingBudget implements CallBudget {

    /** 一次申请。 */
    public record Acquire(String operation, long units) {}

    private final List<Acquire> acquires = new CopyOnWriteArrayList<>();
    private final AtomicBoolean refuse = new AtomicBoolean();

    public static CountingBudget allowing() {
        return new CountingBudget();
    }

    public static CountingBudget refusing() {
        CountingBudget b = new CountingBudget();
        b.refuse.set(true);
        return b;
    }

    @Override
    public boolean tryAcquire(String operation, long units) {
        if (units < 0) {
            throw new IllegalArgumentException("units must not be negative");
        }
        acquires.add(new Acquire(operation, units));
        return !refuse.get();
    }

    @Override
    public void recordCost(String operation, Money cost) {
        // TCK 不计费
    }

    public List<Acquire> acquires() {
        return List.copyOf(acquires);
    }
}
