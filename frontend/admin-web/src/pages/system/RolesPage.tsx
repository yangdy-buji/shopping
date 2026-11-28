import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Button, Card, Checkbox, Form, Input, Modal, Table, Tag } from "antd";
import { useState } from "react";
import { adminApi, type RoleItem } from "../../api";
import { t } from "../../i18n";
import { isPassportMode, passportConsoleUrl, passportRolesPath, useAuthConfig } from "../../session";
import { PassportManaged, staffAdminErrorMessage } from "./PassportManaged";

/**
 * 角色与权限：权限点目录随代码发布；管理员角色固定为全部权限；修改后持有该角色的员工须重新登录。
 * PASSPORT 模式（变更 5-#785）下改为说明与 Passport 控制台入口，不再读写本地数据。
 */
export function RolesPage() {
  const config = useAuthConfig();
  if (config.isPending) return <Card title={t("角色与权限")} loading />;
  if (isPassportMode(config.data)) {
    return <PassportManaged title={t("角色与权限")} heading={t("角色与权限已迁到 Passport 管理")} href={passportConsoleUrl(config.data, passportRolesPath(config.data?.appKey))} />;
  }
  return <LocalRolesPage />;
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
