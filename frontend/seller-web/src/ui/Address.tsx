import { useQuery } from "@tanstack/react-query";
import { Col, Input, Row, Select, Space } from "antd";
import { useState } from "react";
import { sellerApi } from "../api";
import { t } from "../i18n";
import { useChinaSite } from "../session";
import { Form } from "./async";
import { required, requiredValue } from "./common";

/** 美国五十州与华盛顿特区。 */
export const US_STATES = (
  "AL AK AZ AR CA CO CT DE DC FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY"
).split(" ");

export function useRegions(parent?: string, enabled = true) {
  return useQuery({ queryKey: ["regions", parent ?? ""], queryFn: () => sellerApi.regions(parent), enabled, staleTime: Infinity });
}

/** 中国地址选省、市、区县：值为末级区划代码。 */
export function RegionSelect({ value, onChange }: { value?: string; onChange?: (code?: string) => void }) {
  const [province, setProvince] = useState(value ? `${value.slice(0, 2)}0000` : undefined);
  const [city, setCity] = useState(value ? (value.endsWith("00") ? value : `${value.slice(0, 4)}00`) : undefined);
  const provinces = useRegions();
  const cities = useRegions(province, !!province);
  const cityLeaf = cities.data?.find((c) => c.code === city)?.leaf;
  const districts = useRegions(city, !!city && !cityLeaf);
  const box = (label: string, selected: string | undefined, rows: typeof provinces.data, disabled: boolean, pick: (code: string) => void) => (
    <Select
      aria-label={label}
      placeholder={label}
      showSearch={{ optionFilterProp: "label" }}
      style={{ width: "33%" }}
      value={selected}
      disabled={disabled}
      options={(rows ?? []).map((r) => ({ value: r.code!, label: r.name }))}
      onChange={pick}
    />
  );
  return (
    <Space.Compact style={{ width: "100%" }}>
      {box(t("省份"), province, provinces.data, false, (v) => {
        setProvince(v);
        setCity(undefined);
        onChange?.(undefined);
      })}
      {box(t("城市"), city, cities.data, !province, (v) => {
        setCity(v);
        onChange?.(cities.data?.find((c) => c.code === v)?.leaf ? v : undefined);
      })}
      {box(t("区县"), cityLeaf || value === city ? undefined : value, districts.data, !city || !!cityLeaf, (v) => onChange?.(v))}
    </Space.Compact>
  );
}

/** 美国地址的城市、州、邮编三项；state 字段名由调用方给（资料里叫 region，发货仓叫 state）。 */
export function UsCityFields({ prefix = [], state }: { prefix?: string[]; state: string }) {
  return (
    <Space wrap align="start">
      <Form.Item name={[...prefix, "city"]} label={t("城市")} rules={[required]}>
        <Input maxLength={64} />
      </Form.Item>
      <Form.Item name={[...prefix, state]} label={t("州")} rules={[requiredValue]}>
        <Select showSearch style={{ width: 100 }} options={US_STATES.map((s) => ({ value: s, label: s }))} />
      </Form.Item>
      <Form.Item name={[...prefix, "postalCode"]} label={t("邮编")} rules={[required, { pattern: /^\d{5}(-\d{4})?$/, message: t("邮编格式不正确") }]}>
        <Input maxLength={10} style={{ width: 120 }} />
      </Form.Item>
    </Space>
  );
}

/** 资料表单里的一个地址：联系人、电话、街道，加地区。 */
export function AddressFields({ name }: { name: string }) {
  const china = useChinaSite();
  return (
    <>
      <Row gutter={16}>
        <Col xs={24} sm={12}>
          <Form.Item name={[name, "contactName"]} label={t("联系人")} rules={[required]}>
            <Input maxLength={64} />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item name={[name, "phone"]} label={t("电话")} rules={[required]}>
            <Input maxLength={24} />
          </Form.Item>
        </Col>
      </Row>
      {china && (
        <Row gutter={16}>
          <Col xs={24} sm={12}>
            <Form.Item name={[name, "region"]} label={t("省份")} rules={[required]}>
              <Input maxLength={64} />
            </Form.Item>
          </Col>
          <Col xs={24} sm={12}>
            <Form.Item name={[name, "city"]} label={t("城市和区县")} rules={[required]}>
              <Input maxLength={64} />
            </Form.Item>
          </Col>
        </Row>
      )}
      <Form.Item name={[name, "line1"]} label={t("详细地址")} rules={[required]}>
        <Input maxLength={255} />
      </Form.Item>
      {!china && (
        <>
          <Form.Item name={[name, "line2"]} label={t("门牌、房间号（选填）")}>
            <Input maxLength={255} />
          </Form.Item>
          <UsCityFields prefix={[name]} state="region" />
        </>
      )}
    </>
  );
}
