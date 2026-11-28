package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AdminAccountMapper extends BaseMapper<AdminAccountRow> {

    /** 按 Passport sub 查影子账号（唯一索引 uk_admin_account_idp_subject）。 */
    @Select("SELECT * FROM admin_account WHERE idp_subject = #{sub}")
    AdminAccountRow selectBySubject(@Param("sub") String sub);

    /** 按登录邮箱查（uk_login_email）；调用方先规范化邮箱。 */
    @Select("SELECT * FROM admin_account WHERE login_email = #{email}")
    AdminAccountRow selectByEmail(@Param("email") String email);

    /** 把未关联的本地账号关联到 sub：只在 idp_subject 仍为空且不是应急账号时生效，影响 0 行表示已被关联（或是应急账号）。 */
    @Update("""
            UPDATE admin_account SET idp_subject = #{sub}, updated_at = #{now}, version = version + 1
            WHERE id = #{id} AND idp_subject IS NULL AND break_glass = 0""")
    int linkSubject(@Param("id") long id, @Param("sub") String sub, @Param("now") LocalDateTime now);

    /**
     * 登录时按令牌刷新登录邮箱与姓名（以 sub 为条件）：不写 status，避免与并发的停用事件交错时把状态改回 ACTIVE（Review Focus 2）。
     */
    @Update("""
            UPDATE admin_account SET login_email = #{email}, name = #{name}, updated_at = #{now}, version = version + 1
            WHERE idp_subject = #{sub}""")
    int updateProfileBySubject(
            @Param("sub") String sub,
            @Param("email") String email,
            @Param("name") String name,
            @Param("now") LocalDateTime now);

    /** 按 Passport 成员同步登录邮箱、姓名与状态（以 sub 为条件，只写这几列）。 */
    @Update("""
            UPDATE admin_account SET login_email = #{email}, name = #{name}, status = #{status},
              updated_at = #{now}, version = version + 1
            WHERE idp_subject = #{sub}""")
    int updateFromPassport(
            @Param("sub") String sub,
            @Param("email") String email,
            @Param("name") String name,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    /** 按 Passport 安全事件只改状态（以 sub 为条件）：事件不带邮箱与姓名，这两列不动。 */
    @Update("""
            UPDATE admin_account SET status = #{status}, updated_at = #{now}, version = version + 1
            WHERE idp_subject = #{sub}""")
    int updateStatusBySubject(
            @Param("sub") String sub, @Param("status") String status, @Param("now") LocalDateTime now);

    /**
     * 记下 Passport 成员的角色指纹（以 sub 为条件）。不改 updated_at 与 version：这是同步簿记，不是账号变更。
     * {@code onlyIfEmpty} 为 true 时只在还没有基线时写（登录、第一次看到该成员）。
     */
    @Update("""
            <script>
            UPDATE admin_account SET passport_access_fp = #{fp}
            WHERE idp_subject = #{sub}
            <if test="onlyIfEmpty"> AND passport_access_fp IS NULL</if>
            </script>""")
    int updateAccessFingerprint(
            @Param("sub") String sub, @Param("fp") String fp, @Param("onlyIfEmpty") boolean onlyIfEmpty);

    /** 写权限快照（以 sub 为条件，变更 5-#788）。同步簿记：不改 updated_at 与 version。 */
    @Update("""
            UPDATE admin_account SET passport_permissions = #{permissions}, passport_permissions_at = #{now}
            WHERE idp_subject = #{sub}""")
    int updatePermissionSnapshot(
            @Param("sub") String sub, @Param("permissions") String permissions, @Param("now") LocalDateTime now);
}
