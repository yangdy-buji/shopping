import { ExportOutlined } from "@ant-design/icons";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Alert, Button } from "antd";
import type { RoleItem } from "../../api";
import { t } from "../../i18n";

/** PASSPORT 模式下本地员工账号与角色的写操作被拒（409，变更 5-#785）。 */
export const USER_MANAGED_BY_PASSPORT = "USER_MANAGED_BY_PASSPORT";

/** 员工账号与角色页的错误文案：已迁到 Passport 的 409 给固定说明，其他按后端文案。 */
export function staffAdminErrorMessage(e: unknown, fallback: string): string {
  if (e instanceof ApiError && e.code === USER_MANAGED_BY_PASSPORT) return t("员工账号与角色已迁到 Passport 管理，请在 Passport 中修改。");
  return errorMessage(e, fallback);
}

/** 去 Passport 本应用的成员 / 角色页（新窗口）。没有控制台地址时不显示。 */
export function PassportLink({ href, children }: { href?: string; children: string }) {
  if (!href) return null;
  return (
    <Button type="primary" icon={<ExportOutlined />} href={href} target="_blank" rel="noopener noreferrer">
      {children}
    </Button>
  );
}

/** PASSPORT 模式下员工账号、角色与权限页顶部的说明（变更 iteration-5 #803）。 */
export function PassportReadOnlyNotice() {
  return (
    <Alert
      type="info"
      showIcon
      style={{ marginBottom: 16 }}
      message={t("员工与角色在 Passport 管理，这里只读")}
      description={t("员工的加入、停用与角色分配请点右上角按钮在 Passport 中操作，改动会同步到管理后台（员工重新登录后生效）。")}
    />
  );
}

/** 员工列表里 PASSPORT 模式的权限快照“角色”（后端 roleId 0，变更 5-#788）。 */
export const PASSPORT_SNAPSHOT_ROLE_ID = "0";

const covers = (outer: RoleItem, inner: RoleItem) =>
  (outer.permissions?.length ?? 0) > (inner.permissions?.length ?? 0) && (inner.permissions ?? []).every((p) => outer.permissions?.includes(p));

/**
 * 员工的角色名（中文）。本地角色直接用其名称；PASSPORT 模式的权限快照（Passport 令牌里的权限并集，本地不存角色键）按本地已知角色反推：
 * 含 * 为管理员；否则取权限全部落在快照里的本地角色（去掉被其他候选完全包含的），剩下的码记为“另有 N 项权限”，一个都对不上时显示
 * “Passport 角色（N 项权限）”。passport: 开头的码（Passport 授予的应用管理权限）单独显示。快照为空表示角色已变、待重新登录。
 */
export function staffRoleNames(roles: RoleItem[] | undefined, known: RoleItem[] | undefined): string[] {
  const out: string[] = [];
  for (const r of roles ?? []) {
    if (r.roleId !== PASSPORT_SNAPSHOT_ROLE_ID) {
      if (r.name) out.push(r.name);
      continue;
    }
    const perms = new Set(r.permissions ?? []);
    if (!perms.size) {
      out.push(t("待重新登录"));
      continue;
    }
    if (perms.has("*")) {
      out.push(t("管理员"));
      continue;
    }
    const local = new Set([...perms].filter((p) => !p.startsWith("passport:")));
    const candidates = (known ?? []).filter((k) => {
      const ps = k.permissions ?? [];
      return ps.length > 0 && !ps.includes("*") && ps.every((p) => local.has(p));
    });
    const kept = candidates.filter((c) => !candidates.some((o) => o !== c && covers(o, c)));
    const covered = new Set(kept.flatMap((k) => k.permissions ?? []));
    const rest = [...local].filter((p) => !covered.has(p)).length;
    for (const k of kept) if (k.name) out.push(k.name);
    if (local.size < perms.size) out.push(t("Passport 应用管理"));
    if (!kept.length && rest) out.push(t("Passport 角色（{{count}} 项权限）", { count: rest }));
    else if (rest) out.push(t("另有 {{count}} 项权限", { count: rest }));
  }
  return out;
}
