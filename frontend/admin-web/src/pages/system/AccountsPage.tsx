import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Form, Input, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { adminApi, type AccountItem, type CreatedAccount } from "../../api";

/** 员工账号：创建（一次性初始密码）、设置角色、停用 / 启用、重置密码与 TOTP。停用与改角色会立即让其会话失效。 */
export function AccountsPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<AccountItem>();
  const [issued, setIssued] = useState<CreatedAccount & { email?: string }>();
  const accounts = useQuery({ queryKey: ["admin-accounts", page], queryFn: () => adminApi.accounts(page, 20) });
  const roles = useQuery({ queryKey: ["admin-roles"], queryFn: adminApi.roles });
  const roleOptions = (roles.data ?? []).map((r) => ({ value: r.roleId!, label: r.name }));
  const refresh = () => qc.invalidateQueries({ queryKey: ["admin-accounts"] });
  const fail = (e: unknown) => message.error(e instanceof ApiError ? e.message : "操作失败");

  const act = useMutation({ mutationFn: (f: () => Promise<unknown>) => f(), onSuccess: refresh, onError: fail });

  return (
    <Card title="员工账号" extra={<Button type="primary" onClick={() => setCreating(true)}>新建员工</Button>}>
      <Table<AccountItem>
        rowKey="accountId"
        loading={accounts.isPending}
        dataSource={accounts.data?.items}
        pagination={{ current: page, pageSize: 20, total: accounts.data?.total, onChange: setPage }}
        columns={[
          { title: "姓名", dataIndex: "name" },
          { title: "邮箱", dataIndex: "loginEmail" },
          { title: "角色", render: (_, a) => a.roles?.map((r) => <Tag key={r.roleId}>{r.name}</Tag>) },
          { title: "状态", render: (_, a) => (a.status === "ACTIVE" ? <Tag color="green">启用</Tag> : <Tag>停用</Tag>) },
          { title: "TOTP", render: (_, a) => (a.mfaEnrolled ? "已绑定" : "待绑定") },
          {
            title: "操作",
            render: (_, a) => (
              <Space>
                <Button size="small" onClick={() => setEditing(a)}>角色</Button>
                {a.status === "ACTIVE" ? (
                  <Button size="small" danger onClick={() => act.mutate(() => adminApi.disable(a.accountId!))}>停用</Button>
                ) : (
                  <Button size="small" onClick={() => act.mutate(() => adminApi.enable(a.accountId!))}>启用</Button>
                )}
                <Button
                  size="small"
                  onClick={() =>
                    modal.confirm({
                      title: `重置 ${a.name} 的密码与 TOTP？`,
                      content: "员工须用新的初始密码登录并重新绑定验证器。",
                      onOk: async () => {
                        try {
                          setIssued({ ...(await adminApi.reset(a.accountId!)), email: a.loginEmail });
                          refresh();
                        } catch (e) {
                          fail(e);
                        }
                      },
                    })
                  }
                >
                  重置
                </Button>
              </Space>
            ),
          },
        ]}
      />

      <Modal title="新建员工" open={creating} onCancel={() => setCreating(false)} footer={null} destroyOnHidden>
        <Form
          layout="vertical"
          onFinish={async (v: { loginEmail: string; name: string; roleIds?: string[] }) => {
            try {
              const r = await adminApi.createAccount(v.loginEmail, v.name, v.roleIds ?? []);
              setCreating(false);
              setIssued({ ...r, email: v.loginEmail });
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label="邮箱" name="loginEmail" rules={[{ required: true, type: "email" }]}>
            <Input />
          </Form.Item>
          <Form.Item label="姓名" name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="角色" name="roleIds">
            <Select mode="multiple" options={roleOptions} aria-label="角色" />
          </Form.Item>
          <Button type="primary" htmlType="submit">创建</Button>
        </Form>
      </Modal>

      <Modal title={`设置角色：${editing?.name ?? ""}`} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form
          layout="vertical"
          initialValues={{ roleIds: editing?.roles?.map((r) => r.roleId) }}
          onFinish={async (v: { roleIds?: string[] }) => {
            try {
              await adminApi.assignRoles(editing!.accountId!, v.roleIds ?? []);
              setEditing(undefined);
              message.success("已保存，该员工需重新登录");
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label="角色" name="roleIds">
            <Select mode="multiple" options={roleOptions} aria-label="角色" />
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
        </Form>
      </Modal>

      <Modal title="初始密码（只显示一次）" open={!!issued} onOk={() => setIssued(undefined)} onCancel={() => setIssued(undefined)} cancelButtonProps={{ style: { display: "none" } }}>
        <Typography.Paragraph>
          请通过安全渠道把初始密码交给 {issued?.email}。员工首次登录须绑定验证器并修改密码。
        </Typography.Paragraph>
        <Typography.Text code copyable>{issued?.initialPassword}</Typography.Text>
      </Modal>
    </Card>
  );
}
