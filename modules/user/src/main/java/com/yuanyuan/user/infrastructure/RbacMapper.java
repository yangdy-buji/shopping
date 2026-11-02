package com.yuanyuan.user.infrastructure;

import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 权限点目录与账号角色关系（无主键的关系表用注解 SQL）。 */
@Mapper
public interface RbacMapper {

    @Insert("""
            INSERT INTO permission (code, scope, name, `sensitive`) VALUES (#{code}, 'ADMIN', #{name}, #{sensitive})
            ON DUPLICATE KEY UPDATE name = VALUES(name), `sensitive` = VALUES(`sensitive`)""")
    int upsertPermission(@Param("code") String code, @Param("name") String name, @Param("sensitive") boolean sensitive);

    @Select("SELECT role_id FROM admin_account_role WHERE account_id = #{accountId}")
    List<Long> roleIdsOf(@Param("accountId") long accountId);

    @Delete("DELETE FROM admin_account_role WHERE account_id = #{accountId}")
    int clearRoles(@Param("accountId") long accountId);

    @Insert("INSERT INTO admin_account_role (account_id, role_id) VALUES (#{accountId}, #{roleId})")
    int addRole(@Param("accountId") long accountId, @Param("roleId") long roleId);

    @Select("SELECT COUNT(*) FROM admin_account")
    long countAccounts();
}
