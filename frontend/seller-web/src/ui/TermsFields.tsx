import { InputNumber, Radio, Switch } from "antd";
import type { S } from "../api";
import { t } from "../i18n";
import { useChinaSite } from "../session";
import { Form } from "./async";
import { requiredValue } from "./common";

export type Terms = S["SellerOfferTermsJson"];

export const defaultTerms = (china: boolean): Terms => ({ returnable: true, returnDays: china ? 7 : 30, buyerPaysReturnShipping: true });

/** 备货天数与退货政策（字段都在 terms 下）。 */
export function TermsFields() {
  const china = useChinaSite();
  return (
    <>
      <Form.Item name={["terms", "handlingDays"]} label={t("备货天数")} extra={t("不填就用发货设置里的天数")}>
        <InputNumber min={0} max={30} precision={0} />
      </Form.Item>
      <Form.Item name={["terms", "returnable"]} label={t("支持退货")} valuePropName="checked">
        <Switch />
      </Form.Item>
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
