import { currencySymbol, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, InputNumber, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { type Campaign, growthApi } from "./growthApi";
import { time } from "./labels";

type FormValues = { code: string; name: string; budget?: number | null; status: string };

/**
 * 营销与导购 / 引流活动（平台 SPI 计划 G2）：活动编码即 utm_campaign（3–40 位小写字母、数字或下划线，如 bf2026_kitchen），建后不能改。
 * 券规则（渠道券码）在 G4 接入。
 */
export function CampaignsPage() {
  const sym = currencySymbol(useChinaSite());
  const qc = useQueryClient();
  const { message } = App.useApp();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canEdit = perms.has("*") || perms.has("growth:edit");
  const status = useQuery({ queryKey: ["growth-status"], queryFn: growthApi.status });
  const list = useQuery({ queryKey: ["growth-campaigns"], queryFn: growthApi.campaigns });
  const [editing, setEditing] = useState<Campaign | "new" | null>(null);
  const [form] = Form.useForm<FormValues>();
  const enabled = status.data?.enabled ?? false;
  const open = (c: Campaign | "new") => {
    setEditing(c);
    form.setFieldsValue(
      c === "new"
        ? { code: "", name: "", budget: null, status: "ACTIVE" }
        : { code: c.code, name: c.name, budget: c.budget ?? null, status: c.status },
    );
  };
  const save = async () => {
    const v = await form.validateFields();
    const body = { code: v.code, name: v.name, budget: v.budget ?? undefined, status: v.status };
    try {
      if (editing === "new") await growthApi.createCampaign(body);
      else if (editing) await growthApi.updateCampaign(editing.campaignId, { ...body, version: editing.version });
      setEditing(null);
      await qc.invalidateQueries({ queryKey: ["growth-campaigns"] });
      message.success(t("已保存"));
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };
  return (
    <Card
      title={t("引流活动")}
      extra={
        canEdit ? (
          <Button type="primary" disabled={!enabled} onClick={() => open("new")}>
            {t("新建活动")}
          </Button>
        ) : null
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {status.data && !enabled ? (
          <Alert type="info" showIcon message={t("社媒帖子功能未开启（开关 growth.enabled），当前只读。")} />
        ) : null}
        <Table<Campaign>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 324px)" }}
          rowKey="campaignId"
          loading={list.isLoading}
          dataSource={list.data ?? []}
          pagination={false}
          columns={[
            { title: t("编码（utm_campaign）"), dataIndex: "code" },
            { title: t("名称"), dataIndex: "name" },
            { title: t("预算"), dataIndex: "budget", render: (b?: number) => (b == null ? "-" : `${sym}${b}`) },
            {
              title: t("状态"),
              dataIndex: "status",
              render: (s: string) => <Tag color={s === "ACTIVE" ? "green" : "default"}>{s === "ACTIVE" ? t("进行中") : t("已结束")}</Tag>,
            },
            { title: t("更新时间"), dataIndex: "updatedAt", render: time },
            {
              title: t("操作"),
              key: "op",
              render: (_, r) =>
                canEdit ? (
                  <Button type="link" size="small" disabled={!enabled} onClick={() => open(r)}>
                    {t("修改")}
                  </Button>
                ) : (
                  "—"
                ),
            },
          ]}
        />
        <Modal open={editing !== null} title={editing === "new" ? t("新建活动") : t("修改活动")} onCancel={() => setEditing(null)} onOk={save} destroyOnHidden>
          <Form form={form} layout="vertical">
            <Form.Item
              name="code"
              label={t("编码（utm_campaign）")}
              rules={[{ required: true, pattern: /^[a-z0-9_]{3,40}$/, message: t("3–40 位小写字母、数字或下划线，如 bf2026_kitchen") }]}
            >
              <Input disabled={editing !== "new"} maxLength={40} />
            </Form.Item>
            <Form.Item name="name" label={t("名称")} rules={[{ required: true, message: t("请填写名称") }]}>
              <Input maxLength={128} />
            </Form.Item>
            <Form.Item name="budget" label={t("预算（美元）")}>
              <InputNumber min={0} precision={2} />
            </Form.Item>
            <Form.Item name="status" label={t("状态")}>
              <Select
                options={[
                  { value: "ACTIVE", label: t("进行中") },
                  { value: "ENDED", label: t("已结束") },
                ]}
              />
            </Form.Item>
          </Form>
        </Modal>
      </Space>
    </Card>
  );
}
