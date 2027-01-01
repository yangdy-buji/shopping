import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Col, Flex, Input, InputNumber, Radio, Row, Select, Skeleton, Switch } from "antd";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { toMoney, useChinaSite, useCurrency } from "../session";
import { RegionSelect, UsCityFields, US_STATES, useRegions } from "../ui/Address";
import { Button, Form } from "../ui/async";
import { amountRule, PageTitle, required, requiredValue, useSubmit } from "../ui/common";

type ShipFrom = S["SellerShipFromJson"];
type Freight = S["SellerFreightJson"];
type RegionForm = { regionCodes: string[]; undeliverable?: boolean; first?: string; additional?: string };
type FreightForm = { chargeMode: string; first: string; additional?: string; regions?: RegionForm[] };

export function ShippingPage() {
  const q = useQuery({ queryKey: ["shipping"], queryFn: sellerApi.shipping });
  if (q.isPending) return <Skeleton active />;
  const { shipFrom, freight } = q.data ?? {};
  return (
    <>
      <PageTitle>{t("发货设置")}</PageTitle>
      {(!shipFrom || !freight) && <Alert type="warning" showIcon style={{ marginBottom: 16 }} title={t("两项都设置好，才能发布和上架商品")} />}
      <Row gutter={[16, 16]}>
        <Col xs={24} xl={12}>
          <Card title={t("发货地址")} style={{ height: "100%" }}>
            <ShipFromForm key={shipFrom?.version ?? "new"} value={shipFrom} />
          </Card>
        </Col>
        <Col xs={24} xl={12}>
          <Card title={t("运费")} style={{ height: "100%" }}>
            <FreightFormView key={freight?.version ?? "new"} value={freight} />
          </Card>
        </Col>
      </Row>
    </>
  );
}

function ShipFromForm({ value }: { value?: ShipFrom }) {
  const china = useChinaSite();
  const submit = useSubmit();
  return (
    <Form<ShipFrom>
      layout="vertical"
      initialValues={{ handlingDays: 1, cutoffTime: "15:00", ...value, ...(value?.cutoffTime && { cutoffTime: value.cutoffTime.slice(0, 5) }) }}
      onFinish={(v: ShipFrom) => submit(() => sellerApi.saveShipFrom({ ...v, version: value?.version }), t("已保存"))}
    >
      <Row gutter={16}>
        <Col xs={24} sm={12}>
          <Form.Item name="contactName" label={t("联系人")} rules={[required]}>
            <Input maxLength={64} />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item name="phone" label={t("电话")} rules={[required]}>
            <Input maxLength={24} />
          </Form.Item>
        </Col>
      </Row>
      {china && (
        <Form.Item name="regionCode" label={t("所在地区")} rules={[requiredValue]}>
          <RegionSelect />
        </Form.Item>
      )}
      <Form.Item name="line1" label={t("详细地址")} rules={[required]}>
        <Input maxLength={255} />
      </Form.Item>
      {!china && (
        <>
          <Form.Item name="line2" label={t("门牌、房间号（选填）")}>
            <Input maxLength={255} />
          </Form.Item>
          <UsCityFields state="state" />
        </>
      )}
      <Row gutter={16}>
        <Col xs={24} sm={12}>
          <Form.Item name="cutoffTime" label={t("当天截单时间")} rules={[requiredValue]} extra={t("在这之后付款的订单，从下一个工作日算起")}>
            <Input type="time" style={{ width: 140 }} />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item name="handlingDays" label={t("备货天数")} rules={[requiredValue]} extra={t("付款后几个工作日内发出，商品可以单独设置")}>
            <InputNumber min={0} max={30} precision={0} />
          </Form.Item>
        </Col>
      </Row>
      <Button type="primary" htmlType="submit">
        {t("保存发货地址")}
      </Button>
    </Form>
  );
}

function FreightFormView({ value }: { value?: Freight }) {
  const china = useChinaSite();
  const currency = useCurrency();
  const provinces = useRegions(undefined, china);
  const submit = useSubmit();
  const regionOptions = china ? (provinces.data ?? []).map((p) => ({ value: p.code!.slice(0, 2), label: p.name })) : US_STATES.map((s) => ({ value: s, label: s }));
  const initial: FreightForm = {
    chargeMode: value?.chargeMode ?? "FIXED",
    first: value?.firstFee?.amount ?? "",
    additional: value?.additionalFee?.amount,
    regions: (value?.regions ?? []).map((r) => ({ regionCodes: r.regionCodes ?? [], undeliverable: r.undeliverable, first: r.firstFee?.amount, additional: r.additionalFee?.amount })),
  };
  const save = (v: FreightForm) => {
    const perItem = v.chargeMode === "BY_QUANTITY";
    const fees = (first?: string, additional?: string) => ({ firstFee: toMoney(first, currency), additionalFee: perItem ? toMoney(additional || "0", currency) : undefined });
    return submit(
      () =>
        sellerApi.saveFreight({
          chargeMode: v.chargeMode,
          ...fees(v.first, v.additional),
          regions: (v.regions ?? []).map((r) => ({ regionCodes: r.regionCodes, undeliverable: !!r.undeliverable, ...(r.undeliverable ? {} : fees(r.first, r.additional)) })),
          version: value?.version,
        }),
      t("已保存，只影响之后的订单"),
    );
  };
  return (
    <Form<FreightForm> layout="vertical" initialValues={initial} onFinish={save}>
      <Form.Item name="chargeMode" label={t("计费方式")}>
        <Radio.Group options={[{ value: "FIXED", label: t("每单固定运费") }, { value: "BY_QUANTITY", label: t("首件加续件") }]} />
      </Form.Item>
      <Form.Item noStyle dependencies={["chargeMode"]}>
        {({ getFieldValue }) => {
          const perItem = getFieldValue("chargeMode") === "BY_QUANTITY";
          return (
            <>
              <Flex gap={16} wrap>
                <Form.Item name="first" label={perItem ? t("首件运费") : t("运费")} rules={[required, amountRule]} extra={t("包邮填 0")}>
                  <Input suffix={currency} style={{ width: 160 }} />
                </Form.Item>
                {perItem && (
                  <Form.Item name="additional" label={t("每多一件")} rules={[required, amountRule]}>
                    <Input suffix={currency} style={{ width: 160 }} />
                  </Form.Item>
                )}
              </Flex>
              <Form.List name="regions">
                {(fields, { add, remove }) => (
                  <>
                    {fields.map((f) => (
                      <Card key={f.key} size="small" style={{ marginBottom: 12 }} title={t("特殊地区")} extra={<Button size="small" onClick={() => remove(f.name)}>{t("删除")}</Button>}>
                        <Form.Item name={[f.name, "regionCodes"]} label={t("地区")} rules={[{ type: "array", required: true, min: 1, message: t("必填") }]}>
                          <Select mode="multiple" showSearch={{ optionFilterProp: "label" }} options={regionOptions} />
                        </Form.Item>
                        <Form.Item name={[f.name, "undeliverable"]} label={t("不发往这些地区")} valuePropName="checked">
                          <Switch />
                        </Form.Item>
                        <Form.Item noStyle dependencies={[["regions", f.name, "undeliverable"]]}>
                          {({ getFieldValue: get }) =>
                            !get(["regions", f.name, "undeliverable"]) && (
                              <Flex gap={16} wrap>
                                <Form.Item name={[f.name, "first"]} label={perItem ? t("首件运费") : t("运费")} rules={[required, amountRule]}>
                                  <Input suffix={currency} style={{ width: 160 }} />
                                </Form.Item>
                                {perItem && (
                                  <Form.Item name={[f.name, "additional"]} label={t("每多一件")} rules={[required, amountRule]}>
                                    <Input suffix={currency} style={{ width: 160 }} />
                                  </Form.Item>
                                )}
                              </Flex>
                            )
                          }
                        </Form.Item>
                      </Card>
                    ))}
                    <Button style={{ display: "block", marginBottom: 24 }} onClick={() => add({ regionCodes: [] })}>
                      {t("添加特殊地区")}
                    </Button>
                  </>
                )}
              </Form.List>
            </>
          );
        }}
      </Form.Item>
      <Button type="primary" htmlType="submit">
        {t("保存运费")}
      </Button>
    </Form>
  );
}
