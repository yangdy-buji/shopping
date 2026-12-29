import { useQuery } from "@tanstack/react-query";
import { Alert, Input, Select, Space, Switch, Table } from "antd";
import { useState } from "react";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { label, ROLE, STAFF_STATUS } from "../labels";
import { useSession } from "../session";
import { Button, Form, Modal } from "../ui/async";
import { PageTitle, required, requiredValue, Status, time, useSubmit } from "../ui/common";

type Staff = S["SellerStaffJson"];
const ROLE_HELP = [
  t("店长：全部功能"),
  t("商品运营：发布和管理商品"),
  t("客服：查看订单、处理售后"),
  t("仓库：查看订单、发货、设置运费"),
];

export function StaffPage() {
  const q = useQuery({ queryKey: ["staff"], queryFn: sellerApi.staff });
  const me = useSession().data;
  const [editing, setEditing] = useState<Staff | "new">();
  return (
    <>
      <PageTitle extra={<Button type="primary" onClick={() => setEditing("new")}>{t("邀请员工")}</Button>}>{t("员工")}</PageTitle>
      <Table<Staff>
        rowKey="staffId"
        loading={q.isFetching}
        dataSource={q.data ?? []}
        pagination={false}
        scroll={{ x: "max-content" }}
        columns={[
          { title: t("姓名"), dataIndex: "name" },
          { title: t("邮箱"), dataIndex: "email" },
          { title: t("角色"), dataIndex: "role", render: (v) => label(ROLE, v) },
          { title: t("状态"), dataIndex: "status", render: (v) => <Status text={label(STAFF_STATUS, v)} tone={v === "ACTIVE" ? "ok" : v === "INVITED" ? "todo" : undefined} /> },
          { title: t("最近登录"), dataIndex: "lastLoginAt", render: (v) => time(v) },
          { title: t("操作"), render: (_, r) => <Button type="link" onClick={() => setEditing(r)}>{t("修改")}</Button> },
        ]}
      />
      {editing && <StaffModal staff={editing === "new" ? undefined : editing} self={editing !== "new" && editing.staffId === me?.staffId} onClose={() => setEditing(undefined)} />}
    </>
  );
}

function StaffModal({ staff, self, onClose }: { staff?: Staff; self: boolean; onClose: () => void }) {
  const [form] = Form.useForm();
  const submit = useSubmit();
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const r = staff
      ? await submit(() => sellerApi.updateStaff(staff.staffId!, { name: v.name, role: v.role, enabled: v.enabled, expectedVersion: staff.version }), t("已保存"))
      : await submit(() => sellerApi.inviteStaff({ email: v.email, name: v.name, role: v.role }), t("邀请邮件已发出"));
    if (r) onClose();
  };
  return (
    <Modal open title={staff ? t("修改员工") : t("邀请员工")} okText={staff ? t("保存") : t("发送邀请")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ role: "SERVICE", ...staff, enabled: staff?.status !== "DISABLED" }}>
        {!staff && (
          <Form.Item name="email" label={t("邮箱")} rules={[required, { type: "email", message: t("邮箱格式不正确") }]}>
            <Input />
          </Form.Item>
        )}
        <Form.Item name="name" label={t("姓名")} rules={[required]}>
          <Input maxLength={64} />
        </Form.Item>
        <Form.Item name="role" label={t("角色")} rules={[requiredValue]} extra={<Space orientation="vertical" size={0}>{ROLE_HELP.map((h) => <span key={h}>{h}</span>)}</Space>}>
          <Select disabled={self} options={Object.entries(ROLE).map(([value, l]) => ({ value, label: l }))} />
        </Form.Item>
        {staff && (
          <Form.Item name="enabled" label={t("允许登录")} valuePropName="checked">
            <Switch disabled={self} />
          </Form.Item>
        )}
        {self && <Alert type="info" title={t("不能停用自己或改自己的角色")} />}
      </Form>
    </Modal>
  );
}
