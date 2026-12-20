import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Card, Input, Modal, Popconfirm, Select, Space, Table, Tag, Typography } from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { adminApi, type AccountItem, type CreatedAccount } from "../../api";
import { t } from "../../i18n";
import { hasPermission } from "../../menu";
import { isPassportMode, passportMembersPath, passportConsoleUrl, useAuthConfig, useStaffSession } from "../../session";
import { PassportLink, PassportReadOnlyNotice, staffAdminErrorMessage, staffRoleNames } from "./PassportManaged";
import { formatSiteTime } from "../../siteTime";

/**
 * 员工账号：创建（一次性初始密码）、设置角色、停用 / 启用、重置密码与 TOTP。停用与改角色会立即让其会话失效。
 * PASSPORT 模式（变更 5-#785）下只读列出本应用的员工（变更 iteration-5 #803），修改经按钮去 Passport 本应用的成员页；持 system:account
 * （或 *）的会话另见“应急账号”一节，只能重置应急账号的凭证（Passport 不可用时的恢复手段，runbook “应急账号”第 2 节）。
 */
export function AccountsPage() {
  const config = useAuthConfig();
  const session = useStaffSession();
  if (config.isPending) return <Card title={t("员工账号")} loading />;
  if (isPassportMode(config.data)) {
    const canManage = hasPermission("system:account", new Set(session.data?.permissions ?? []));
    return (
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <PassportAccountsView href={passportConsoleUrl(config.data, passportMembersPath(config.data?.appKey))} />
        {canManage && <BreakGlassAccounts />}
      </Space>
    );
  }
  return <LocalAccountsPage />;
}

const time = (v?: string | null) => (v ? formatSiteTime(v) : "—");

/** PASSPORT 模式的员工只读列表：数据为本地影子账号（随 Passport 登录与成员对账同步），邮箱已由后端掩码。 */
function PassportAccountsView({ href }: { href?: string }) {
  const [page, setPage] = useState(1);
  const accounts = useQuery({ queryKey: ["admin-accounts", page], queryFn: () => adminApi.accounts(page, 20) });
  const roles = useQuery({ queryKey: ["admin-roles"], queryFn: adminApi.roles });
  return (
    <Card title={t("员工账号")} extra={<PassportLink href={href}>{t("去 Passport 管理成员")}</PassportLink>}>
      <PassportReadOnlyNotice />
      <Table<AccountItem>
        rowKey="accountId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 430px)" }}
        loading={accounts.isPending}
        dataSource={accounts.data?.items}
        pagination={{ current: page, pageSize: 20, total: accounts.data?.total, onChange: setPage, showTotal: (n) => t("共 {{count}} 人", { count: n }) }}
        columns={[
          { title: t("姓名"), dataIndex: "name" },
          { title: t("登录邮箱"), dataIndex: "loginEmail" },
          { title: t("状态"), render: (_, a) => (a.status === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>) },
          { title: t("角色"), render: (_, a) => staffRoleNames(a.roles, roles.data).map((n) => <Tag key={n}>{n}</Tag>) },
          { title: t("最近登录"), dataIndex: "lastLoginAt", render: time },
        ]}
      />
    </Card>
  );
}

/** 重置密码与 TOTP：确认后显示一次性初始密码。 */
function useResetCredentials(onDone: () => void) {
  const { message, modal } = App.useApp();
  const [issued, setIssued] = useState<CreatedAccount & { email?: string }>();
  const fail = (e: unknown) => void message.error(staffAdminErrorMessage(e, t("操作失败")));
  const confirm = (a: AccountItem) =>
    modal.confirm({
      title: t("重置 {{name}} 的密码与 TOTP？", { name: a.name }),
      content: t("员工须用新的初始密码登录并重新绑定验证器。"),
      onOk: async () => {
        try {
          setIssued({ ...(await adminApi.reset(a.accountId!)), email: a.loginEmail });
          onDone();
        } catch (e) {
          fail(e);
        }
      },
    });
  return { issued, setIssued, confirm, fail };
}

function IssuedPasswordModal({ issued, onClose }: { issued?: CreatedAccount & { email?: string }; onClose: () => void }) {
  return (
    <Modal title={t("初始密码（只显示一次）")} open={!!issued} onOk={onClose} onCancel={onClose} cancelButtonProps={{ style: { display: "none" } }}>
      <Typography.Paragraph>
        {t("请通过安全渠道把初始密码交给")}{" "}{issued?.email}{t("。员工首次登录须绑定验证器并修改密码。")}</Typography.Paragraph>
      <Typography.Text code copyable>{issued?.initialPassword}</Typography.Text>
    </Modal>
  );
}

/** PASSPORT 模式下的应急账号（break_glass = 1）：只列出并允许重置凭证（重置会清除其全部会话，并通知安全邮箱）。 */
function BreakGlassAccounts() {
  const qc = useQueryClient();
  const list = useQuery({ queryKey: ["admin-break-glass-accounts"], queryFn: adminApi.breakGlassAccounts });
  const { issued, setIssued, confirm } = useResetCredentials(() => void qc.invalidateQueries({ queryKey: ["admin-break-glass-accounts"] }));
  return (
    <Card title={t("应急账号")}>
      <Typography.Paragraph type="secondary">
        {t("Passport 不可用时由保管人本地登录的账号。重置后旧会话立即失效，安全邮箱会收到通知；把初始密码当面交给保管人，由其重新绑定验证器。")}
      </Typography.Paragraph>
      <Table<AccountItem>
        rowKey="accountId"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: t("姓名"), dataIndex: "name" },
          { title: t("邮箱"), dataIndex: "loginEmail" },
          { title: t("角色"), render: (_, a) => a.roles?.map((r) => <Tag key={r.roleId}>{r.name}</Tag>) },
          { title: t("状态"), render: (_, a) => (a.status === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>) },
          { title: "TOTP", render: (_, a) => (a.mfaEnrolled ? t("已绑定") : t("待绑定")) },
          { title: t("操作"), render: (_, a) => <Button type="link" size="small" onClick={() => confirm(a)}>{t("重置")}</Button> },
        ]}
      />
      <IssuedPasswordModal issued={issued} onClose={() => setIssued(undefined)} />
    </Card>
  );
}

function LocalAccountsPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<AccountItem>();
  const accounts = useQuery({ queryKey: ["admin-accounts", page], queryFn: () => adminApi.accounts(page, 20) });
  const roles = useQuery({ queryKey: ["admin-roles"], queryFn: adminApi.roles });
  const roleOptions = (roles.data ?? []).map((r) => ({ value: r.roleId!, label: r.name }));
  const refresh = () => qc.invalidateQueries({ queryKey: ["admin-accounts"] });
  const reset = useResetCredentials(() => void refresh());
  const { issued, setIssued, fail } = reset;

  const act = useMutation({ mutationFn: (f: () => Promise<unknown>) => f(), onSuccess: refresh, onError: fail });

  return (
    <Card title={t("员工账号")} extra={<Button type="primary" onClick={() => setCreating(true)}>{t("新建员工")}</Button>}>
      <Table<AccountItem>
        rowKey="accountId"
        loading={accounts.isPending}
        dataSource={accounts.data?.items}
        pagination={{ current: page, pageSize: 20, total: accounts.data?.total, onChange: setPage }}
        columns={[
          { title: t("姓名"), dataIndex: "name" },
          { title: t("邮箱"), dataIndex: "loginEmail" },
          { title: t("角色"), render: (_, a) => a.roles?.map((r) => <Tag key={r.roleId}>{r.name}</Tag>) },
          { title: t("状态"), render: (_, a) => (a.status === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>) },
          { title: "TOTP", render: (_, a) => (a.mfaEnrolled ? t("已绑定") : t("待绑定")) },
          {
            title: t("操作"),
            render: (_, a) => (
              <Space>
                <Button type="link" size="small" onClick={() => setEditing(a)}>{t("角色")}</Button>
                {a.status === "ACTIVE" ? (
                  <Popconfirm title={t("停用该员工？停用后无法登录后台，可再启用。")} onConfirm={() => act.mutate(() => adminApi.disable(a.accountId!))}>
                    <Button type="link" size="small" danger>{t("停用")}</Button>
                  </Popconfirm>
                ) : (
                  <Button type="link" size="small" onClick={() => act.mutateAsync(() => adminApi.enable(a.accountId!))}>{t("启用")}</Button>
                )}
                <Button type="link" size="small" onClick={() => reset.confirm(a)}>
                  {t("重置")}</Button>
              </Space>
            ),
          },
        ]}
      />

      <Modal title={t("新建员工")} open={creating} onCancel={() => setCreating(false)} footer={null} destroyOnHidden>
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
          <Form.Item label={t("邮箱")} name="loginEmail" rules={[{ required: true, type: "email" }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("姓名")} name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("角色")} name="roleIds">
            <Select mode="multiple" options={roleOptions} aria-label={t("角色")} />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("创建")}</Button>
        </Form>
      </Modal>

      <Modal title={t("设置角色：{{value}}", { value: editing?.name ?? "" })} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form
          layout="vertical"
          initialValues={{ roleIds: editing?.roles?.map((r) => r.roleId) }}
          onFinish={async (v: { roleIds?: string[] }) => {
            try {
              await adminApi.assignRoles(editing!.accountId!, v.roleIds ?? []);
              setEditing(undefined);
              message.success(t("已保存，该员工需重新登录"));
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("角色")} name="roleIds">
            <Select mode="multiple" options={roleOptions} aria-label={t("角色")} />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>

      <IssuedPasswordModal issued={issued} onClose={() => setIssued(undefined)} />
    </Card>
  );
}
