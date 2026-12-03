"use client";

import { useEffect, useId, useState } from "react";
import { useTranslations } from "next-intl";
import { geoApi, type GeoRegion } from "@/lib/address";

/** 选中的行政区划：regionCode 为最末级（leaf）区划码，没选到末级时为空。 */
export type RegionValue = {
  regionCode: string;
  region: string;
  city: string;
  district: string;
};

type Props = {
  value: RegionValue;
  onChange: (v: RegionValue) => void;
  error?: string;
};

const EMPTY: RegionValue = {
  regionCode: "",
  region: "",
  city: "",
  district: "",
};

async function children(parent?: string): Promise<GeoRegion[]> {
  try {
    const list = await geoApi.regions(parent);
    return Array.isArray(list) ? list : [];
  } catch {
    return [];
  }
}

/**
 * 省 / 市 / 区三级联动（中国站设计 §5.5，cn-#24、cn-#43）：数据来自 GET /api/buyer/v1/geo/regions。
 * 编辑已有地址时按区划码前 2 / 4 位还原省、市；没有区一级的市（如东莞）选到市即为末级。
 */
export function RegionCascade({ value, onChange, error }: Props) {
  const t = useTranslations("account.addressBook");
  const id = useId();
  const [provinces, setProvinces] = useState<GeoRegion[]>([]);
  const [cities, setCities] = useState<GeoRegion[]>([]);
  const [districts, setDistricts] = useState<GeoRegion[]>([]);
  const [province, setProvince] = useState("");
  const [city, setCity] = useState("");

  // 首次加载省级；有初始区划码时依次还原市、区
  useEffect(() => {
    let alive = true;
    (async () => {
      const ps = await children();
      if (!alive) return;
      setProvinces(ps);
      const code = value.regionCode;
      if (!code) return;
      const p = ps.find((x) => x.code === `${code.slice(0, 2)}0000`);
      if (!p) return;
      setProvince(p.code ?? "");
      const cs = await children(p.code);
      if (!alive) return;
      setCities(cs);
      const c =
        cs.find((x) => x.code === code) ??
        cs.find((x) => x.code === `${code.slice(0, 4)}00`);
      if (!c) return;
      setCity(c.code ?? "");
      if (c.leaf) return;
      const ds = await children(c.code);
      if (alive) setDistricts(ds);
    })();
    return () => {
      alive = false;
    };
    // 只在挂载时按初始值还原
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  async function pickProvince(code: string) {
    const p = provinces.find((x) => x.code === code);
    setProvince(code);
    setCity("");
    setCities([]);
    setDistricts([]);
    onChange({
      ...EMPTY,
      region: p?.name ?? "",
      regionCode: p?.leaf ? code : "",
    });
    if (p && !p.leaf) setCities(await children(code));
  }

  async function pickCity(code: string) {
    const c = cities.find((x) => x.code === code);
    setCity(code);
    setDistricts([]);
    onChange({
      ...EMPTY,
      region: value.region,
      city: c?.name ?? "",
      regionCode: c?.leaf ? code : "",
    });
    if (c && !c.leaf) setDistricts(await children(code));
  }

  function pickDistrict(code: string) {
    const d = districts.find((x) => x.code === code);
    onChange({
      region: value.region,
      city: value.city,
      district: d?.name ?? "",
      regionCode: d ? code : "",
    });
  }

  const errorId = error ? `${id}-error` : undefined;
  return (
    <fieldset className="flex flex-col gap-1" aria-describedby={errorId}>
      <legend className="text-sm font-medium">
        {t("area")}
        <span aria-hidden="true"> *</span>
      </legend>
      <div className="flex flex-col gap-2 sm:flex-row">
        <select
          aria-label={t("province")}
          required
          aria-invalid={error ? true : undefined}
          className="min-h-11 flex-1 rounded-[var(--radius-control)] border border-line px-3"
          value={province}
          onChange={(e) => pickProvince(e.target.value)}
        >
          <option value="">{t("selectAProvince")}</option>
          {provinces.map((p) => (
            <option key={p.code} value={p.code}>
              {p.name}
            </option>
          ))}
        </select>
        <select
          aria-label={t("cityCn")}
          required
          disabled={cities.length === 0}
          aria-invalid={error ? true : undefined}
          className="min-h-11 flex-1 rounded-[var(--radius-control)] border border-line px-3"
          value={city}
          onChange={(e) => pickCity(e.target.value)}
        >
          <option value="">{t("selectACity")}</option>
          {cities.map((c) => (
            <option key={c.code} value={c.code}>
              {c.name}
            </option>
          ))}
        </select>
        <select
          aria-label={t("district")}
          required
          disabled={districts.length === 0}
          aria-invalid={error ? true : undefined}
          className="min-h-11 flex-1 rounded-[var(--radius-control)] border border-line px-3"
          value={
            districts.some((d) => d.code === value.regionCode)
              ? value.regionCode
              : ""
          }
          onChange={(e) => pickDistrict(e.target.value)}
        >
          <option value="">{t("selectADistrict")}</option>
          {districts.map((d) => (
            <option key={d.code} value={d.code}>
              {d.name}
            </option>
          ))}
        </select>
      </div>
      {error && (
        <p id={errorId} className="text-sm text-danger-600">
          {error}
        </p>
      )}
    </fieldset>
  );
}
