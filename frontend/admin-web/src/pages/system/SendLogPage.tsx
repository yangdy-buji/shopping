import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Select, Table, Tabs, Tag } from "antd";
import { useState } from "react";
import { notifyApi, type NotifyBroadcastItem, type NotifySendLogItem } from "./opsApi";
import { t } from "../../i18n";

const STATUS: Record<string, { label: string; color: string }> = {
  PENDING: { label: t("发送中 / 等待重投"), color: "processing" },
  SENT: { label: t("已发送"), color: "green" },
  DELIVERED: { label: t("已送达"), color: "green" },
  BOUNCED: { label: t("退信"), color: "red" },
  FAILED: { label: t("失败"), color: "red" },
  SUPPRESSED: { label: t("已拦截"), color: "orange" },
};
const time = (v?: string | null) => (v ? new Date(v).toLocaleString("zh-CN") : "—");

type Query = { email?: string; recipientId?: string; messageNo?: string; eventId?: string; templateCode?: string; status?: string };

function LogTab() {
  const { message } = App.useApp();
  const [query, setQuery] = useState<Record<string, string>>();
  const [page, setPage] = useState(1);
  const result = useQuery({
    queryKey: ["notify-send-log", query, page],
    queryFn: () => notifyApi.searchLog(query!, page),
    enabled: !!query,
    retry: false,
  });
  const search = (v: Query) => {
    const q = Object.fromEntries(Object.entries(v).filter(([, x]) => typeof x === "string" && x.trim()).map(([k, x]) => [k, (x as string).trim()]));
    if (!q.email && !q.recipientId && !q.messageNo && !q.eventId && !q.templateCode) {
      message.warning(t("至少填一个：邮箱、收件人、消息号、事件号或模板"));
      return;
    }
    setPage(1);
    setQuery(q);
  };
  return (
    <>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message={t("客诉排查用：日志不存正文与明文地址，按邮箱查时服务端取哈希比对；每次查询记审计。")}
      />
      <Form layout="inline" onFinish={search} style={{ rowGap: 8, marginBottom: 12 }}>
        <Form.Item name="email" label={t("邮箱")}>
          <Input allowClear style={{ width: 220 }} />
        </Form.Item>
        <Form.Item name="recipientId" label={t("收件人 id")}>
          <Input allowClear style={{ width: 140 }} />
        </Form.Item>
        <Form.Item name="templateCode" label={t("模板")}>
          <Input allowClear style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="messageNo" label={t("消息号")}>
          <Input allowClear style={{ width: 160 }} />
        </Form.Item>
        <Form.Item name="eventId" label={t("事件号")}>
          <Input allowClear style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="status" label={t("状态")}>
          <Select allowClear style={{ width: 140 }} options={Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))} />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {t("查询")}</Button>
      </Form>
      {result.isError && <Alert type="error" showIcon message={errorMessage(result.error, t("查询失败"))} style={{ marginBottom: 12 }} />}
      <Table<NotifySendLogItem>
        rowKey="messageNo"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
        loading={result.isFetching}
        dataSource={result.data?.items}
        pagination={{ current: page, pageSize: 20, total: result.data?.total, showTotal: (n) => t("共 {{n}} 条", { n }), onChange: setPage }}
        columns={[
          { title: t("时间"), dataIndex: "createdAt", render: time },
          { title: t("消息号"), dataIndex: "messageNo", render: (v: string) => <code>{v}</code> },
          { title: t("模板"), render: (_, r) => <code>{`${r.templateCode} v${r.templateVersion} ${r.templateLocale ?? ""}`}</code> },
          { title: t("渠道"), dataIndex: "channel" },
          { title: t("收件人"), render: (_, r) => `${r.recipientType} ${r.recipientId}` },
          { title: t("地址哈希"), dataIndex: "addressHashPrefix", render: (v: string) => <code>{v}…</code> },
          { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag> },
          { title: t("原因"), dataIndex: "errorCode" },
          { title: t("重试"), dataIndex: "retryCount" },
          { title: t("事件号"), dataIndex: "eventId", render: (v: string) => <code style={{ fontSize: 11 }}>{v}</code> },
        ]}
      />
    </>
  );
}

function BroadcastTab() {
  const list = useQuery({ queryKey: ["notify-broadcasts"], queryFn: notifyApi.broadcasts, refetchInterval: 30_000 });
  return (
    <Table<NotifyBroadcastItem>
      rowKey="id"
      size="small"
      loading={list.isPending}
      dataSource={list.data}
      pagination={false}
      columns={[
        { title: t("登记时间"), dataIndex: "createdAt", render: time },
        { title: t("政策页"), dataIndex: "slug", render: (s: string, r) => <code>{`/policies/${s} v${r.versionNo}`}</code> },
        { title: t("生效日"), dataIndex: "effectiveAt", render: time },
        { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={s === "DONE" ? "green" : "processing"}>{s === "DONE" ? t("已完成") : t("发送中")}</Tag> },
        { title: t("已发"), dataIndex: "sentCount" },
        { title: t("失败"), dataIndex: "failedCount" },
        { title: t("最近推进"), dataIndex: "updatedAt", render: time },
      ]}
    />
  );
}

/** 内容与通知 / 发送日志（管理后台 #15，变更 iteration-5 #530；权限 notification:log）：逐封记录与政策重大变更的分批告知进度。 */
export function SendLogPage() {
  return (
    <Card title={t("发送日志")}>
      <Tabs
        items={[
          { key: "log", label: t("发送记录"), children: <LogTab /> },
          { key: "broadcast", label: t("分批告知"), children: <BroadcastTab /> },
        ]}
      />
    </Card>
  );
}
