package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 举报与侵权通知：主键 case_no，INSERT IGNORE 随工单幂等；阶段与字段变更按 version 条件更新。 */
@Mapper
public interface NoticeMapper extends BaseMapper<NoticeRow> {

    @Insert(
            "INSERT IGNORE INTO report_notice (case_no, kind, offer_ids, description, work_description, infringing_urls,"
                    + " good_faith_statement, accuracy_statement, signature, completeness, stage, rights_holder_action, version,"
                    + " created_at, updated_at) VALUES (#{r.caseNo}, #{r.kind}, #{r.offerIds}, #{r.description}, #{r.workDescription},"
                    + " #{r.infringingUrls}, #{r.goodFaithStatement}, #{r.accuracyStatement}, #{r.signature}, #{r.completeness},"
                    + " #{r.stage}, 0, 0, #{r.createdAt}, #{r.updatedAt})")
    int insertIgnore(@Param("r") NoticeRow row);

    @Select("SELECT case_no, kind, offer_ids, description, work_description, infringing_urls, good_faith_statement,"
            + " accuracy_statement, signature, completeness, stage, review_reason, reviewed_by, reviewed_at, taken_down_at,"
            + " taken_down_offer_ids, counter_notice, counter_received_at, restore_due_at, restore_reminded_at,"
            + " rights_holder_action, decision_reason, decided_by, decided_at, version, created_at, updated_at"
            + " FROM report_notice WHERE case_no = #{no}")
    NoticeRow findByNo(@Param("no") String caseNo);

    @Update(
            "UPDATE report_notice SET completeness = #{r.completeness}, stage = #{r.stage}, review_reason = #{r.reviewReason},"
                    + " reviewed_by = #{r.reviewedBy}, reviewed_at = #{r.reviewedAt}, taken_down_at = #{r.takenDownAt},"
                    + " taken_down_offer_ids = #{r.takenDownOfferIds}, counter_notice = #{r.counterNotice},"
                    + " counter_received_at = #{r.counterReceivedAt}, restore_due_at = #{r.restoreDueAt},"
                    + " restore_reminded_at = #{r.restoreRemindedAt}, rights_holder_action = #{r.rightsHolderAction},"
                    + " decision_reason = #{r.decisionReason}, decided_by = #{r.decidedBy}, decided_at = #{r.decidedAt},"
                    + " version = version + 1, updated_at = #{r.updatedAt} WHERE case_no = #{r.caseNo} AND version = #{r.version}")
    int updateGuarded(@Param("r") NoticeRow row);

    /** 等待期已届满、尚未提醒的版权通知（idx_restore_due）。 */
    @Select("SELECT case_no FROM report_notice WHERE stage = 'WAITING_PERIOD' AND restore_due_at <= #{now}"
            + " AND restore_reminded_at IS NULL ORDER BY restore_due_at LIMIT #{limit}")
    List<String> restoreDue(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
