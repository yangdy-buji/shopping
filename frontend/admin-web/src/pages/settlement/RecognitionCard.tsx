import { moneyText } from "../../site";
import { useQuery } from "@tanstack/react-query";
import { Descriptions } from "antd";
import { adminApi } from "../../api";
import { useStaffSession } from "../../session";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const money = (m?: { amount?: string; currency?: string }) => moneyText(m);

/** 收入确认核对（settlement:read）：合同负债入账、已转收入、确认前后退款冲减与确认时点；未入账不显示。 */
export function RecognitionCard({ orderNo }: { orderNo: string }) {
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const allowed = perms.has("*") || perms.has("settlement:read");
  const rec = useQuery({
    queryKey: ["admin-order-recognition", orderNo],
    queryFn: () => adminApi.revenueRecognition(orderNo),
    enabled: allowed,
  });
  if (!allowed || !rec.data) return null;
  const r = rec.data;
  return (
    <Descriptions column={3} size="small" title={t("收入确认")} aria-label={t("收入确认")}>
      <Descriptions.Item label={t("合同负债入账")}>{money(r.deferredBooked)}</Descriptions.Item>
      <Descriptions.Item label={t("已转收入")}>{money(r.recognized)}</Descriptions.Item>
      <Descriptions.Item label={t("剩余合同负债")}>{money(r.deferredBalance)}</Descriptions.Item>
      <Descriptions.Item label={t("确认前退款")}>{money(r.refundedBeforeRecognition)}</Descriptions.Item>
      <Descriptions.Item label={t("确认后退款")}>{money(r.refundedAfterRecognition)}</Descriptions.Item>
      <Descriptions.Item label={t("确认时点")}>
        {r.point === "DELIVERED" ? t("签收") : r.point === "SHIPPED" ? t("发货") : t("未确认")}
        {r.recognizedAt ? ` · ${formatSiteTime(r.recognizedAt)}` : ""}
      </Descriptions.Item>
    </Descriptions>
  );
}
