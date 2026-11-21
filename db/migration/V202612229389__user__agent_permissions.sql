-- 归属：user（admin_role）。平台 SPI 计划 N2（设计变更 platform-spi #520–#539）：后台「待我处理」与「平台配置 → 自动化级别」的权限码，
-- 按 5-#771–#775 的做法只追加不存在的权限点，已被改成全部权限（"*"）的角色不动。
-- agent:inbox（处理收件箱：批准、修改后批准、驳回、撤销自动动作）授给自营运营（id 2）：第一批动作是商品与营销类，由运营拍板。
-- agent:policy（改级别、限额、影子模式与总开关，手动提交动作）不授给预置角色，只有管理员（"*"）：级别决定 AI 能不能不经人直接生效，
-- 与 biz-identity:manage 同为业务结构类决策（主流做法：自动化授权只由店主 / 管理员改）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'agent:inbox'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"agent:inbox"') AND NOT JSON_CONTAINS(permissions, '"*"');
