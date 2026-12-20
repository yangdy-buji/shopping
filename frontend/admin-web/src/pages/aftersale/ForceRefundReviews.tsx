import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Input, Modal, Segmented, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { AFS_REASON, AFS_TYPE, FORCE_REVIEW_STATUS, aftersaleAdminApi, fmt, label, type AfsForceRefundReview } from "./aftersaleApi";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

/**
 * 强制退款双人复核（迭代 4 #123；管理后台 #11“支持买家时强制退款，超过 $500 双人复核”、#16“复核人不得为发起人”）：
 * 同一订单强制退款累计超过阈值时只登记待复核；另一名有 aftersale:force_refund 的员工在这里通过（执行退款）或驳回。
 * 本人发起的记录不可复核（reviewable 由后端给出，后端同样拒绝）。
 */
export function ForceRefundReviews() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [status, setStatus] = useState("PENDING");
  const [acting, setActing] = useState<{
    review: AfsForceRefundReview;
    approved: boolean;
  }>();
  const [remark, setRemark] = useState("");
  const list = useQuery({
    queryKey: ["force-refund-reviews", status],
    queryFn: () => aftersaleAdminApi.forceRefundReviews(status),
  });

  const submit = async () => {
    if (!acting) return;
    try {
      const r = await aftersaleAdminApi.reviewForceRefund(acting.review.reviewNo ?? "", acting.approved, remark || undefined);
      message.success(acting.approved ? t("已通过，售后单 {{value}}", { value: r.aftersaleNo ?? "" }) : t("已驳回"));
      setActing(undefined);
      setRemark("");
      await qc.invalidateQueries({ queryKey: ["force-refund-reviews"] });
      await qc.invalidateQueries({ queryKey: ["aftersales"] });
    } catch (e) {
      message.error(errorMessage(e, t("复核失败")));
    }
  };

  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Segmented
        aria-label={t("复核状态")}
        value={status}
        onChange={(v) => setStatus(String(v))}
        options={Object.entries(FORCE_REVIEW_STATUS).map(([value, s]) => ({
          value,
          label: s.label,
        }))}
      />
      <Table<AfsForceRefundReview>
        rowKey="reviewNo"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: t("复核单号"), dataIndex: "reviewNo" },
          { title: t("子单号"), dataIndex: "orderNo" },
          {
            title: t("类型"),
            dataIndex: "type",
            render: (v: string) => AFS_TYPE[v] ?? v,
          },
          { title: t("本次金额"), dataIndex: "amount", render: fmt },
          {
            title: t("订单已强制退款"),
            dataIndex: "orderForcedTotal",
            render: (v: AfsForceRefundReview["orderForcedTotal"], r) => t("{{fmt}}（阈值 {{fmt2}}）", { fmt: fmt(v), fmt2: fmt(r.threshold) }),
          },
          {
            title: t("原因"),
            dataIndex: "reasonCode",
            render: (v: string, r) => [v ? label(AFS_REASON, v) : "", r.description, r.caseNo].filter(Boolean).join(" · "),
          },
          { title: t("发起人"), dataIndex: "requestedBy" },
          {
            title: t("发起时间"),
            dataIndex: "requestedAt",
            render: (v: string) => (v ? formatSiteTime(v) : "—"),
          },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string, r) => (
              <Space size={4} wrap>
                <Tag color={FORCE_REVIEW_STATUS[v]?.color}>{FORCE_REVIEW_STATUS[v]?.label ?? v}</Tag>
                {r.reviewedBy ? <Typography.Text type="secondary">{t("复核人")}{" "}{r.reviewedBy}</Typography.Text> : null}
                {r.aftersaleNo ? <Typography.Text>{r.aftersaleNo}</Typography.Text> : null}
              </Space>
            ),
          },
          {
            title: t("操作"),
            key: "ops",
            render: (_: unknown, r) =>
              r.status !== "PENDING" ? null : r.reviewable ? (
                <Space>
                  <Button type="primary" danger size="small" onClick={() => setActing({ review: r, approved: true })}>
                    {t("通过并退款")}</Button>
                  <Button size="small" onClick={() => setActing({ review: r, approved: false })}>
                    {t("驳回")}</Button>
                </Space>
              ) : (
                <Typography.Text type="secondary">{t("本人发起，须他人复核")}</Typography.Text>
              ),
          },
        ]}
      />
      <Modal
        open={!!acting}
        title={acting?.approved ? t("通过强制退款 {{reviewNo}}", { reviewNo: acting.review.reviewNo }) : t("驳回强制退款 {{value}}", { value: acting?.review.reviewNo ?? "" })}
        okText={acting?.approved ? t("确认通过") : t("确认驳回")}
        onOk={submit}
        onCancel={() => setActing(undefined)}
      >
        <p>
          {acting?.approved
            ? t("通过后立即按发起人的申请退款 {{fmt}}（未发货的行仍先拦截）。", { fmt: fmt(acting.review.amount) })
            : t("驳回后不执行退款，结论记入审计。")}
        </p>
        <Input.TextArea aria-label={t("复核意见")} value={remark} onChange={(e) => setRemark(e.target.value)} />
      </Modal>
    </Space>
  );
}
