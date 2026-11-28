package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("admin_account")
public class AdminAccountRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String loginEmail;
    public String passwordHash;
    public String name;
    /** Passport sub（唯一索引，未关联时为 null，变更 5-#785）。 */
    public String idpSubject;

    public byte[] mfaSecretEnc;
    public Boolean mustChangePassword;
    public String status;
    /** 应急账号：PASSPORT 模式下可在开关开启时本地登录；库默认 0。 */
    public Boolean breakGlass;
    /** 上次同步的 Passport 成员“角色 + 状态”指纹（对账判定角色变更，变更 5-#785）；为空表示还没有基线。 */
    public String passportAccessFp;
    /** PASSPORT 模式的权限快照（JSON 数组，变更 5-#788）：null = 还没经 Passport 登录过；"[]" = 角色已变、待重新登录。 */
    public String passportPermissions;

    public LocalDateTime passportPermissionsAt;

    public LocalDateTime lastLoginAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
