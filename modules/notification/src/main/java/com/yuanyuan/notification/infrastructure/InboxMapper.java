package com.yuanyuan.notification.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** inbox_message：站内信（按收件人归属；message_no 幂等）。 */
@Mapper
public interface InboxMapper {

    @Insert(
            "INSERT IGNORE INTO inbox_message (id, message_no, recipient_type, recipient_id, seller_id, category, title,"
                    + " body, link, biz_type, biz_no, read_at, created_at) VALUES (#{id}, #{messageNo}, #{recipientType},"
                    + " #{recipientId}, #{sellerId}, #{category}, #{title}, #{body}, #{link}, #{bizType}, #{bizNo}, NULL,"
                    + " #{createdAt})")
    int insertIgnore(InboxMessageRow row);

    @Select("<script>SELECT * FROM inbox_message WHERE recipient_type = #{type} AND recipient_id = #{id}"
            + "<if test='unreadOnly'> AND read_at IS NULL</if>"
            + "<if test='category != null'> AND category = #{category}</if>"
            + " ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<InboxMessageRow> page(
            @Param("type") String recipientType,
            @Param("id") long recipientId,
            @Param("unreadOnly") boolean unreadOnly,
            @Param("category") String category,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM inbox_message WHERE recipient_type = #{type} AND recipient_id = #{id}"
            + "<if test='unreadOnly'> AND read_at IS NULL</if>"
            + "<if test='category != null'> AND category = #{category}</if></script>")
    long count(
            @Param("type") String recipientType,
            @Param("id") long recipientId,
            @Param("unreadOnly") boolean unreadOnly,
            @Param("category") String category);

    /** 单条；带收件人条件，别人的消息查不到。 */
    @Select("SELECT * FROM inbox_message WHERE id = #{messageId} AND recipient_type = #{type}"
            + " AND recipient_id = #{id}")
    InboxMessageRow findOwned(
            @Param("type") String recipientType, @Param("id") long recipientId, @Param("messageId") long messageId);

    /** 只标记属于该收件人的未读消息。 */
    @Update("<script>UPDATE inbox_message SET read_at = #{now} WHERE recipient_type = #{type} AND recipient_id = #{id}"
            + " AND read_at IS NULL AND id IN <foreach collection='ids' item='m' open='(' separator=',' close=')'>#{m}</foreach>"
            + "</script>")
    int markRead(
            @Param("type") String recipientType,
            @Param("id") long recipientId,
            @Param("ids") List<Long> ids,
            @Param("now") LocalDateTime now);

    @Update("UPDATE inbox_message SET read_at = #{now} WHERE recipient_type = #{type} AND recipient_id = #{id}"
            + " AND read_at IS NULL")
    int markAllRead(
            @Param("type") String recipientType, @Param("id") long recipientId, @Param("now") LocalDateTime now);

    /** 按分类全部已读（小程序审计 S2，cn-#58）。 */
    @Update("UPDATE inbox_message SET read_at = #{now} WHERE recipient_type = #{type} AND recipient_id = #{id}"
            + " AND category = #{category} AND read_at IS NULL")
    int markAllReadIn(
            @Param("type") String recipientType,
            @Param("id") long recipientId,
            @Param("category") String category,
            @Param("now") LocalDateTime now);

    @Delete("DELETE FROM inbox_message WHERE recipient_type = #{type} AND recipient_id = #{id}")
    int deleteAll(@Param("type") String recipientType, @Param("id") long recipientId);

    @Delete("DELETE FROM inbox_message WHERE created_at < #{cutoff} LIMIT 1000")
    int purgeBefore(@Param("cutoff") LocalDateTime cutoff);
}
