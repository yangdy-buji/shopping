package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.CoverageQuery;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.CoverageView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.HoldSlotCommand;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.ListSlotsQuery;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.ServiceNeed;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotHoldStatusView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotHoldView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.ProviderLicenseMapper;
import com.yuanyuan.fulfillment.infrastructure.ProviderLicenseRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceAreaMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceAreaRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.SlotHoldMapper;
import com.yuanyuan.fulfillment.infrastructure.SlotHoldRow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 服务区域、产能与时段占用（履约“时段与产能”）。占用用条件更新 held + booked &lt; capacity，事务由调用方提供（本类不开事务、不被代理；下单时与落单同事务，回滚即撤销；
 * 一期单体不需要设计中的 tombstone，变更 iteration-5 #125）。
 */
@Component
class ServiceSlots {

    static final String SLOT_OPEN = "OPEN";
    static final String HELD = "HELD";
    static final String BOOKED = "BOOKED";
    static final String RELEASED = "RELEASED";
    static final String EXPIRED = "EXPIRED";
    static final String ACTIVE = "ACTIVE";
    static final String VALID = "VALID";
    static final String EXPIRING = "EXPIRING";

    /** 服务方基础资质（缺一不派）：一般责任险、劳工险；sys_config 可调。 */
    static final String BASELINE_KEY = "fulfillment.service.baseline-licenses";

    static final String BASELINE_DEFAULT = "GENERAL_LIABILITY,WORKERS_COMP";
    static final Duration DEFAULT_HOLD = Duration.ofMinutes(15);

    final ServiceCapacitySlotMapper slots;
    final SlotHoldMapper holds;
    final ServiceProviderMapper providers;
    final ServiceAreaMapper areas;
    final ProviderLicenseMapper licenses;
    private final FulfillmentStore s;
    private final SysConfig config;

    ServiceSlots(
            ServiceCapacitySlotMapper slots,
            SlotHoldMapper holds,
            ServiceProviderMapper providers,
            ServiceAreaMapper areas,
            ProviderLicenseMapper licenses,
            FulfillmentStore s,
            SysConfig config) {
        this.slots = slots;
        this.holds = holds;
        this.providers = providers;
        this.areas = areas;
        this.licenses = licenses;
        this.s = s;
        this.config = config;
    }

    /** 可服务的服务方：区域命中（精确邮编优先）→ 启用 → 基础资质与所需资质有效；按优先级、评分排序。 */
    record Candidate(ServiceProviderRow provider, ServiceAreaRow area) {}

    List<Candidate> candidates(String zip, String state, String serviceType, Set<String> required) {
        if (zip == null || zip.isBlank() || serviceType == null) {
            return List.of();
        }
        String z = zip.length() > 5 ? zip.substring(0, 5) : zip;
        List<ServiceAreaRow> rows = areas.selectList(new QueryWrapper<ServiceAreaRow>()
                .eq("service_type", serviceType)
                .eq("status", ACTIVE)
                .in("zip_prefix", z, z.substring(0, Math.min(3, z.length()))));
        Map<Long, ServiceAreaRow> best = new HashMap<>();
        for (ServiceAreaRow a : rows) {
            ServiceAreaRow cur = best.get(a.providerId);
            if (cur == null || WorkOrderRules.areaMatch(a.zipPrefix, z) > WorkOrderRules.areaMatch(cur.zipPrefix, z)) {
                best.put(a.providerId, a);
            }
        }
        if (best.isEmpty()) {
            return List.of();
        }
        List<Candidate> out = new ArrayList<>();
        for (ServiceProviderRow p : providers.selectByIds(best.keySet())) {
            if (ACTIVE.equals(p.status) && licensesValid(p.id, state, required)) {
                out.add(new Candidate(p, best.get(p.id)));
            }
        }
        out.sort(Comparator.<Candidate>comparingInt(c -> c.provider().priority)
                .thenComparing(c -> c.provider().rating, Comparator.reverseOrder()));
        return out;
    }

    /** 基础资质 + 所需资质都有效（服务方级；州级执照按服务地州匹配，技师级资质在指派技师时校验）。 */
    boolean licensesValid(long providerId, String state, Set<String> required) {
        Set<String> need = new LinkedHashSet<>(baseline());
        if (required != null) {
            need.addAll(required);
        }
        if (need.isEmpty()) {
            return true;
        }
        LocalDate today = today();
        List<ProviderLicenseRow> valid = licenses.selectList(new QueryWrapper<ProviderLicenseRow>()
                .eq("provider_id", providerId)
                .in("status", VALID, EXPIRING)
                .ge("valid_to", today));
        for (String type : need) {
            boolean ok = valid.stream()
                    .anyMatch(l -> type.equals(l.licenseType)
                            && (l.issuingState == null || state == null || l.issuingState.equalsIgnoreCase(state)));
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    Set<String> baseline() {
        String raw = config.get(BASELINE_KEY).orElse(BASELINE_DEFAULT);
        Set<String> out = new LinkedHashSet<>();
        Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(x -> !x.isEmpty())
                .forEach(out::add);
        return out;
    }

    CoverageView coverage(CoverageQuery q) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (ServiceNeed n : q.needs()) {
            out.put(
                    n.serviceType(),
                    !candidates(q.zip(), q.state(), n.serviceType(), n.requiredLicenses())
                            .isEmpty());
        }
        return new CoverageView(out);
    }

    /** 合并各服务方的时段：同一日期 × 时间窗按优先级取第一个还有余量的服务方；都满时展示为不可选；调用方已占用的时段优先且可选（变更 iteration-5 #430）。 */
    List<SlotView> list(ListSlotsQuery q) {
        List<Candidate> cands = candidates(q.zip(), q.state(), q.serviceType(), q.requiredLicenses());
        if (cands.isEmpty()) {
            return List.of();
        }
        int days = q.days() <= 0 ? 14 : Math.min(q.days(), 60);
        Map<String, SlotView> merged = new LinkedHashMap<>();
        for (Candidate c : cands) {
            ZoneId zone = ZoneId.of(c.area().timeZone);
            LocalDate earliest = LocalDate.now(s.clock.withZone(zone)).plusDays(c.area().leadDays);
            LocalDate from = q.from() == null || q.from().isBefore(earliest) ? earliest : q.from();
            List<ServiceCapacitySlotRow> rows = slots.selectList(new QueryWrapper<ServiceCapacitySlotRow>()
                    .eq("provider_id", c.provider().id)
                    .eq("status", SLOT_OPEN)
                    .ge("service_date", from)
                    .lt("service_date", from.plusDays(days))
                    .orderByAsc("service_date", "window_start"));
            for (ServiceCapacitySlotRow r : rows) {
                boolean mine = r.id.equals(q.heldSlotId());
                boolean free = mine || r.held + r.booked < r.capacity;
                String key = r.serviceDate + "|" + r.windowCode;
                SlotView cur = merged.get(key);
                if (cur == null || mine || (!cur.available() && free)) {
                    merged.put(
                            key,
                            new SlotView(
                                    r.id,
                                    r.providerId,
                                    r.serviceDate,
                                    r.windowCode,
                                    r.windowStart,
                                    r.windowEnd,
                                    c.area().timeZone,
                                    free));
                }
            }
        }
        return merged.values().stream()
                .sorted(Comparator.comparing(SlotView::date).thenComparing(SlotView::start))
                .toList();
    }

    ServiceCapacitySlotRow slot(long id) {
        ServiceCapacitySlotRow r = slots.selectById(id);
        if (r == null) {
            throw new BizException(FulfillmentError.FUL_SLOT_FULL);
        }
        return r;
    }

    /** 时段所在服务地时区：取该服务方任一区域（一个服务方的时间窗按同一服务地时区配置）。 */
    String timeZone(long providerId, String serviceType) {
        ServiceAreaRow a = areas.selectOne(new QueryWrapper<ServiceAreaRow>()
                .eq("provider_id", providerId)
                .eq(serviceType != null, "service_type", serviceType)
                .last("LIMIT 1"));
        return a == null ? SiteContext.businessZone().getId() : a.timeZone;
    }

    /**
     * 服务预约里的“今天”：站点业务日（变更 iteration-5 #835）。时钟是 UTC，直接取日期在美国西部每天下午 4 点（中国站早上 8 点前相反）
     * 就跨日：“今日”队列提前切到明天、当天的时段被当成过期拒绝改约、资质在到期日当天下午就被判过期并停派。
     * 资质有效期、时段日期都是不带时区的业务日期，统一按站点业务日比较。
     */
    LocalDate today() {
        return today(s.clock);
    }

    static LocalDate today(java.time.Clock clock) {
        return LocalDate.now(clock.withZone(SiteContext.businessZone()));
    }

    private SlotHoldRow activeHold(String token, String itemKey) {
        return holds.selectOne(new QueryWrapper<SlotHoldRow>()
                .eq("checkout_token", token)
                .eq("item_key", itemKey)
                .eq("status", HELD)
                .last("LIMIT 1 FOR UPDATE"));
    }

    /** 占用：同键同时段原地续期（时段满时自己也能续上）；换时段先占新的再放旧的，新时段满则旧占用不丢。 */
    SlotHoldView hold(HoldSlotCommand cmd) {
        Instant now = s.now();
        Instant expires = cmd.expiresAt() != null ? cmd.expiresAt() : now.plus(DEFAULT_HOLD);
        ServiceCapacitySlotRow slot = slot(cmd.slotId());
        SlotHoldRow cur = activeHold(cmd.checkoutToken(), cmd.itemKey());
        if (cur != null && cur.slotId == cmd.slotId()) {
            cur.expiresAt = FulfillmentStore.ldt(expires);
            cur.parentOrderNo = cmd.parentOrderNo() != null ? cmd.parentOrderNo() : cur.parentOrderNo;
            cur.updatedAt = s.nowLdt();
            holds.updateById(cur);
            return view(cur, slot);
        }
        if (slots.hold(cmd.slotId()) == 0) {
            throw new BizException(FulfillmentError.FUL_SLOT_FULL);
        }
        if (cur != null) {
            release(cur, RELEASED);
        }
        SlotHoldRow h = new SlotHoldRow();
        h.id = s.ids.nextId();
        h.holdNo = "SH" + h.id;
        h.slotId = cmd.slotId();
        h.buyerId = cmd.buyerId();
        h.checkoutToken = cmd.checkoutToken();
        h.itemKey = cmd.itemKey();
        h.parentOrderNo = cmd.parentOrderNo();
        h.status = HELD;
        h.expiresAt = FulfillmentStore.ldt(expires);
        h.version = 0;
        h.createdAt = s.nowLdt();
        h.updatedAt = h.createdAt;
        holds.insert(h);
        return view(h, slot);
    }

    private SlotHoldView view(SlotHoldRow h, ServiceCapacitySlotRow slot) {
        return new SlotHoldView(
                h.holdNo,
                h.slotId,
                slot.providerId,
                slot.serviceDate,
                slot.windowCode,
                slot.windowStart,
                slot.windowEnd,
                timeZone(slot.providerId, null),
                FulfillmentStore.instant(h.expiresAt));
    }

    /** HELD → 目标状态并回补产能（条件更新，并发只有一方生效）。 */
    boolean release(SlotHoldRow h, String to) {
        int n = holds.update(
                null,
                new UpdateWrapper<SlotHoldRow>()
                        .set("status", to)
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("id", h.id)
                        .eq("status", HELD));
        if (n == 0) {
            return false;
        }
        slots.releaseHeld(h.slotId);
        return true;
    }

    void releaseByNo(String holdNo) {
        SlotHoldRow h = holds.selectOne(new QueryWrapper<SlotHoldRow>().eq("hold_no", holdNo));
        if (h != null) {
            release(h, RELEASED);
        }
    }

    void releaseByOrder(String parentOrderNo) {
        holds.selectList(new QueryWrapper<SlotHoldRow>()
                        .eq("parent_order_no", parentOrderNo)
                        .eq("status", HELD))
                .forEach(h -> release(h, RELEASED));
    }

    SlotHoldStatusView statusByOrder(String parentOrderNo) {
        List<SlotHoldRow> rows = holds.selectList(new QueryWrapper<SlotHoldRow>().eq("parent_order_no", parentOrderNo));
        String status = rows.isEmpty()
                ? "NONE"
                : rows.stream().anyMatch(h -> BOOKED.equals(h.status))
                        ? BOOKED
                        : rows.stream().anyMatch(h -> HELD.equals(h.status)) ? HELD : RELEASED;
        return new SlotHoldStatusView(
                parentOrderNo, status, rows.stream().map(h -> h.holdNo).toList());
    }

    /**
     * 付款后把占用转预订。占用已过期被释放时（付款成功恰好晚于到期）按同一时段直接预订；时段已满返回 null，工单退回待预约由买家重选。
     *
     * @return 预订成功的时段；失败为空
     */
    ServiceCapacitySlotRow bookHold(String holdNo, String orderNo) {
        SlotHoldRow h = holds.selectOne(new QueryWrapper<SlotHoldRow>().eq("hold_no", holdNo));
        if (h == null) {
            return null;
        }
        if (BOOKED.equals(h.status)) {
            return slots.selectById(h.slotId);
        }
        boolean converted = holds.update(
                        null,
                        new UpdateWrapper<SlotHoldRow>()
                                .set("status", BOOKED)
                                .set("order_no", orderNo)
                                .set("updated_at", s.nowLdt())
                                .setSql("version = version + 1")
                                .eq("id", h.id)
                                .eq("status", HELD))
                == 1;
        if (converted) {
            slots.heldToBooked(h.slotId);
            return slots.selectById(h.slotId);
        }
        if (slots.book(h.slotId) == 0) {
            return null;
        }
        holds.update(
                null,
                new UpdateWrapper<SlotHoldRow>()
                        .set("status", BOOKED)
                        .set("order_no", orderNo)
                        .set("updated_at", s.nowLdt())
                        .eq("id", h.id));
        return slots.selectById(h.slotId);
    }

    /** 到期的占用（定时任务，逐条释放）。 */
    List<SlotHoldRow> due(int limit) {
        return holds.selectList(new QueryWrapper<SlotHoldRow>()
                .eq("status", HELD)
                .le("expires_at", s.nowLdt())
                .orderByAsc("expires_at")
                .last("LIMIT " + limit));
    }
}
