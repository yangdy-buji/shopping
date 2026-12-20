import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Empty, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { t as tr } from "../../i18n";
import { eventDeadLetterApi, type EventDeadLetterItem } from "./opsApi";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string | null) => (v ? <span style={{ whiteSpace: "nowrap" }}>{formatSiteTime(v)}</span> : "—");
/** 监听器 id、事件类型是带包名的全名：显示最后一段，完整名放悬浮提示。 */
const shortName = (v?: string) => {
  if (!v) return "—";
  const head = v.split("(")[0];
  const parts = head.split(".");
  return <code title={v}>{parts.slice(-2).join(".")}</code>;
};

/**
 * 定时任务 / 事件死信（变更 iteration-5 #822）：补投到上限被放弃的事件。排查监听器后逐条重投（放回事件发布登记，补投任务下一分钟投出）；
 * 不显示事件正文。
 */
export function EventDeadLettersTab() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const list = useQuery({ queryKey: ["system-event-dead-letters", page], queryFn: () => eventDeadLetterApi.list(page) });

  const requeue = (r: EventDeadLetterItem) =>
    modal.confirm({
      title: tr("重投这条事件？"),
      content: tr("事件会放回发布登记、尝试次数清零，补投任务下一分钟重新投给监听器。请先确认监听器的问题已经修复，否则约一天后会再次被放弃。"),
      onOk: async () => {
        try {
          await eventDeadLetterApi.requeue(r.id!);
          message.success(tr("已重投，补投任务下一分钟投出"));
        } catch (e) {
          message.error(errorMessage(e, tr("操作失败")));
        }
        qc.invalidateQueries({ queryKey: ["system-event-dead-letters"] });
      },
    });

  return (
    <>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message={tr("事件多次补投仍失败后会被放弃并列在这里，不再自动重试。先按监听器名查日志、修复原因，再点“重投”。这里不显示事件内容。")}
      />
      <Table<EventDeadLetterItem>
        rowKey="id"
        size="middle"
        scroll={{ x: 1000 }}
        loading={list.isPending}
        dataSource={list.data?.items}
        locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={tr("没有被放弃的事件。事件补投失败到上限后才会出现在这里。")} /> }}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("监听器"), dataIndex: "listenerId", minWidth: 220, render: shortName },
          { title: tr("事件类型"), dataIndex: "eventType", minWidth: 160, render: shortName },
          { title: tr("发布时间"), dataIndex: "publishedAt", width: 170, render: time },
          { title: tr("放弃时间"), dataIndex: "deadAt", width: 170, render: time },
          { title: tr("尝试次数"), dataIndex: "attempts", width: 90 },
          { title: tr("重投次数"), dataIndex: "requeuedCount", width: 90 },
          {
            title: tr("状态"),
            dataIndex: "requeuedAt",
            width: 110,
            render: (v?: string | null) =>
              v ? <Tag color="blue" title={formatSiteTime(v)}>{tr("已重投")}</Tag> : <Tag color="red">{tr("待处理")}</Tag>,
          },
          {
            title: tr("操作"),
            width: 90,
            fixed: "right",
            render: (_, r) =>
              r.requeuedAt ? (
                <Typography.Text type="secondary">—</Typography.Text>
              ) : (
                <Button type="link" size="small" onClick={() => requeue(r)} aria-label={tr("重投 {{id}}", { id: r.id })}>
                  {tr("重投")}
                </Button>
              ),
          },
        ]}
      />
    </>
  );
}
