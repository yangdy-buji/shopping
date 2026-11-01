package com.yuanyuan.search.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 管理后台“前台导购 / 首页配置”（web-admin 调用）：楼层增改、发布、下线、排序与预览。 */
public interface MerchandisingAdminApi {

    List<FloorAdminView> listFloors(String page);

    /** id 为空新建（DRAFT，排在最后）；否则按 version 条件更新，已发布楼层修改后立即生效。 */
    FloorAdminView saveFloor(SaveFloorCommand cmd);

    void publishFloor(long floorId, int version, long operatorId);

    void offlineFloor(long floorId, int version, long operatorId);

    /** floorIds 为该页面楼层的新顺序（未列出的楼层排在后面，保持原相对顺序）。 */
    void reorderFloors(String page, List<Long> floorIds, long operatorId);

    /** 预览：按给定时刻展示草稿与已发布楼层（不含已下线）。 */
    HomeApi.HomeView preview(String page, Instant at);

    /**
     * @param content BANNER：{items:[{image,alt,link}]}；CATEGORY_ENTRY：{categoryIds:[...]}；
     *     PRODUCT_LIST：{productIds:[...]} 或 {query:{keyword,categoryId,sort}, limit}
     */
    record SaveFloorCommand(
            Long id,
            Integer version,
            String page,
            FloorType type,
            String title,
            Map<String, Object> content,
            Instant startAt,
            Instant endAt,
            long operatorId) {}

    record FloorAdminView(
            long id,
            String page,
            FloorType type,
            String title,
            Map<String, Object> content,
            int sort,
            Instant startAt,
            Instant endAt,
            String status,
            int version,
            long updatedBy,
            Instant updatedAt) {}
}
