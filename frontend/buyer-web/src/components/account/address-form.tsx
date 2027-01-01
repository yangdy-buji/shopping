"use client";

import { ApiError } from "@yuanyuan/api-client";
import { useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { RegionCascade } from "@/components/account/region-cascade";
import { useSiteCountry } from "@/components/site/site-params";
import { accountApi, US_STATES, type AddressDto, type VerifyResponse } from "@/lib/account";
import { formatAddress, isChinaAddress } from "@/lib/address";
import { useTranslations } from "next-intl";

export const EMPTY_ADDRESS: AddressDto = { receiverName: "", phone: "", country: "US", region: "", city: "", line1: "", line2: "", postalCode: "" };

const NO_LOCATION = { longitude: undefined, latitude: undefined };

/** 新地址的空白表单：国家取站点国家（中国站 CN，cn-#43）。 */
export function emptyAddress(country: string): AddressDto {
  return country === "CN"
    ? { receiverName: "", phone: "", country: "CN", region: "", city: "", district: "", regionCode: "", line1: "", line2: "", postalCode: "" }
    : { ...EMPTY_ADDRESS };
}

/** 新建地址用的空白表单（按站点国家）。 */
export function useEmptyAddress(): AddressDto {
  return emptyAddress(useSiteCountry());
}

export function oneLine(a?: AddressDto) {
  return formatAddress(a);
}

type Props = {
  initial: AddressDto;
  ariaLabel: string;
  /** 显示“设为默认地址”勾选框（地址簿）；结算页不显示 */
  defaultToggle?: { checked: boolean };
  /** 保存：verified 为买家采用了标准化建议（或输入与建议一致）；抛出的 ApiError 按字段显示 */
  onSave: (address: AddressDto, verified: boolean, isDefault: boolean) => Promise<unknown>;
  onCancel: () => void;
};

/**
 * 地址表单（地址簿与结算页共用，变更 iteration-5 #735，UAT E12）：保存前先校验；有标准化建议时让买家采用建议或保留原输入；
 * 校验不可用时提示自行核对。服务端字段错误（含 ZIP 与州不一致）显示在对应字段下。
 * 中国地址（country = CN，cn-#43）：收货人、11 位手机号、省 / 市 / 区三级联动（regionCode）、详细地址、邮编选填；
 * 没有外部校验服务，校验通过即按服务端补齐的省市区名称保存，不出“标准化建议”。
 */
export function AddressForm({ initial, ariaLabel, defaultToggle, onSave, onCancel }: Props) {
  const tg = useTranslations("common");
  const t = useTranslations("account.addressBook");
  const [address, setAddress] = useState<AddressDto>(initial);
  const [isDefault, setIsDefault] = useState(defaultToggle?.checked ?? false);
  const [verify, setVerify] = useState<VerifyResponse | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const china = isChinaAddress(address);

  function set<K extends keyof AddressDto>(k: K, v: string) {
    // 地址变了，原来标的地图位置就不对了（cn-#170）；改收货人、手机号不影响
    setAddress((a) => ({ ...a, ...(k === "line1" ? NO_LOCATION : {}), [k]: v }));
    setVerify(null);
  }

  function handle(e: unknown) {
    if (e instanceof ApiError) {
      const fields = (e.details as { fields?: Record<string, string> } | undefined)?.fields;
      setFieldErrors(fields ?? {});
      setError(fields ? t("fixHighlightedFields") : e.message);
    } else {
      setError(tg("genericError"));
    }
  }

  async function save(a: AddressDto, verified: boolean) {
    setBusy(true);
    try {
      await onSave(a, verified, isDefault);
    } catch (e) {
      setVerify(null);
      handle(e);
    } finally {
      setBusy(false);
    }
  }

  async function submit(ev: FormEvent) {
    ev.preventDefault();
    setBusy(true);
    setError(undefined);
    setFieldErrors({});
    try {
      const r = await accountApi.verifyAddress(address);
      if (china && r.deliverable && r.suggested) {
        await save(r.suggested, true);
      } else if (r.deliverable && r.suggested && oneLine(r.suggested) === oneLine(address).toUpperCase()) {
        await save(r.suggested, true);
      } else {
        setVerify(r);
      }
    } catch (e) {
      handle(e);
    } finally {
      setBusy(false);
    }
  }

  return (
    <form onSubmit={submit} className="space-y-4 vs-card p-6" noValidate aria-label={ariaLabel}>
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      {china ? (
        <>
          <TextField label={t("recipient")} autoComplete="name" required value={address.receiverName ?? ""} error={fieldErrors.receiverName} onChange={(e) => set("receiverName", e.target.value)} />
          <TextField label={t("mobileNumber")} type="tel" inputMode="numeric" autoComplete="tel-national" maxLength={11} required value={address.phone ?? ""} error={fieldErrors.phone} onChange={(e) => set("phone", e.target.value)} />
          <RegionCascade
            value={{ regionCode: address.regionCode ?? "", region: address.region ?? "", city: address.city ?? "", district: address.district ?? "" }}
            error={fieldErrors.regionCode ?? fieldErrors.region}
            onChange={(v) => {
              setAddress((a) => ({ ...a, ...NO_LOCATION, ...v }));
              setVerify(null);
            }}
          />
          <TextField label={t("detailedAddress")} hint={t("detailedAddressHint")} autoComplete="street-address" required value={address.line1 ?? ""} error={fieldErrors.line1} onChange={(e) => set("line1", e.target.value)} />
          <TextField label={t("postalCodeOptional")} inputMode="numeric" autoComplete="postal-code" maxLength={6} value={address.postalCode ?? ""} error={fieldErrors.postalCode} onChange={(e) => set("postalCode", e.target.value)} />
        </>
      ) : (
        <>
        <TextField label={t("fullName")} autoComplete="name" required value={address.receiverName ?? ""} error={fieldErrors.receiverName} onChange={(e) => set("receiverName", e.target.value)} />
        <TextField label={t("phoneNumber")} type="tel" autoComplete="tel" required value={address.phone ?? ""} error={fieldErrors.phone} onChange={(e) => set("phone", e.target.value)} />
        <TextField label={t("streetAddress")} autoComplete="address-line1" required value={address.line1 ?? ""} error={fieldErrors.line1} onChange={(e) => set("line1", e.target.value)} />
        <TextField label={t("aptSuiteUnitOptional")} autoComplete="address-line2" value={address.line2 ?? ""} onChange={(e) => set("line2", e.target.value)} />
        <TextField label={t("city")} autoComplete="address-level2" required value={address.city ?? ""} error={fieldErrors.city} onChange={(e) => set("city", e.target.value)} />
        <div className="flex flex-col gap-1">
          <label htmlFor="region" className="text-sm font-medium">{t.rich("state", { span: () => <span aria-hidden="true">*</span> })}
          </label>
          <select
            id="region"
            required
            autoComplete="address-level1"
            aria-invalid={fieldErrors.region ? true : undefined}
            aria-describedby={fieldErrors.region ? "region-error" : undefined}
            className="min-h-11 rounded-[var(--radius-control)] border border-line px-3"
            value={address.region ?? ""}
            onChange={(e) => set("region", e.target.value)}
          >
            <option value="">{t("selectAState")}</option>
            {US_STATES.map(([code, name]) => (
              <option key={code} value={code}>
                {name}
              </option>
            ))}
          </select>
          {fieldErrors.region && (
            <p id="region-error" className="text-sm text-danger-600">
              {fieldErrors.region}
            </p>
          )}
        </div>
        <TextField label={t("zIPCode")} inputMode="numeric" autoComplete="postal-code" required value={address.postalCode ?? ""} error={fieldErrors.postalCode} onChange={(e) => set("postalCode", e.target.value)} />
        </>
      )}
      {defaultToggle && (
        <label className="flex items-center gap-2 text-sm">
          <input type="checkbox" checked={isDefault} onChange={(e) => setIsDefault(e.target.checked)} />{t("makeThisMyDefaultAddress")}</label>
      )}

      {verify && (
        <div role="status" className="space-y-3 vs-box p-4 text-sm">
          {verify.skipped ? (
            <p>{t("weCouldntVerifyThisAddress")}</p>
          ) : verify.deliverable && verify.suggested ? (
            <p>{t("weFoundAStandardizedVersion")}</p>
          ) : (
            <p>{verify.messages?.[0] ?? t("weCouldntConfirmThisAddress")}</p>
          )}
          {verify.military && <p>{t("weDontShipToAPO")}</p>}
          {verify.poBox && <p>{t("someItemsCantBeDelivered")}</p>}
          <div className="flex flex-wrap gap-2">
            {verify.deliverable && verify.suggested && (
              <Button type="button" loading={busy} onClick={() => save(verify.suggested!, true)}>{t("use", { suggested: oneLine(verify.suggested) })}
              </Button>
            )}
            <Button type="button" variant="secondary" loading={busy} onClick={() => save(address, false)}>{t("keepAsEntered")}</Button>
          </div>
        </div>
      )}

      {!verify && (
        <div className="flex gap-2">
          <Button type="submit" loading={busy}>{t("saveAddress")}</Button>
          <Button type="button" variant="ghost" onClick={onCancel}>{t("cancel")}</Button>
        </div>
      )}
    </form>
  );
}
