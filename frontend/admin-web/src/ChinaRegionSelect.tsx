import { useQuery } from "@tanstack/react-query";
import { request, type AdminComponents } from "@yuanyuan/api-client";
import { Select, Space } from "antd";
import { useState } from "react";
import { t } from "./i18n";

export type AdminGeoRegion = AdminComponents["schemas"]["AdminGeoRegion"];

/** 下级行政区划（parent 为空取省级；美国站返回空列表）。 */
export const geoRegions = (parent?: string) =>
  request<AdminGeoRegion[]>(`/api/admin/v1/geo/regions${parent ? `?parent=${encodeURIComponent(parent)}` : ""}`);

export function useGeoRegions(parent?: string, enabled = true) {
  return useQuery({ meta: { silentError: true },
    queryKey: ["admin-geo", parent ?? ""],
    queryFn: () => geoRegions(parent),
    enabled,
    staleTime: Infinity,
  });
}

/** 省份列表（运费模板、仓到省份时效按区划代码前两位）。 */
export function useProvinces(enabled = true) {
  return useGeoRegions(undefined, enabled);
}

/** 由末级区划代码推出省、市两级代码：不设区的地级市（如 441900）本身是末级。 */
export function regionParents(code?: string): { province?: string; city?: string } {
  if (!code || !/^\d{6}$/.test(code)) return {};
  const province = `${code.slice(0, 2)}0000`;
  const city = code.endsWith("00") ? code : `${code.slice(0, 4)}00`;
  return { province, city };
}

/**
 * 中国地址的省 / 市 / 区县三级选择（中国站 C4-2d2，cn-#47）：value 为末级区划代码（区县，或不设区的地级市），选到末级才回调。
 * 名称由服务端按代码回填，这里只管选代码。
 */
export function ChinaRegionSelect({ value, onChange }: { value?: string; onChange?: (code?: string) => void }) {
  const initial = regionParents(value);
  const [province, setProvince] = useState<string | undefined>(initial.province);
  const [city, setCity] = useState<string | undefined>(initial.city);
  const provinces = useProvinces();
  const cities = useGeoRegions(province, !!province);
  const districts = useGeoRegions(city, !!city && city !== value && !cities.data?.find((c) => c.code === city)?.leaf);
  const cityLeaf = cities.data?.find((c) => c.code === city)?.leaf;
  const opts = (rows?: AdminGeoRegion[]) => (rows ?? []).map((r) => ({ value: r.code!, label: r.name }));
  return (
    <Space.Compact style={{ width: "100%" }}>
      <Select
        aria-label={t("省份")}
        placeholder={t("省份")}
        showSearch
        optionFilterProp="label"
        style={{ width: "34%" }}
        value={province}
        options={opts(provinces.data)}
        onChange={(v: string) => {
          setProvince(v);
          setCity(undefined);
          onChange?.(undefined);
        }}
      />
      <Select
        aria-label={t("城市")}
        placeholder={t("城市")}
        showSearch
        optionFilterProp="label"
        style={{ width: "33%" }}
        value={city}
        disabled={!province}
        options={opts(cities.data)}
        onChange={(v: string) => {
          setCity(v);
          const leaf = cities.data?.find((c) => c.code === v)?.leaf;
          onChange?.(leaf ? v : undefined);
        }}
      />
      <Select
        aria-label={t("区县")}
        placeholder={t("区县")}
        showSearch
        optionFilterProp="label"
        style={{ width: "33%" }}
        value={cityLeaf ? undefined : value && value !== city ? value : undefined}
        disabled={!city || !!cityLeaf}
        options={opts(districts.data)}
        onChange={(v: string) => onChange?.(v)}
      />
    </Space.Compact>
  );
}
