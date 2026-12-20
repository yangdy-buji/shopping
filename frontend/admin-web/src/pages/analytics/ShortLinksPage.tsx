import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Popconfirm, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { analyticsApi, type CreateShortLink, type ShortLink } from "./analyticsApi";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

/** 新建短链：目标只能是本站买家站页面（否则后端 ANA_TARGET_NOT_ALLOWED）；UTM 四项拼到跳转地址。 */
function CreateModal({ open, onClose, onDone }: { open: boolean; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<CreateShortLink>();
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    const v = await form.validateFields();
    setBusy(true);
    try {
      await analyticsApi.createShortLink(v);
      message.success(t("已创建"));
      form.resetFields();
      onDone();
    } catch (e) {
      message.error(errorMessage(e, t("创建失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open={open} title={t("新建短链")} okText={t("创建")} okButtonProps={{ loading: busy }} onOk={submit} onCancel={onClose} destroyOnHidden>
      <Form form={form} layout="vertical">
        <Form.Item name="targetUrl" label={t("目标地址（本站页面）")} rules={[{ required: true, message: t("请填写目标地址") }]}>
          <Input placeholder="https://www.vsgoods.com/p/..." />
        </Form.Item>
        <Form.Item name="utmSource" label="utm_source">
          <Input placeholder="instagram" />
        </Form.Item>
        <Form.Item name="utmMedium" label="utm_medium">
          <Input placeholder="social" />
        </Form.Item>
        <Form.Item name="utmCampaign" label="utm_campaign">
          <Input placeholder="bf2026_kitchen" />
        </Form.Item>
        <Form.Item name="utmContent" label="utm_content">
          <Input placeholder="pv_8f3a2c" />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/**
 * 营销 / 短链（平台 SPI 计划 K1 接口、K3 页面；引流页「来源归因」2）：列出短链、累计真人与机器人点击、复制对外链接、新建与停用（analytics:link）。
 */
export function ShortLinksPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canManage = perms.has("*") || perms.has("analytics:link");
  const [creating, setCreating] = useState(false);
  const links = useQuery({ meta: { silentError: true }, queryKey: ["analytics-short-links"], queryFn: analyticsApi.shortLinks });
  const refresh = () => qc.invalidateQueries({ queryKey: ["analytics-short-links"] });
  const disable = async (l: ShortLink) => {
    try {
      await analyticsApi.disableShortLink(l.id ?? "");
      message.success(t("已停用"));
      void refresh();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };
  return (
    <Card
      title={t("短链")}
      extra={
        canManage && (
          <Button type="primary" onClick={() => setCreating(true)}>
            {t("新建短链")}
          </Button>
        )
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <Typography.Text type="secondary">{t("点击按真人计数，链接预览与爬虫计入机器人点击。停用后链接跳转到首页、不再计点击。")}</Typography.Text>
        <FeatureOffNotice
          items={[{ flags: ["analytics.shortlink"], message: t("短链点击统计未开启（开关 analytics.shortlink）：链接照常跳转，但不计点击") }]}
        />
        {links.error && <Alert type="error" showIcon message={errorMessage(links.error, t("加载失败"))} />}
        <Table<ShortLink>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          rowKey="id"
          loading={links.isLoading}
          dataSource={links.data ?? []}
          pagination={{ pageSize: 50, showSizeChanger: true, showTotal: (n) => t("共 {{n}} 条", { n }) }}
          scroll={{ x: "max-content", y: "calc(100vh - 380px)" }}
          columns={[
            {
              title: t("短链"),
              render: (_, l) => (
                <Typography.Text copyable={{ text: l.shortUrl }} code>
                  {l.code}
                </Typography.Text>
              ),
            },
            { title: t("目标地址"), dataIndex: "targetUrl", ellipsis: true },
            { title: "utm_source", render: (_, l) => l.utmSource ?? "-" },
            { title: "utm_campaign", render: (_, l) => l.utmCampaign ?? "-" },
            { title: "utm_content", render: (_, l) => l.utmContent ?? "-" },
            { title: t("点击"), dataIndex: "clicks", align: "right" as const },
            { title: t("机器人点击"), dataIndex: "botClicks", align: "right" as const },
            {
              title: t("状态"),
              render: (_, l) => (l.status === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>),
            },
            { title: t("创建时间"), render: (_, l) => time(l.createdAt) },
            {
              title: t("操作"),
              render: (_, l) =>
                canManage && l.status === "ACTIVE" ? (
                  <Popconfirm title={t("停用后链接跳转到首页，确定停用？")} onConfirm={() => disable(l)}>
                    <Button type="link" size="small" danger>
                      {t("停用")}
                    </Button>
                  </Popconfirm>
                ) : (
                  <Typography.Text type="secondary">—</Typography.Text>
                ),
            },
          ]}
        />
        <CreateModal
          open={creating}
          onClose={() => setCreating(false)}
          onDone={() => {
            setCreating(false);
            void refresh();
          }}
        />
      </Space>
    </Card>
  );
}
