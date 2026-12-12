import { useQuery } from "@tanstack/react-query";
import { Alert, Checkbox, Form, Input, InputNumber, Radio, Select } from "antd";
import { storeApi } from "../fulfillment/virtualApi";
import { t } from "../../i18n";

/** 服务券 / 数字凭证的履约配置表单值（offer.fulfillment_config；迭代 5 切片 5A，与履约 VirtualConfig 同一字段）。 */
export type VirtualConfigValues = {
  vcTotalUses?: number;
  vcValidityMode?: "DAYS" | "DATE";
  vcValidDays?: number;
  vcValidTo?: string;
  vcAllStores?: boolean;
  vcStoreIds?: string[];
  vcMaxPer?: number;
  vcRefundPolicy?: string;
  cdLowStock?: number;
  cdAutoDays?: number;
};

/** 表单值 → fulfillmentConfig（实物返回 undefined）。 */
export function toFulfillmentConfig(type: string, v: VirtualConfigValues): Record<string, unknown> | undefined {
  if (type === "VOUCHER") {
    const cfg: Record<string, unknown> = {
      totalUses: v.vcTotalUses,
      maxUsesPerRedemption: v.vcMaxPer ?? 1,
      refundPolicy: v.vcRefundPolicy ?? "EXPIRE_AUTO_REFUND",
    };
    if ((v.vcValidityMode ?? "DAYS") === "DAYS") cfg.validDays = v.vcValidDays;
    else cfg.validTo = v.vcValidTo;
    if (v.vcAllStores) cfg.allStores = true;
    // 门店 id 是雪花号（超过 2^53），不能转 Number：后端按字符串解析（VirtualConfig.longsOf）
    else cfg.storeIds = v.vcStoreIds ?? [];
    return cfg;
  }
  if (type === "CREDENTIAL") {
    return { source: "POOL", delivery: "LINK", lowStockThreshold: v.cdLowStock ?? 10, autoCompleteDays: v.cdAutoDays ?? 3 };
  }
  return undefined;
}

/** fulfillmentConfig → 表单值。 */
export function fromFulfillmentConfig(cfg: Record<string, unknown> | undefined): VirtualConfigValues {
  if (!cfg) return { vcValidityMode: "DAYS", vcValidDays: 365, vcAllStores: true, vcMaxPer: 1, vcRefundPolicy: "EXPIRE_AUTO_REFUND" };
  const num = (k: string) => (cfg[k] === undefined || cfg[k] === null ? undefined : Number(cfg[k]));
  return {
    vcTotalUses: num("totalUses"),
    vcValidityMode: cfg.validTo ? "DATE" : "DAYS",
    vcValidDays: num("validDays"),
    vcValidTo: cfg.validTo ? String(cfg.validTo) : undefined,
    vcAllStores: cfg.allStores === true,
    vcStoreIds: Array.isArray(cfg.storeIds) ? cfg.storeIds.map((s) => String(s)) : undefined,
    vcMaxPer: num("maxUsesPerRedemption"),
    vcRefundPolicy: cfg.refundPolicy ? String(cfg.refundPolicy) : "EXPIRE_AUTO_REFUND",
    cdLowStock: num("lowStockThreshold"),
    cdAutoDays: num("autoCompleteDays"),
  };
}

/** 按履约类型显示的配置项（实物不显示）。 */
export function VirtualConfigFields() {
  return (
    <Form.Item noStyle shouldUpdate={(a, b) => a.fulfillmentType !== b.fulfillmentType || a.vcValidityMode !== b.vcValidityMode || a.vcAllStores !== b.vcAllStores}>
      {({ getFieldValue }) => {
        const type = getFieldValue("fulfillmentType");
        if (type === "VOUCHER") return <VoucherFields mode={getFieldValue("vcValidityMode") ?? "DAYS"} all={!!getFieldValue("vcAllStores")} />;
        if (type === "CREDENTIAL") return <CredentialFields />;
        return null;
      }}
    </Form.Item>
  );
}

function VoucherFields({ mode, all }: { mode: string; all: boolean }) {
  const stores = useQuery({ queryKey: ["stores"], queryFn: storeApi.list });
  return (
    <>
      <Form.Item label={t("总次数")} name="vcTotalUses" rules={[{ required: true }]}>
        <InputNumber aria-label={t("总次数")} min={1} max={1000} />
      </Form.Item>
      <Form.Item label={t("有效期")} name="vcValidityMode">
        <Radio.Group
          options={[
            { value: "DAYS", label: t("购买后 N 天") },
            { value: "DATE", label: t("固定截止日") },
          ]}
        />
      </Form.Item>
      {mode === "DAYS" ? (
        <Form.Item label={t("有效天数")} name="vcValidDays" rules={[{ required: true }]}>
          <InputNumber aria-label={t("有效天数")} min={1} max={1825} />
        </Form.Item>
      ) : (
        <Form.Item label={t("截止日（站点业务日日末）")} name="vcValidTo" rules={[{ required: true, pattern: /^\d{4}-\d{2}-\d{2}$/ }]}>
          <Input aria-label={t("截止日")} placeholder="2027-12-31" />
        </Form.Item>
      )}
      <Form.Item name="vcAllStores" valuePropName="checked">
        <Checkbox>{t("全部门店适用")}</Checkbox>
      </Form.Item>
      {!all && (
        <Form.Item label={t("适用门店")} name="vcStoreIds" rules={[{ required: true }]}>
          <Select
            aria-label={t("适用门店")}
            mode="multiple"
            options={(stores.data ?? []).filter((s) => s.status === "ACTIVE").map((s) => ({ value: s.id ?? "", label: s.name }))}
          />
        </Form.Item>
      )}
      <Form.Item label={t("单次最多核销次数")} name="vcMaxPer">
        <InputNumber aria-label={t("单次最多核销次数")} min={1} />
      </Form.Item>
      <Form.Item label={t("退款策略")} name="vcRefundPolicy">
        <Select
          aria-label={t("退款策略")}
          options={[
            { value: "EXPIRE_AUTO_REFUND", label: t("随时可退，过期自动退（推荐）") },
            { value: "ANYTIME", label: t("随时可退，过期作废") },
            { value: "NON_REFUNDABLE", label: t("不可退（须律师确认）") },
          ]}
        />
      </Form.Item>
    </>
  );
}

function CredentialFields() {
  return (
    <>
      <Alert
        style={{ marginBottom: 16 }}
        type="info"
        showIcon
        message={t("凭证来源：凭证池（在“交易 / 凭证池”导入）；买家经二次验证后在网页查看，邮件只发查看链接。")}
      />
      <Form.Item label={t("低库存提醒阈值")} name="cdLowStock">
        <InputNumber aria-label={t("低库存提醒阈值")} min={0} />
      </Form.Item>
      <Form.Item label={t("发放后自动完成天数")} name="cdAutoDays">
        <InputNumber aria-label={t("发放后自动完成天数")} min={1} max={30} />
      </Form.Item>
    </>
  );
}
