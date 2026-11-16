import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Button, Card, Result } from "antd";
import { t } from "../../i18n";

/** PASSPORT 模式下本地员工账号与角色的写操作被拒（409，变更 5-#785）。 */
export const USER_MANAGED_BY_PASSPORT = "USER_MANAGED_BY_PASSPORT";

/** 员工账号与角色页的错误文案：已迁到 Passport 的 409 给固定说明，其他按后端文案。 */
export function staffAdminErrorMessage(e: unknown, fallback: string): string {
  if (e instanceof ApiError && e.code === USER_MANAGED_BY_PASSPORT) return t("员工账号与角色已迁到 Passport 管理，请在 Passport 中修改。");
  return errorMessage(e, fallback);
}

/** PASSPORT 模式下员工账号、角色与权限页的替代内容：说明已迁到 Passport，并给出 Passport 控制台入口。 */
export function PassportManaged({ title, heading, href }: { title: string; heading: string; href?: string }) {
  return (
    <Card title={title}>
      <Result
        status="info"
        title={heading}
        subTitle={t("员工的加入、停用与角色分配都在 Passport 控制台进行，改动会同步到管理后台。")}
        extra={
          href && (
            <Button type="primary" href={href} target="_blank" rel="noopener noreferrer">
              {t("前往 Passport 管理")}
            </Button>
          )
        }
      />
    </Card>
  );
}
