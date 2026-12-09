import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Form, Input, InputNumber, Modal, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useNavigate, useParams } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { type BioEntry, growthApi } from "./growthApi";
import { platformLabel, time } from "./labels";

type CreateForm = { title: string; productId?: string; targetPath?: string; position?: number; endsAt?: string };

const fromLocal = (v?: string) => (v ? new Date(v).toISOString() : undefined);

/**
 * 营销与导购 / 社媒账号 / 主页链接（平台 SPI 计划 G4；引流页「来源归因 → 2. 短链」）：Instagram / TikTok 主页链接指向买家站 /bio，条目是追踪短链。
 * 帖子发布后自动置顶一条（过期自动下线）；也可手工添加指向商品或站内页面的链接。引用商品下架或无货时条目自动隐藏。
 */
export function BioPage({ accountId: fixedId }: { accountId?: string } = {}) {
  const params = useParams();
  const accountId = fixedId ?? params.accountId ?? "";
  const navigate = useNavigate();
  const { message } = App.useApp();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canEdit = perms.has("*") || perms.has("growth:edit");
  const status = useQuery({ queryKey: ["growth-status"], queryFn: () => growthApi.status() });
  const accounts = useQuery({ queryKey: ["growth-accounts"], queryFn: () => growthApi.accounts() });
  const list = useQuery({ queryKey: ["growth-bio", accountId], queryFn: () => growthApi.bioEntries(accountId), enabled: !!accountId });
  const [creating, setCreating] = useState(false);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<CreateForm>();
  const account = (accounts.data ?? []).find((a) => a.accountId === accountId);
  const enabled = status.data?.enabled ?? false;
  const create = async () => {
    const v = await form.validateFields();
    setBusy(true);
    try {
      await growthApi.createBio(accountId, {
        title: v.title,
        productId: v.productId || undefined,
        targetPath: v.targetPath || undefined,
        position: v.position,
        endsAt: fromLocal(v.endsAt),
      });
      setCreating(false);
      form.resetFields();
      message.success(t("已添加"));
      await list.refetch();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  const toggle = async (e: BioEntry) => {
    setBusy(true);
    try {
      await growthApi.updateBio(accountId, e.entryId, { version: e.version, status: e.status === "ACTIVE" ? "HIDDEN" : "ACTIVE" });
      await list.refetch();
    } catch (err) {
      message.error(errorMessage(err, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Card
      title={
        <>
          {t("主页链接")}
          {account ? ` · ${platformLabel(account.platform)} @${account.handle}` : ""}
        </>
      }
      extra={
        <Space>
          <Button onClick={() => navigate("/growth/accounts")}>{t("返回社媒账号")}</Button>
          {canEdit ? (
            <Button type="primary" disabled={!enabled} onClick={() => setCreating(true)}>
              {t("添加链接")}
            </Button>
          ) : null}
        </Space>
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {status.data && !status.data.bio ? (
          <Alert type="info" showIcon message={t("主页链接页未开启（开关 growth.bio）：买家站 /bio 暂不显示条目，帖子发布后也不会自动置顶。")} />
        ) : null}
        <Typography.Text type="secondary">
          {account ? t("买家站地址：/bio/{{handle}}（也可经 go. 短链站点访问）", { handle: account.handle }) : null}
        </Typography.Text>
        <Table<BioEntry>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 344px)" }}
          rowKey="entryId"
          loading={list.isLoading}
          dataSource={list.data ?? []}
          pagination={false}
          columns={[
            { title: t("位置"), dataIndex: "position" },
            { title: t("标题"), dataIndex: "title" },
            { title: t("短链"), dataIndex: "shortUrl", render: (u: string) => <Typography.Text copyable>{u}</Typography.Text> },
            { title: t("来源"), dataIndex: "source", render: (s: string) => (s === "AUTO" ? t("发布后自动置顶") : t("手工添加")) },
            { title: t("开始"), dataIndex: "startsAt", render: time },
            { title: t("下线时间"), dataIndex: "endsAt", render: (v?: string | null) => (v ? time(v) : t("不过期")) },
            {
              title: t("展示中"),
              dataIndex: "visible",
              render: (v: boolean, r) => (v ? <Tag color="green">{t("展示中")}</Tag> : <Tag>{r.status === "HIDDEN" ? t("已隐藏") : t("未展示")}</Tag>),
            },
            {
              title: t("操作"),
              key: "op",
              render: (_, r) =>
                canEdit ? (
                  <Button size="small" disabled={!enabled || busy} onClick={() => toggle(r)}>
                    {r.status === "ACTIVE" ? t("隐藏") : t("启用")}
                  </Button>
                ) : null,
            },
          ]}
        />
        <Modal open={creating} title={t("添加链接")} onCancel={() => setCreating(false)} onOk={create} confirmLoading={busy} destroyOnHidden>
          <Form form={form} layout="vertical" initialValues={{ position: 100 }}>
            <Form.Item name="title" label={t("标题")} rules={[{ required: true, message: t("请填写标题") }]}>
              <Input maxLength={120} />
            </Form.Item>
            <Form.Item name="productId" label={t("商品 ID（填了且不填路径时指向商品页）")}>
              <Input />
            </Form.Item>
            <Form.Item name="targetPath" label={t("站内路径（以 / 开头，例如 /c/kitchen）")}>
              <Input />
            </Form.Item>
            <Form.Item name="position" label={t("位置（小在前）")}>
              <InputNumber min={0} max={10000} />
            </Form.Item>
            <Form.Item name="endsAt" label={t("下线时间（可空）")}>
              <input aria-label={t("下线时间")} type="datetime-local" />
            </Form.Item>
          </Form>
        </Modal>
      </Space>
    </Card>
  );
}
