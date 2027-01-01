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
  // 直辖市的区、省直辖的县直接在省下面：打开已保存的地址时，末级代码本身就是“城市”这一栏
  const shown = value && cities.data?.some((c) => c.code === value) ? value : city;
  const cityLeaf = cities.data?.find((c) => c.code === shown)?.leaf;
  const districts = useRegions(shown, !!shown && !cityLeaf);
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
      {box(t("城市"), shown, cities.data, !province, (v) => {
        setCity(v);
        onChange?.(cities.data?.find((c) => c.code === v)?.leaf ? v : undefined);
      })}
      {box(t("区县"), cityLeaf || value === shown ? undefined : value, districts.data, !shown || !!cityLeaf, (v) => onChange?.(v))}
    </Space.Compact>
  );
}

/** 中国地址同 {@link RegionSelect} 一样选省、市、区县，但存名称：省份写进 region，市和区县连写（值就是它）；直辖市下面直接是区。 */
function RegionNameSelect({ name, value: place, onChange }: { name: string; value?: string; onChange?: (place?: string) => void }) {
  const form = Form.useFormInstance();
  const region: string | undefined = Form.useWatch([name, "region"], { form, preserve: true });
  // 选了市、还没选区县时还没有完整的值，先记着
  const [picked, setPicked] = useState<string>();
  const provinces = useRegions();
  const province = provinces.data?.find((r) => r.name === region);
  const cities = useRegions(province?.code, !!province);
  const city = cities.data?.find((c) => (place ? (c.leaf ? place === c.name : place.startsWith(c.name!)) : c.code === picked));
  const districts = useRegions(city?.code, !!city && !city.leaf);
  const district = city && districts.data?.find((d) => place === `${city.name}${d.name}`);
  type Rows = typeof provinces.data;
  const box = (text: string, code: string | undefined, rows: Rows, disabled: boolean, pick: (r: NonNullable<Rows>[number]) => void) => (
    <Select
      aria-label={text}
      placeholder={text}
      showSearch={{ optionFilterProp: "label" }}
      style={{ width: "33.33%" }}
      value={code}
      disabled={disabled}
      options={(rows ?? []).map((r) => ({ value: r.code!, label: r.name }))}
      onChange={(c) => pick(rows!.find((r) => r.code === c)!)}
    />
  );
  const loading = provinces.isPending || cities.isLoading || districts.isLoading;
  return (
    <>
      <Space.Compact style={{ width: "100%" }}>
        {box(t("省份"), province?.code, provinces.data, false, (r) => {
          form.setFieldValue([name, "region"], r.name);
          setPicked(undefined);
          onChange?.(undefined);
        })}
        {box(t("城市"), city?.code, cities.data, !province, (r) => {
          setPicked(r.code);
          onChange?.(r.leaf ? r.name : undefined);
        })}
        {box(t("区县"), district?.code, districts.data, !city || !!city.leaf, (r) => onChange?.(`${city!.name}${r.name}`))}
      </Space.Compact>
      {/* 以前手填的文字对不上区划：照样显示，重新选就会替换 */}
      {place && !loading && !city?.leaf && !district && <div className="muted">{`${region ?? ""} ${place}`}</div>}
    </>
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
        <>
          <Form.Item name={[name, "region"]} hidden>
            <Input />
          </Form.Item>
          <Form.Item name={[name, "city"]} label={t("所在地区")} rules={[required]}>
            <RegionNameSelect name={name} />
          </Form.Item>
        </>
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
