package com.yuanyuan.web.admin.cms;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.HomeApi;
import com.yuanyuan.search.api.MerchandisingAdminApi;
import com.yuanyuan.search.api.MerchandisingAdminApi.FloorAdminView;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 前台导购 / 首页配置（管理后台 #3）：楼层增改、发布、下线、排序与预览（定时上下线按 startAt / endAt）。 */
@Tag(name = "admin-cms")
@RestController
@RequestMapping("/api/admin/v1/cms/home")
@RequirePermission(Permissions.CMS_HOME)
class HomeConfigAdminController {

    private final MerchandisingAdminApi merchandising;

    HomeConfigAdminController(MerchandisingAdminApi merchandising) {
        this.merchandising = merchandising;
    }

    record FloorItem(
            String id,
            String page,
            FloorType type,
            String title,
            Map<String, Object> content,
            int sort,
            Instant startAt,
            Instant endAt,
            String status,
            int version,
            String updatedBy,
            Instant updatedAt) {

        static FloorItem of(FloorAdminView v) {
            return new FloorItem(
                    String.valueOf(v.id()),
                    v.page(),
                    v.type(),
                    v.title(),
                    v.content(),
                    v.sort(),
                    v.startAt(),
                    v.endAt(),
                    v.status(),
                    v.version(),
                    String.valueOf(v.updatedBy()),
                    v.updatedAt());
        }
    }

    /** content 结构见 MerchandisingAdminApi.SaveFloorCommand；version 编辑时必填。 */
    record SaveFloorRequest(
            String page,
            FloorType type,
            String title,
            Map<String, Object> content,
            Instant startAt,
            Instant endAt,
            Integer version) {}

    record VersionRequest(Integer version) {}

    record ReorderRequest(String page, List<String> floorIds) {}

    record PreviewMoney(String amount, String currency) {
        static PreviewMoney of(Money m) {
            return m == null
                    ? null
                    : new PreviewMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record PreviewItem(String productId, String title, String mainImage, PreviewMoney minPrice, boolean inStock) {}

    record PreviewFloor(
            String id,
            FloorType type,
            String title,
            List<HomeApi.BannerView> banners,
            List<String> categoryNames,
            List<PreviewItem> items) {}

    record PreviewResponse(String page, List<PreviewFloor> floors) {}

    @Operation(summary = "楼层列表（全部状态，按排序）")
    @GetMapping("/floors")
    List<FloorItem> list(@RequestParam(defaultValue = "HOME") String page) {
        return merchandising.listFloors(page).stream().map(FloorItem::of).toList();
    }

    @Operation(summary = "新建楼层（草稿，排在最后）")
    @PostMapping("/floors")
    @ResponseStatus(HttpStatus.CREATED)
    FloorItem create(@RequestBody SaveFloorRequest req, HttpServletRequest http) {
        return FloorItem.of(merchandising.saveFloor(command(null, req, http)));
    }

    @Operation(summary = "编辑楼层（version 乐观锁；已发布楼层修改后立即生效）")
    @PutMapping("/floors/{floorId}")
    FloorItem update(@PathVariable String floorId, @RequestBody SaveFloorRequest req, HttpServletRequest http) {
        return FloorItem.of(merchandising.saveFloor(command(parse(floorId), req, http)));
    }

    @Operation(summary = "发布楼层")
    @PostMapping("/floors/{floorId}/publish")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void publish(@PathVariable String floorId, @RequestBody VersionRequest req, HttpServletRequest http) {
        merchandising.publishFloor(
                parse(floorId), version(req), Auth.admin(http).accountId());
    }

    @Operation(summary = "下线楼层")
    @PostMapping("/floors/{floorId}/offline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void offline(@PathVariable String floorId, @RequestBody VersionRequest req, HttpServletRequest http) {
        merchandising.offlineFloor(
                parse(floorId), version(req), Auth.admin(http).accountId());
    }

    @Operation(summary = "调整楼层顺序")
    @PutMapping("/floors/order")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reorder(@RequestBody ReorderRequest req, HttpServletRequest http) {
        merchandising.reorderFloors(
                req.page(),
                req.floorIds() == null
                        ? List.of()
                        : req.floorIds().stream()
                                .map(HomeConfigAdminController::parse)
                                .toList(),
                Auth.admin(http).accountId());
    }

    @Operation(summary = "预览：按给定时刻展示草稿与已发布楼层（at 为空取当前时间）")
    @GetMapping("/preview")
    PreviewResponse preview(
            @RequestParam(defaultValue = "HOME") String page,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        HomeApi.HomeView v = merchandising.preview(page, at);
        return new PreviewResponse(
                v.page(),
                v.floors().stream()
                        .map(f -> new PreviewFloor(
                                String.valueOf(f.id()),
                                f.type(),
                                f.title(),
                                f.banners(),
                                f.categories() == null
                                        ? null
                                        : f.categories().stream()
                                                .map(HomeApi.CategoryEntryView::name)
                                                .toList(),
                                f.items() == null
                                        ? null
                                        : f.items().stream()
                                                .map(i -> new PreviewItem(
                                                        String.valueOf(i.productId()),
                                                        i.title(),
                                                        i.mainImage(),
                                                        PreviewMoney.of(i.minPrice()),
                                                        i.inStock()))
                                                .toList()))
                        .toList());
    }

    private static MerchandisingAdminApi.SaveFloorCommand command(
            Long id, SaveFloorRequest req, HttpServletRequest http) {
        return new MerchandisingAdminApi.SaveFloorCommand(
                id,
                req.version(),
                req.page(),
                req.type(),
                req.title(),
                req.content(),
                req.startAt(),
                req.endAt(),
                Auth.admin(http).accountId());
    }

    private static int version(VersionRequest req) {
        if (req == null || req.version() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.versionRequiredNoPeriod"));
        }
        return req.version();
    }

    private static long parse(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }
}
