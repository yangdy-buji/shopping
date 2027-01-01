import { Alert, Button, Form, InputNumber, Space } from "antd";
import { t } from "../../i18n";
import type { StoreInstant } from "./virtualApi";

/** 表单里的一档配送费：距离按公里、费用按元填。 */
export interface InstantTierRow {
  km?: number | null;
  fee?: number | null;
}

export interface InstantForm {
  instantEnabled?: boolean;
  instantTiers?: InstantTierRow[];
  instantMinAmount?: number | null;
  instantPrepMinutes?: number | null;
}

const filled = (r: InstantTierRow | undefined): r is { km: number; fee: number } => r?.km != null && r.fee != null;

export const toInstantForm = (i: StoreInstant | undefined): InstantForm => ({
  instantEnabled: i?.enabled,
  instantTiers: i?.tiers?.length ? i.tiers.map((x) => ({ km: (x.maxMeters ?? 0) / 1000, fee: Number(x.fee) })) : [{}],
  instantMinAmount: i?.minAmount == null ? undefined : Number(i.minAmount),
  instantPrepMinutes: i?.prepMinutes,
});

export const toInstant = (v: InstantForm): StoreInstant => ({
  enabled: !!v.instantEnabled,
  tiers: (v.instantTiers ?? []).filter(filled).map((r) => ({ maxMeters: Math.round(r.km * 1000), fee: r.fee.toFixed(2) })),
  minAmount: v.instantMinAmount == null ? undefined : v.instantMinAmount.toFixed(2),
  prepMinutes: v.instantPrepMinutes ?? undefined,
});

/** 距离要从近到远，远的不能比近的便宜。 */
export function tiersError(rows: InstantTierRow[] | undefined): string | null {
  const list = (rows ?? []).filter(filled);
  if (list.length === 0 || list.length !== (rows ?? []).length) return t("请填写每一档的距离和配送费");
  return list.every((r, i) => i === 0 || (r.km > list[i - 1].km && r.fee >= list[i - 1].fee)) ? null : t("距离请从近到远填，远的不能比近的便宜");
}

/** 门店的同城即时配送设置（cn-#170）：由骑手从门店送到买家，配送费按距离分档，由商家自己定。 */
export function StoreInstantFields() {
  return (
    <>
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t("买家付这里定的配送费；骑手公司实际收多少记为成本，差额由商家承担。平台总开关打开后买家才会看到。")} />
      <Form.List name="instantTiers" rules={[{ validator: (_, rows: InstantTierRow[]) => { const e = tiersError(rows); return e ? Promise.reject(new Error(e)) : Promise.resolve(); } }]}>
        {(fields, { add, remove }, { errors }) => (
          <Form.Item label={t("配送费（按直线距离）")} required extra={t("最后一档的距离就是最远送到哪里")}>
            {fields.map((f, i) => (
              <Space key={f.key} align="baseline" wrap>
                <Form.Item name={[f.name, "km"]} noStyle>
                  <InputNumber aria-label={t("第 {{n}} 档距离（公里）", { n: i + 1 })} min={0.1} max={30} step={0.5} precision={1} suffix={t("公里内")} style={{ width: 140 }} />
                </Form.Item>
                <Form.Item name={[f.name, "fee"]} noStyle>
                  <InputNumber aria-label={t("第 {{n}} 档配送费（元）", { n: i + 1 })} min={0} max={999} precision={2} suffix={t("元")} style={{ width: 140 }} />
                </Form.Item>
                {fields.length > 1 && (
                  <Button type="link" size="small" danger aria-label={t("删除第 {{n}} 档", { n: i + 1 })} onClick={() => remove(f.name)}>{t("删除")}</Button>
                )}
              </Space>
            ))}
            {fields.length < 10 && <div><Button type="dashed" size="small" onClick={() => add({})}>{t("加一档")}</Button></div>}
            <Form.ErrorList errors={errors} />
          </Form.Item>
        )}
      </Form.List>
      <Space wrap align="start">
        <Form.Item name="instantMinAmount" label={t("起送价（元）")} extra={t("商品金额；不填为不限")}>
          <InputNumber aria-label={t("起送价（元）")} min={0} max={9999} precision={2} />
        </Form.Item>
        <Form.Item name="instantPrepMinutes" label={t("即时配送备货时长（分钟）")} extra={t("付款后多久能交给骑手，只算营业时间；不填按平台默认")}>
          <InputNumber aria-label={t("即时配送备货时长（分钟）")} min={1} max={14400} precision={0} />
        </Form.Item>
      </Space>
    </>
  );
}
