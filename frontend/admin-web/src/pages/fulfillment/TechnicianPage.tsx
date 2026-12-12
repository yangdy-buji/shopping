import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import {
  Alert,
  App,
  Card,
  Empty,
  Space,
  Tag,
} from "antd";
import { Button } from "../../ui/async";
import dayjs from "dayjs";
import { useState } from "react";
import { serviceAdminApi, WORK_ORDER_STATUS, type SvcWorkOrder } from "./serviceApi";
import { t as tr } from "../../i18n";
import { ProofUpload } from "./WorkOrdersPage";

/** 技师工作台（从 ServicePages 拆出）。 */
/** 一张工单的技师操作：凭证按工单签发，状态放在卡片里，不能串到别的工单。 */
export function TechnicianCard({ w, run }: { w: SvcWorkOrder; run: (fn: () => Promise<unknown>) => Promise<void> }) {
  const no = w.workOrderNo ?? "";
  const [fileKey, setFileKey] = useState("");
  const [signature, setSignature] = useState("");
  return (
    <Card size="small" title={`${w.windowCode ?? ""} ${w.title ?? ""}`} extra={<Tag>{WORK_ORDER_STATUS[w.status ?? ""]}</Tag>}>
      <Space direction="vertical" style={{ width: "100%" }}>
        {w.status === "DISPATCHED" && (
          <Button type="primary" onClick={() => run(() => serviceAdminApi.techStart(no))}>
            {tr("开工")}</Button>
        )}
        {(w.status === "DISPATCHED" || w.status === "IN_PROGRESS") && (
          <ProofUpload label={tr("现场照片或完工照片")} value={fileKey} upload={(f) => serviceAdminApi.techUploadProof(no, f)} onChange={setFileKey} />
        )}
        {w.status === "IN_PROGRESS" && (
          <>
            <ProofUpload label={tr("买家签字照片")} value={signature} upload={(f) => serviceAdminApi.techUploadProof(no, f)} onChange={setSignature} />
            <Button
              type="primary"
              disabled={!fileKey || !signature}
              onClick={() =>
                run(async () => {
                  await serviceAdminApi.techProof(no, "AFTER_PHOTO", fileKey);
                  await serviceAdminApi.techProof(no, "SIGNATURE", signature);
                  await serviceAdminApi.techComplete(no);
                })
              }
            >
              {tr("完工")}</Button>
          </>
        )}
        {(w.status === "DISPATCHED" || w.status === "IN_PROGRESS") && (
          <Space>
            <Button onClick={() => run(() => serviceAdminApi.techException(no, "BUYER_NO_SHOW", []))}>{tr("客户不在")}</Button>
            <Button danger disabled={!fileKey} onClick={() => run(() => serviceAdminApi.techException(no, "SITE_NOT_READY", [fileKey]))}>
              {tr("不具备安装条件")}</Button>
          </Space>
        )}
      </Space>
    </Card>
  );
}

/** 技师端（页面 36 手机适配）：今日工单、开工、上传凭证、完工、上报爽约或现场不具备条件。 */
export function TechnicianPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const list = useQuery({ meta: { silentError: true }, queryKey: ["my-work-orders"], queryFn: () => serviceAdminApi.myWorkOrders(dayjs().format("YYYY-MM-DD")) });

  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn();
      message.success(tr("已提交"));
      await qc.invalidateQueries({ queryKey: ["my-work-orders"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  return (
    <Card title={tr("技师工单（今天 {{day}}）", { day: dayjs().format("YYYY-MM-DD") })} loading={list.isPending}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {/* 取数失败不能显示成“今天没有工单”：账号没绑定技师时后端是 404，其余错误原样提示（功能验证 #397） */}
        {list.error ? (
          <Alert
            type="warning"
            showIcon
            message={list.error instanceof ApiError && list.error.status === 404 ? tr("当前账号没有绑定服务技师") : errorMessage(list.error, tr("工单加载失败"))}
            description={list.error instanceof ApiError && list.error.status === 404 ? tr("本页供上门技师查看自己的当天工单；请管理员在“服务商管理”的技师信息里填写你的后台账号 ID。") : undefined}
          />
        ) : (
          (list.data ?? []).length === 0 && <Empty description={tr("今天没有工单")} />
        )}
        {(list.data ?? []).map((w) => (
          <TechnicianCard key={w.workOrderNo} w={w} run={run} />
        ))}
      </Space>
    </Card>
  );
}
