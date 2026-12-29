import { Result } from "antd";
import type { ReactNode } from "react";
import { t } from "./i18n";
import { useCan } from "./session";

/** 没有权限时说明原因，不渲染页面（接口同样会拒绝）。 */
export function Guard({ need, children }: { need: string; children: ReactNode }) {
  return useCan(need) ? <>{children}</> : <Result status="info" title={t("你的账号暂时不能使用这一页")} subTitle={t("可能是角色没有这项权限，或店铺还没有通过审核。请联系店长。")} />;
}
