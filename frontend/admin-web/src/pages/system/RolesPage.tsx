import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Form, Input, Modal, Table, Tag } from "antd";
import { useState } from "react";
import { adminApi, type RoleItem } from "../../api";

/** 角色与权限：权限点目录随代码发布；管理员角色固定为全部权限；修改后持有该角色的员工须重新登录。 */
export function RolesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<RoleItem | "new">();
  const roles = useQuery({ queryKey: ["admin-roles"], queryFn: adminApi.roles });
  const perms = useQuery({ queryKey: ["admin-permissions"], queryFn: adminApi.permissions });
  const names = new Map((perms.data ?? []).map((p) => [p.code, p.name]));
  const current = editing === "new" ? undefined : editing;

  return (
    <Card title="角色与权限" extra={<Button type="primary" onClick={() => setEditing("new")}>新建角色</Button>}>
      <Table<RoleItem>
        rowKey="roleId"
        loading={roles.isPending}
        dataSource={roles.data}
        pagination={false}
        columns={[
          { title: "角色", dataIndex: "name" },
          {
            title: "权限点",
            render: (_, r) =>
              r.permissions?.includes("*") ? <Tag color="gold">全部权限</Tag> : r.permissions?.map((p) => <Tag key={p}>{names.get(p) ?? p}</Tag>),
          },
          {
            title: "操作",
            render: (_, r) => (
              <Button size="small" disabled={r.permissions?.includes("*")} onClick={() => setEditing(r)}>
                编辑
              </Button>
            ),
          },
        ]}
      />
      <Modal title={current ? `编辑角色：${current.name}` : "新建角色"} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form
          layout="vertical"
          initialValues={{ name: current?.name, permissions: current?.permissions }}
          onFinish={async (v: { name: string; permissions?: string[] }) => {
            try {
              if (current) await adminApi.updateRole(current.roleId!, v.name, v.permissions ?? []);
              else await adminApi.createRole(v.name, v.permissions ?? []);
              setEditing(undefined);
              message.success("已保存");
              qc.invalidateQueries({ queryKey: ["admin-roles"] });
            } catch (e) {
              message.error(e instanceof ApiError ? e.message : "保存失败");
            }
          }}
        >
          <Form.Item label="角色名称" name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="权限点" name="permissions">
            <Checkbox.Group options={(perms.data ?? []).map((p) => ({ value: p.code!, label: `${p.name}${p.sensitive ? "（敏感）" : ""}` }))} />
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
        </Form>
      </Modal>
    </Card>
  );
}
