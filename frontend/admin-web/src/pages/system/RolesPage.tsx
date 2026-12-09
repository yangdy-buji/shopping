import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Card, Checkbox, Input, Modal, Table, Tag } from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { adminApi, type RoleItem } from "../../api";
import { t } from "../../i18n";
import { isPassportMode, passportConsoleUrl, passportRolesPath, useAuthConfig } from "../../session";
import { PassportLink, PassportReadOnlyNotice, staffAdminErrorMessage } from "./PassportManaged";

/**
 * 角色与权限：权限点目录随代码发布；管理员角色固定为全部权限；修改后持有该角色的员工须重新登录。
 * PASSPORT 模式（变更 5-#785）下只读列出本应用的角色（预置角色与本地已知角色）及其权限点（变更 iteration-5 #803），修改经按钮去 Passport
 * 本应用的角色页。
 */
export function RolesPage() {
  const config = useAuthConfig();
  if (config.isPending) return <Card title={t("角色与权限")} loading />;
  if (isPassportMode(config.data)) {
    return <PassportRolesView href={passportConsoleUrl(config.data, passportRolesPath(config.data?.appKey))} />;
  }
  return <LocalRolesPage />;
}

function usePermissionNames() {
  const perms = useQuery({ queryKey: ["admin-permissions"], queryFn: adminApi.permissions });
  return new Map((perms.data ?? []).map((p) => [p.code, p.name]));
}

function PermissionTags({ role, names }: { role: RoleItem; names: Map<string | undefined, string | undefined> }) {
  if (role.permissions?.includes("*")) return <Tag color="gold">{t("全部权限")}</Tag>;
  return <>{role.permissions?.map((p) => <Tag key={p}>{names.get(p) ?? p}</Tag>)}</>;
}

/** PASSPORT 模式的角色只读列表：本地角色表在 PASSPORT 模式下冻结，预置角色与 Passport 登记的预设一致（PresetRoles）。 */
function PassportRolesView({ href }: { href?: string }) {
  const roles = useQuery({ queryKey: ["admin-roles"], queryFn: adminApi.roles });
  const names = usePermissionNames();
  return (
    <Card title={t("角色与权限")} extra={<PassportLink href={href}>{t("去 Passport 管理角色")}</PassportLink>}>
      <PassportReadOnlyNotice />
      <Table<RoleItem>
        rowKey="roleId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 370px)" }}
        loading={roles.isPending}
        dataSource={roles.data}
        pagination={false}
        columns={[
          { title: t("角色"), dataIndex: "name", width: 160 },
          { title: t("类型"), width: 100, render: (_, r) => (r.preset ? <Tag color="blue">{t("预置")}</Tag> : <Tag>{t("自建")}</Tag>) },
          { title: t("权限点"), render: (_, r) => <PermissionTags role={r} names={names} /> },
        ]}
      />
    </Card>
  );
}

function LocalRolesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<RoleItem | "new">();
  const roles = useQuery({ queryKey: ["admin-roles"], queryFn: adminApi.roles });
  const perms = useQuery({ queryKey: ["admin-permissions"], queryFn: adminApi.permissions });
  const names = new Map((perms.data ?? []).map((p) => [p.code, p.name]));
  const current = editing === "new" ? undefined : editing;

  return (
    <Card title={t("角色与权限")} extra={<Button type="primary" onClick={() => setEditing("new")}>{t("新建角色")}</Button>}>
      <Table<RoleItem>
        rowKey="roleId"
        loading={roles.isPending}
        dataSource={roles.data}
        pagination={false}
        columns={[
          { title: t("角色"), dataIndex: "name" },
          {
            title: t("权限点"),
            render: (_, r) =>
              r.permissions?.includes("*") ? <Tag color="gold">{t("全部权限")}</Tag> : r.permissions?.map((p) => <Tag key={p}>{names.get(p) ?? p}</Tag>),
          },
          {
            title: t("操作"),
            render: (_, r) => (
              <Button type="link" size="small" disabled={r.permissions?.includes("*")} onClick={() => setEditing(r)}>
                {t("编辑")}</Button>
            ),
          },
        ]}
      />
      <Modal title={current ? t("编辑角色：{{name}}", { name: current.name }) : t("新建角色")} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form
          layout="vertical"
          initialValues={{ name: current?.name, permissions: current?.permissions }}
          onFinish={async (v: { name: string; permissions?: string[] }) => {
            try {
              if (current) await adminApi.updateRole(current.roleId!, v.name, v.permissions ?? []);
              else await adminApi.createRole(v.name, v.permissions ?? []);
              setEditing(undefined);
              message.success(t("已保存"));
              qc.invalidateQueries({ queryKey: ["admin-roles"] });
            } catch (e) {
              message.error(staffAdminErrorMessage(e, t("保存失败")));
            }
          }}
        >
          <Form.Item label={t("角色名称")} name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("权限点")} name="permissions">
            <Checkbox.Group options={(perms.data ?? []).map((p) => ({ value: p.code!, label: `${p.name}${p.sensitive ? t("（敏感）") : ""}` }))} />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
    </Card>
  );
}
