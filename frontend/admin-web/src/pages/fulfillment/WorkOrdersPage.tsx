import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  App,
  Card,
  Descriptions,
  Drawer,
  Input,
  Select,
  Space,
  Table,
  Tabs,
  Tag,
} from "antd";
import { Button } from "../../ui/async";
import { useRef, useState } from "react";
import { label } from "../../dict";
import {
  recordOptions,
  serviceAdminApi,
  serviceTypeText,
  WORK_ORDER_ACTION,
  WORK_ORDER_OPERATOR,
  WORK_ORDER_STATUS,
  type SvcWorkOrder,
} from "./serviceApi";
import { t as tr } from "../../i18n";

/** 服务工单页、工单抽屉与凭证上传（从 ServicePages 拆出）。 */
/** 服务工单（页面 36）：待派、超时未预约、异常、今日看板；手工派单与改派、代约、代录、提货。 */
export function WorkOrdersPage() {
  const [queue, setQueue] = useState("PENDING_DISPATCH");
  const [page, setPage] = useState(1);
  const [orderNo, setOrderNo] = useState("");
  const [current, setCurrent] = useState<string | null>(null);
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["work-orders", queue, page, orderNo],
    queryFn: () => serviceAdminApi.workOrders({ queue: queue === "ALL" ? undefined : queue, orderNo: orderNo || undefined, page }),
  });
  return (
    <Card
      title={tr("服务工单")}
      extra={<Input.Search aria-label={tr("订单号")} placeholder={tr("订单号")} allowClear onSearch={(v) => { setOrderNo(v); setPage(1); }} />}
    >
      <Tabs
        activeKey={queue}
        onChange={(k) => {
          setQueue(k);
          setPage(1);
        }}
        items={[
          { key: "PENDING_DISPATCH", label: tr("待派") },
          { key: "OVERDUE_SCHEDULE", label: tr("超时未预约") },
          { key: "EXCEPTION", label: tr("异常") },
          { key: "TODAY", label: tr("今日") },
          { key: "ALL", label: tr("全部") },
        ]}
      />
      <Table<SvcWorkOrder>
        rowKey="workOrderNo"
        loading={list.isLoading}
        dataSource={list.data?.items ?? []}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: Number(list.data?.total ?? 0), onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("工单号"), dataIndex: "workOrderNo" },
          { title: tr("订单号"), dataIndex: "orderNo" },
          { title: tr("服务"), dataIndex: "serviceType", render: (t) => serviceTypeText(t) },
          { title: tr("状态"), dataIndex: "status", render: (s) => <Tag>{WORK_ORDER_STATUS[s ?? ""] ?? s}</Tag> },
          { title: tr("预约"), render: (_, r) => (r.scheduledDate ? `${r.scheduledDate} ${r.windowCode ?? ""}` : "—") },
          { title: tr("服务方"), dataIndex: "providerName" },
          { title: tr("邮编"), dataIndex: "serviceZip" },
          { title: tr("暂停"), dataIndex: "onHold", render: (v) => (v ? <Tag color="orange">{tr("售后暂停")}</Tag> : null) },
          { title: tr("操作"), render: (_, r) => <Button onClick={() => setCurrent(r.workOrderNo ?? null)}>{tr("处理")}</Button> },
        ]}
      />
      {current && <WorkOrderDrawer no={current} row={list.data?.items?.find((x) => x.workOrderNo === current)} onClose={() => setCurrent(null)} />}
    </Card>
  );
}

export function WorkOrderDrawer({ no, row, onClose }: { no: string; row?: SvcWorkOrder; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const detail = useQuery({ queryKey: ["work-order", no], queryFn: () => serviceAdminApi.workOrder(no) });
  const providers = useQuery({ queryKey: ["svc-providers"], queryFn: serviceAdminApi.providers });
  const slots = useQuery({ queryKey: ["work-order-slots", no], queryFn: () => serviceAdminApi.slots(no) });
  const [providerId, setProviderId] = useState<string>();
  const [slotId, setSlotId] = useState<string>();
  const [status, setStatus] = useState<string>();
  const [fileKey, setFileKey] = useState("");
  const [remark, setRemark] = useState("");
  const w = detail.data?.workOrder;

  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn();
      message.success(tr("已处理"));
      await qc.invalidateQueries({ queryKey: ["work-order", no] });
      await qc.invalidateQueries({ queryKey: ["work-orders"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  return (
    <Drawer open width={720} title={tr("工单 {{no}}", { no })} onClose={onClose}>
      <Descriptions column={2} size="small" bordered>
        <Descriptions.Item label={tr("状态")}>{WORK_ORDER_STATUS[w?.status ?? ""] ?? w?.status}</Descriptions.Item>
        <Descriptions.Item label={tr("订单")}>{w?.orderNo}</Descriptions.Item>
        <Descriptions.Item label={tr("服务方")}>{w?.providerName ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("技师")}>{w?.technicianName ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("预约")}>{w?.scheduledDate ? `${w.scheduledDate} ${w.windowCode}` : "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("地址（派单后可见）")}>{detail.data?.addressLine ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("爽约 / 改约 / 改派")}>
          {detail.data?.noShowCount ?? 0} / {detail.data?.rescheduleCount ?? 0} / {detail.data?.reassignCount ?? 0}
        </Descriptions.Item>
        <Descriptions.Item label={tr("失败 / 取消原因")}>{w?.failReason ?? w?.cancelReason ?? "—"}</Descriptions.Item>
      </Descriptions>
      <Card size="small" title={tr("预约 / 改约（不受 24 小时限制）")} style={{ marginTop: 12 }}>
        <Space>
          <Select
            aria-label={tr("时段")}
            style={{ width: 320 }}
            value={slotId}
            onChange={setSlotId}
            options={(slots.data ?? []).map((s) => ({
              value: s.slotId,
              disabled: !s.available,
              label: `${s.date} ${s.windowCode} ${s.start}–${s.end}`,
            }))}
          />
          <Button disabled={!slotId} onClick={() => run(() => serviceAdminApi.schedule(no, slotId ?? ""))}>
            {tr("确认时段")}</Button>
        </Space>
      </Card>
      <Card size="small" title={tr("派单 / 改派")} style={{ marginTop: 12 }}>
        <Space>
          <Select
            aria-label={tr("服务方")}
            style={{ width: 240 }}
            showSearch
            optionFilterProp="label"
            value={providerId}
            onChange={setProviderId}
            options={(providers.data ?? []).map((p) => ({ value: p.id, label: p.name }))}
          />
          <Button disabled={!providerId} onClick={() => run(() => serviceAdminApi.dispatch(no, providerId ?? ""))}>
            {tr("派单")}</Button>
          {row?.deliveryNo && (
            <Button onClick={() => run(() => serviceAdminApi.pickup(row.deliveryNo ?? ""))}>{tr("代录到仓提货")}</Button>
          )}
        </Space>
      </Card>
      <Card size="small" title={tr("代录（开工、完工、爽约、失败）")} style={{ marginTop: 12 }}>
        <Space direction="vertical" style={{ width: "100%" }}>
          <Select
            aria-label={tr("结果")}
            style={{ width: 240 }}
            value={status}
            onChange={setStatus}
            options={recordOptions(w?.status)}
          />
          <ProofUpload label={tr("凭证照片（完工、现场不具备条件必填）")} value={fileKey} upload={(f) => serviceAdminApi.uploadProof(no, f)} onChange={setFileKey} />
          <Input aria-label={tr("备注")} placeholder={tr("备注")} value={remark} onChange={(e) => setRemark(e.target.value)} />
          <Button
            type="primary"
            disabled={!status}
            onClick={() =>
              run(() =>
                serviceAdminApi.record(no, {
                  status: status ?? "",
                  fileKeys: fileKey ? [fileKey] : [],
                  remark: remark || undefined,
                }),
              )
            }
          >
            {tr("提交")}</Button>
        </Space>
      </Card>
      <Table
        style={{ marginTop: 12 }}
        rowKey={(l) => `${l.action}-${l.at}`}
        size="small"
        pagination={false}
        dataSource={detail.data?.timeline ?? []}
        columns={[
          { title: tr("动作"), dataIndex: "action", render: (v?: string) => label(WORK_ORDER_ACTION, v) },
          { title: tr("状态"), dataIndex: "toStatus", render: (v?: string) => label(WORK_ORDER_STATUS, v) },
          { title: tr("操作人"), dataIndex: "operatorType", render: (v?: string) => label(WORK_ORDER_OPERATOR, v) },
          { title: tr("时间"), dataIndex: "at" },
          { title: tr("备注"), dataIndex: "remark" },
        ]}
      />
    </Drawer>
  );
}

/** 凭证照片：选择文件后由后端签发预签名上传、浏览器直传对象存储，回填文件键（变更 iteration-5 #283）。 */
export function ProofUpload({ label, value, upload, onChange }: { label: string; value: string; upload: (file: File) => Promise<string>; onChange: (key: string) => void }) {
  const { message } = App.useApp();
  const ref = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);

  const pick = async (file: File) => {
    setBusy(true);
    try {
      onChange(await upload(file));
    } catch (e) {
      message.error(errorMessage(e, tr("上传失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Space>
      <Button loading={busy} onClick={() => ref.current?.click()}>
        {value ? tr("{{label}}：已上传，重新选择", { label }) : tr("上传{{label}}", { label })}
      </Button>
      <input
        ref={ref}
        type="file"
        accept="image/jpeg,image/png,image/webp"
        capture="environment"
        hidden
        aria-label={label}
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) void pick(f);
          e.target.value = "";
        }}
      />
    </Space>
  );
}
