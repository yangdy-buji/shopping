import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Col, Descriptions, Popconfirm, Row, Space, Statistic, Tag } from "antd";
import { useParams } from "react-router";
import { NOTICE_STATUS, RECALL_STATUS, REMEDY, recallApi, type RecallDetail } from "./recallApi";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

/** 召回单详情与进度看板：触达数（交易）、申请数与完成数（售后）。 */
export function RecallDetailPage() {
  const { recallNo = "" } = useParams();
  const { message } = App.useApp();
  const qc = useQueryClient();
  const detail = useQuery({
    queryKey: ["recall", recallNo],
    queryFn: () => recallApi.detail(recallNo),
  });
  const refresh = (d: RecallDetail) => qc.setQueryData(["recall", recallNo], d);
  const advance = useMutation({
    mutationFn: () => recallApi.advance(recallNo),
    onSuccess: (d) => {
      refresh(d);
      message.success(t("已推进一轮"));
    },
    onError: (e) => void message.error(errorMessage(e, t("推进失败"))),
  });
  const close = useMutation({
    mutationFn: () => recallApi.close(recallNo, detail.data?.recall?.version ?? 0),
    onSuccess: () => {
      message.success(t("召回已结束"));
      qc.invalidateQueries({ queryKey: ["recall", recallNo] });
    },
    onError: (e) => void message.error(errorMessage(e, t("结束召回失败"))),
  });
  const r = detail.data?.recall;
  const p = detail.data?.progress;
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Card
        loading={detail.isPending}
        title={t("召回单 {{recallNo}}", { recallNo })}
        extra={
          <Space>
            <Button loading={advance.isPending} onClick={() => advance.mutate()}>
              {t("立即推进触达")}</Button>
            {r?.status === "OPEN" ? (
              <Popconfirm title={t("结束后公告标注已结束，已开放的召回售后仍可申请。确定结束？")} onConfirm={() => close.mutate()}>
                <Button danger loading={close.isPending}>
                  {t("结束召回")}</Button>
              </Popconfirm>
            ) : null}
          </Space>
        }
      >
        {r ? (
          <Descriptions column={2} size="small">
            <Descriptions.Item label={t("标题")}>{r.title}</Descriptions.Item>
            <Descriptions.Item label={t("状态")}>
              <Tag color={RECALL_STATUS[r.status ?? ""]?.color}>{RECALL_STATUS[r.status ?? ""]?.label ?? r.status}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label={t("补救方式")}>{REMEDY[r.remedy ?? ""] ?? r.remedy}</Descriptions.Item>
            <Descriptions.Item label={t("CPSC 编号")}>{r.cpscRef || "—"}</Descriptions.Item>
            <Descriptions.Item label={t("危害")} span={2}>
              {r.hazard}
            </Descriptions.Item>
            <Descriptions.Item label={t("涉及产品")} span={2}>
              {(r.products ?? []).map((x) => `${x.title}（${x.productId}）`).join("；") || "—"}
            </Descriptions.Item>
            <Descriptions.Item label={t("指定商品")} span={2}>
              {(r.offerIds ?? []).join("、") || "—"}
            </Descriptions.Item>
            <Descriptions.Item label={t("外部公告")}>
              {r.noticeUrl ? (
                <a href={r.noticeUrl} target="_blank" rel="noreferrer">
                  {r.noticeUrl}
                </a>
              ) : (
                "—"
              )}
            </Descriptions.Item>
            <Descriptions.Item label={t("买家公告页（买家站）")}>
              <code>/recalls/{r.recallNo}</code>
            </Descriptions.Item>
            <Descriptions.Item label={t("公告正文")} span={2}>
              <div style={{ whiteSpace: "pre-wrap" }}>{r.noticeText}</div>
            </Descriptions.Item>
          </Descriptions>
        ) : null}
      </Card>
      <Card title={t("召回进度")} loading={detail.isPending}>
        {p ? (
          <>
            <p>
              {t("触达状态：")}{NOTICE_STATUS[p.noticeStatus ?? ""] ?? p.noticeStatus}
              {t("（第")}{" "}{p.scanRound} {" "}{t("轮")}{p.rescanAt ? t("，补扫时间 {{value}}", { value: formatSiteTime(p.rescanAt) }) : ""}）
            </p>
            <Row gutter={16}>
              <Col span={6}>
                <Statistic title={t("触达数（买家）")} value={p.reachedBuyers ?? 0} />
              </Col>
              <Col span={6}>
                <Statistic title={t("已通知子单")} value={p.notifiedOrders ?? 0} suffix={`/ ${p.affectedOrders ?? 0}`} />
              </Col>
              <Col span={6}>
                <Statistic title={t("申请数")} value={p.claimedLines ?? 0} suffix={t("/ {{value}} 可申请", { value: p.eligibleLines ?? 0 })} />
              </Col>
              <Col span={6}>
                <Statistic title={t("完成数")} value={p.completedLines ?? 0} />
              </Col>
            </Row>
            <Row gutter={16} style={{ marginTop: 16 }}>
              <Col span={6}>
                <Statistic title={t("未发货自动退款行")} value={p.autoRefundLines ?? 0} />
              </Col>
              <Col span={6}>
                <Statistic title={t("涉及订单行")} value={p.affectedLines ?? 0} />
              </Col>
              <Col span={6}>
                <Statistic title={t("关闭的待支付订单")} value={p.closedUnpaidOrders ?? 0} />
              </Col>
            </Row>
          </>
        ) : null}
      </Card>
    </Space>
  );
}
