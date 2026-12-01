import { Space, Tag, Tooltip } from "antd";
import { t } from "../../i18n";

/**
 * 卡校验结果（变更 iteration-5 #805）：发卡行对地址、邮编、安全码的校验与 3DS 认证（含是否责任转移），拒付申诉与风控参考。
 * 支付单详情读 PayTxnRow.cardChecks；拒付详情读 paymentFacts 的同名键（{@link checksFromFacts}）。原始码放在 Tag 的提示里，便于申诉时原样引用。
 */
export type CardChecks = {
  avs?: string | null;
  addressLine?: string | null;
  postalCode?: string | null;
  avsRaw?: string | null;
  cvc?: string | null;
  cvcRaw?: string | null;
  threeDs?: string | null;
  liabilityShift?: boolean | null;
  threeDsVersion?: string | null;
  threeDsRaw?: string | null;
};

/** 单项校验：匹配 green、部分 orange、不匹配 red、无结果 default。 */
export const CHECK_RESULT: Record<string, { label: string; color: string }> = {
  MATCH: { label: t("匹配"), color: "green" },
  PARTIAL: { label: t("部分匹配"), color: "orange" },
  NO_MATCH: { label: t("不匹配"), color: "red" },
  UNAVAILABLE: { label: t("不可用"), color: "default" },
  UNCHECKED: { label: t("未校验"), color: "default" },
};

export const THREE_DS_RESULT: Record<string, { label: string; color: string }> = {
  AUTHENTICATED: { label: t("已认证"), color: "green" },
  ATTEMPTED: { label: t("已尝试"), color: "orange" },
  FAILED: { label: t("认证失败"), color: "red" },
  NOT_PERFORMED: { label: t("未进行"), color: "default" },
};

/** 拒付详情 paymentFacts 里属于卡校验的键（后端 DisputeAdminService.cardCheckFacts）。 */
export const CARD_CHECK_FACT_KEYS = [
  "avsCheck",
  "avsAddressLine1",
  "avsPostalCode",
  "avsRaw",
  "cvcCheck",
  "cvcRaw",
  "threeDSecure",
  "threeDSecureLiabilityShift",
  "threeDSecureVersion",
  "threeDSecureRaw",
];

/** 从拒付 paymentFacts 取卡校验；一个键都没有（历史尝试未记录）时返回 undefined。 */
export function checksFromFacts(facts: Record<string, string | undefined | null>): CardChecks | undefined {
  if (!CARD_CHECK_FACT_KEYS.some((k) => facts[k])) return undefined;
  const shift = facts.threeDSecureLiabilityShift;
  return {
    avs: facts.avsCheck,
    addressLine: facts.avsAddressLine1,
    postalCode: facts.avsPostalCode,
    avsRaw: facts.avsRaw,
    cvc: facts.cvcCheck,
    cvcRaw: facts.cvcRaw,
    threeDs: facts.threeDSecure,
    liabilityShift: shift == null ? null : shift === "true",
    threeDsVersion: facts.threeDSecureVersion,
    threeDsRaw: facts.threeDSecureRaw,
  };
}

function item(name: string, code: string | null | undefined, dict: Record<string, { label: string; color: string }>, raw?: string | null) {
  const d = code ? dict[code] : undefined;
  const tag = (
    <Tag color={d?.color ?? "default"}>{t("{{name}}：{{value}}", { name, value: d?.label ?? code ?? t("无") })}</Tag>
  );
  return raw ? (
    <Tooltip key={name} title={t("原始码：{{raw}}", { raw })}>
      {tag}
    </Tooltip>
  ) : (
    <span key={name}>{tag}</span>
  );
}

/** 卡校验：地址 / 邮编 / 安全码 / 3DS（责任转移）；没有记录显示 “—”。 */
export function CardChecksTags({ checks }: { checks?: CardChecks | null }) {
  if (!checks) return <>—</>;
  // PayPal 部分 AVS 码（如 Maestro 2）只有综合结果，没有拆出的地址项
  const address = checks.addressLine ?? (checks.postalCode ? null : checks.avs);
  const threeDsRaw = [checks.threeDsVersion ? `version=${checks.threeDsVersion}` : null, checks.threeDsRaw].filter(Boolean).join(";");
  return (
    <Space size={[0, 4]} wrap>
      {item(t("地址"), address, CHECK_RESULT, checks.avsRaw)}
      {item(t("邮编"), checks.postalCode, CHECK_RESULT, checks.avsRaw)}
      {item(t("安全码"), checks.cvc, CHECK_RESULT, checks.cvcRaw)}
      {item("3DS", checks.threeDs, THREE_DS_RESULT, threeDsRaw || null)}
      {checks.liabilityShift != null && (
        <Tag color={checks.liabilityShift ? "green" : "default"}>{checks.liabilityShift ? t("责任已转移") : t("责任未转移")}</Tag>
      )}
    </Space>
  );
}
