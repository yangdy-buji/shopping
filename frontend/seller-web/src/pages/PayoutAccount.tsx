import { useQuery } from "@tanstack/react-query";
import { Alert } from "antd";
import { sellerApi } from "../api";
import { t } from "../i18n";
import { PERM, useCan } from "../session";
import { Button } from "../ui/async";
import { useSubmit } from "../ui/common";
import { Applyment } from "./Applyment";

type State = { type: "success" | "info" | "warning" | "error"; title: string; description: string; action?: string };

const STATE: Record<string, State> = {
  NONE: { type: "warning", title: t("还没有收款账户"), description: t("货款通过 Stripe 付到你的银行账户。请先开通，身份材料和银行账户在 Stripe 的页面填写。"), action: t("去开通") },
  ONBOARDING: { type: "warning", title: t("收款账户的资料还没交齐"), description: t("交齐后平台才能付款给你。"), action: t("继续填写") },
  REVIEWING: { type: "info", title: t("收款账户审核中"), description: t("Stripe 正在审核，通过后平台就能付款给你。") },
  ACTIVE: { type: "success", title: t("收款账户已开通"), description: t("平台付款后，Stripe 会把钱转到你的银行账户。"), action: t("更新资料") },
  DISABLED: { type: "error", title: t("收款账户暂时不能收款"), description: t("请到 Stripe 的页面查看原因并补充资料。"), action: t("去处理") },
};

/** 渠道收款账户的状态与开户入口（中国站是微信支付，见 Applyment）；平台线下打款的站点不显示。开户链接只能用一次，每次点击现取。 */
export function PayoutAccount() {
  const canOpen = useCan(PERM.PROFILE);
  const submit = useSubmit();
  const q = useQuery({ queryKey: ["payout-account"], queryFn: sellerApi.payoutAccount });
  if (q.data?.available && q.data.applyment) return <Applyment />;
  const s = STATE[q.data?.status ?? ""];
  if (!q.data?.available || !s) return null;
  const open = async () => {
    const link = await submit(sellerApi.payoutOnboarding);
    if (link?.value.url) window.location.assign(link.value.url);
  };
  return (
    <Alert
      style={{ marginBottom: 16 }}
      showIcon
      type={s.type}
      title={s.title}
      description={s.action && !canOpen ? `${s.description} ${t("请店长处理。")}` : s.description}
      action={s.action && canOpen && <Button type={s.type === "success" ? "default" : "primary"} onClick={open}>{s.action}</Button>}
    />
  );
}
