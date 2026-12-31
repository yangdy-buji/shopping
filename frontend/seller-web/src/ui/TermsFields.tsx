import { InputNumber, Radio, Select, Switch } from "antd";
import type { S } from "../api";
import { t } from "../i18n";
import { useChinaSite } from "../session";
import { Form } from "./async";
import { requiredValue } from "./common";

export type Terms = S["SellerOfferTermsJson"];

const DEFAULT_QUALITY_HOURS = 48;

/** 中国站不预选是否支持七天无理由，商家必须自己选（cn-#167）。 */
export const defaultTerms = (china: boolean): Terms => (china ? { returnDays: 7, buyerPaysReturnShipping: true, qualityHours: DEFAULT_QUALITY_HOURS } : { returnable: true, returnDays: 30, buyerPaysReturnShipping: true });

/** 编辑已有商品：不支持退货的商品天数存成 0，改回“支持”时要有可用的缺省值。 */
export const termsOf = (terms: Terms | undefined, china: boolean): Terms => {
  if (terms?.returnable == null) return { ...defaultTerms(china), ...terms };
  if (!china) return terms;
  return { ...terms, returnDays: terms.returnDays || 7, qualityHours: terms.qualityHours ?? DEFAULT_QUALITY_HOURS, exemptReason: terms.exemptReason ?? (terms.qualityHours ? "PERISHABLE" : undefined) };
};

/** 提交前去掉和所选项无关的字段。 */
export const cleanTerms = (terms: Terms): Terms => {
  const { exemptReason, qualityHours, ...rest } = terms;
  if (rest.returnable !== false || !exemptReason) return rest;
  return { ...rest, exemptReason, ...(exemptReason === "PERISHABLE" ? { qualityHours } : {}) };
};

/** 备货天数与退货政策（字段都在 terms 下）。 */
export function TermsFields() {
  const china = useChinaSite();
  return (
    <>
      <Form.Item name={["terms", "handlingDays"]} label={t("备货天数")} extra={t("不填就用发货设置里的天数")}>
        <InputNumber min={0} max={30} precision={0} />
      </Form.Item>
      {china ? (
        <Form.Item name={["terms", "returnable"]} label={t("7 天无理由退货")} rules={[requiredValue]} extra={t("商品页和结算页按这里显示。网购商品依法应当支持，只有下列几类可以不支持")}>
          <Radio.Group options={[{ value: true, label: t("支持") }, { value: false, label: t("不支持") }]} />
        </Form.Item>
      ) : (
        <Form.Item name={["terms", "returnable"]} label={t("支持退货")} valuePropName="checked">
          <Switch />
        </Form.Item>
      )}
      {china && <ExemptFields />}
      <Form.Item noStyle dependencies={[["terms", "returnable"]]}>
        {({ getFieldValue }) =>
          getFieldValue(["terms", "returnable"]) && (
            <>
              <Form.Item name={["terms", "returnDays"]} label={t("签收后几天内可以退")} rules={[requiredValue]}>
                <InputNumber min={china ? 7 : 1} max={365} precision={0} />
              </Form.Item>
              <Form.Item name={["terms", "buyerPaysReturnShipping"]} label={t("买家自身原因退货时，运费由谁承担")}>
                <Radio.Group options={[{ value: true, label: t("买家") }, { value: false, label: t("商家") }]} />
              </Form.Item>
            </>
          )
        }
      </Form.Item>
    </>
  );
}

/** 不支持七天无理由退货时的法定理由；鲜活易腐还要填质量问题申请时限。 */
function ExemptFields() {
  return (
    <Form.Item noStyle dependencies={[["terms", "returnable"], ["terms", "exemptReason"]]}>
      {({ getFieldValue }) =>
        getFieldValue(["terms", "returnable"]) === false && (
          <>
            <Form.Item name={["terms", "exemptReason"]} label={t("不支持的理由")} rules={[requiredValue]} extra={t("商品有质量问题时，买家仍可申请售后")}>
              <Select
                aria-label={t("不支持的理由")}
                options={[
                  { value: "CUSTOM_MADE", label: t("定制商品（按买家要求制作，如刻字、定做尺寸）") },
                  { value: "PERISHABLE", label: t("鲜活易腐商品（如果蔬、鲜花）") },
                  { value: "DIGITAL", label: t("数字化商品（在线下载，或已拆封的音像制品、软件）") },
                  { value: "PERIODICAL", label: t("报纸、期刊") },
                ]}
              />
            </Form.Item>
            {getFieldValue(["terms", "exemptReason"]) === "PERISHABLE" && (
              <Form.Item name={["terms", "qualityHours"]} label={t("质量问题申请时限（小时）")} rules={[requiredValue]} extra={t("签收后在这个时限内可凭照片申请仅退款，不用寄回")}>
                <InputNumber min={1} max={720} precision={0} />
              </Form.Item>
            )}
          </>
        )
      }
    </Form.Item>
  );
}
