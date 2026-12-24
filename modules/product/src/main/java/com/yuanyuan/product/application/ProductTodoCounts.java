package com.yuanyuan.product.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.product.infrastructure.review.ReviewStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 商品待办计数（通知与统计 §8 商品与发品协议行；管理后台 #1 自营运营；变更 iteration-4 #386）。只读本模块的表：
 * SUBMISSION_PENDING_REVIEW 待审产品提交、OFFER_CONTENT_PENDING 待内容审核的商品、PRICE_APPROVAL_PENDING 待审批改价、
 * LISTING_IN_REVIEW 审核中的发品提交（含超过审核时限的）；CUSTOMER_REVIEW_PENDING 评价待处理（待审核评价、待审核图片、有未处理举报的评价；
 * 迭代 5 切片 5B，变更 iteration-5 #50，口径同评价审核队列 ReviewStore.countQueue）；LISTING_REVIEW_OVERDUE 已过审核时限的发品提交（读时判定）、SKILL_RELEASE_PENDING_REVIEW 待复核的技能包（全平台，不按商家；切片 U4，变更 #275）。
 */
@Component
class ProductTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of(
            "SUBMISSION_PENDING_REVIEW",
            "OFFER_CONTENT_PENDING",
            "PRICE_APPROVAL_PENDING",
            "LISTING_IN_REVIEW",
            "LISTING_REVIEW_OVERDUE",
            "SKILL_RELEASE_PENDING_REVIEW",
            "CUSTOMER_REVIEW_PENDING",
            "INSPECTION_CASE_OPEN",
            "RULESET_PENDING_REVIEW");

    private static final String SELLER = " AND (:seller IS NULL OR seller_id = :seller)";

    private final JdbcClient jdbc;
    private final ReviewStore reviews;

    ProductTodoCounts(JdbcClient jdbc, ReviewStore reviews) {
        this.jdbc = jdbc;
        this.reviews = reviews;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String t : requested(types)) {
            String sql = switch (t) {
                case "SUBMISSION_PENDING_REVIEW" -> "SELECT COUNT(*) FROM product_submission WHERE status = 'PENDING'";
                case "OFFER_CONTENT_PENDING" ->
                    "SELECT COUNT(*) FROM offer WHERE content_review_status = 'PENDING'"
                            + " AND status <> 'BANNED' AND deleted_id = 0";
                case "PRICE_APPROVAL_PENDING" ->
                    "SELECT COUNT(*) FROM price_change_request WHERE status = 'PENDING_APPROVAL'";
                case "LISTING_IN_REVIEW" -> "SELECT COUNT(*) FROM listing_submission WHERE status = 'IN_REVIEW'";
                case "LISTING_REVIEW_OVERDUE" ->
                    "SELECT COUNT(*) FROM listing_submission WHERE status = 'IN_REVIEW'"
                            + " AND review_deadline_at <= UTC_TIMESTAMP(3)";
                case "CUSTOMER_REVIEW_PENDING" -> null;
                default -> null;
            };
            if ("CUSTOMER_REVIEW_PENDING".equals(t)) {
                out.put(t, reviews.countQueue(sellerId));
            } else if ("INSPECTION_CASE_OPEN".equals(t)) {
                out.put(
                        t,
                        jdbc.sql("SELECT COUNT(*) FROM compliance_inspection_case WHERE status = 'OPEN'")
                                .query(Long.class)
                                .single());
            } else if ("RULESET_PENDING_REVIEW".equals(t)) {
                out.put(
                        t,
                        jdbc.sql("SELECT COUNT(*) FROM compliance_rule_set WHERE status = 'PENDING_REVIEW'")
                                .query(Long.class)
                                .single());
            } else if ("SKILL_RELEASE_PENDING_REVIEW".equals(t)) {
                out.put(
                        t,
                        jdbc.sql("SELECT COUNT(*) FROM listing_skill_release WHERE status = 'STAGED'")
                                .query(Long.class)
                                .single());
            } else if (sql != null) {
                out.put(
                        t,
                        jdbc.sql(sql + SELLER)
                                .param("seller", sellerId)
                                .query(Long.class)
                                .single());
            }
        }
        return out;
    }
}
