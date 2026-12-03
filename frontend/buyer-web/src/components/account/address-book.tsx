"use client";

import { ApiError } from "@yuanyuan/api-client";
import { useCallback, useEffect, useState } from "react";
import { AddressForm, oneLine, useEmptyAddress } from "@/components/account/address-form";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { accountApi, type AddressDto, type AddressResponse } from "@/lib/account";
import { useTranslations } from "next-intl";

type Editing = { id?: string; version?: number; isDefault: boolean; address: AddressDto };

/** 地址簿：保存前先校验；有标准化建议时让买家选择采用建议或保留原输入；校验不可用时提示自行核对（表单与结算页共用 AddressForm）。 */
export function AddressBook() {
  const tg = useTranslations("common");
  const t = useTranslations("account.addressBook");
  const empty = useEmptyAddress();
  const [items, setItems] = useState<AddressResponse[] | null>(null);
  const [loadError, setLoadError] = useState<unknown>();
  const [editing, setEditing] = useState<Editing | null>(null);
  const [error, setError] = useState<string>();

  const load = useCallback(() => {
    accountApi
      .addresses()
      .then((r) => {
        setLoadError(undefined);
        setItems(r);
      })
      .catch(setLoadError);
  }, []);
  useEffect(load, [load]);

  async function save(address: AddressDto, verified: boolean, isDefault: boolean) {
    if (!editing) return;
    if (editing.id) await accountApi.updateAddress(editing.id, address, verified, isDefault, editing.version ?? 0);
    else await accountApi.createAddress(address, verified, isDefault);
    setEditing(null);
    load();
  }

  async function remove(id: string) {
    setError(undefined);
    await accountApi
      .deleteAddress(id)
      .then(load)
      .catch((e) => setError(e instanceof ApiError ? e.message : tg("genericError")));
  }

  if (loadError) return <ErrorState error={loadError} onRetry={load} />;
  if (!items) return <PageSkeleton />;

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("yourAddresses")}</h1>
        {!editing && items.length < 20 && (
          <Button onClick={() => setEditing({ isDefault: items.length === 0, address: { ...empty } })}>{t("addAddress")}</Button>
        )}
      </div>
      {error && !editing && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}

      {editing && (
        <AddressForm
          key={editing.id ?? "new"}
          initial={editing.address}
          ariaLabel={editing.id ? t("editAddress") : t("newAddress")}
          defaultToggle={{ checked: editing.isDefault }}
          onSave={save}
          onCancel={() => setEditing(null)}
        />
      )}

      {items.length === 0 && !editing ? (
        <EmptyState title={t("noSavedAddresses")} description={t("addAnAddressToCheck")} />
      ) : (
        <ul className="grid gap-4 sm:grid-cols-2">
          {items.map((a) => (
            <li key={a.id} className="rounded-lg border border-line p-4">
              <p className="font-medium">
                {a.address?.receiverName} {a.isDefault && <span className="ml-2 rounded bg-surface-muted px-2 py-0.5 text-xs">{t("default")}</span>}
              </p>
              <p className="text-sm text-ink-muted">{oneLine(a.address)}</p>
              <div className="mt-3 flex gap-3 text-sm">
                <button className="underline" onClick={() => setEditing({ id: a.id, version: a.version, isDefault: a.isDefault ?? false, address: { ...empty, ...a.address } })}>{t("edit")}</button>
                <button className="underline" onClick={() => remove(a.id!)}>{t("delete")}</button>
              </div>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
