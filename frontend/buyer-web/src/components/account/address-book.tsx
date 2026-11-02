"use client";

import { ApiError } from "@yuanyuan/api-client";
import { useCallback, useEffect, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { TextField } from "@/components/ui/text-field";
import { accountApi, US_STATES, type AddressDto, type AddressResponse, type VerifyResponse } from "@/lib/account";
import { GENERIC_ERROR } from "@/lib/copy";

const EMPTY: AddressDto = { receiverName: "", phone: "", country: "US", region: "", city: "", line1: "", line2: "", postalCode: "" };

type Editing = { id?: string; version?: number; isDefault: boolean; address: AddressDto };

function oneLine(a?: AddressDto) {
  if (!a) return "";
  return [a.line1, a.line2, `${a.city}, ${a.region} ${a.postalCode}`].filter(Boolean).join(", ");
}

/** 地址簿：保存前先校验；有标准化建议时让买家选择采用建议或保留原输入；校验不可用时提示自行核对。 */
export function AddressBook() {
  const [items, setItems] = useState<AddressResponse[] | null>(null);
  const [loadError, setLoadError] = useState<unknown>();
  const [editing, setEditing] = useState<Editing | null>(null);
  const [verify, setVerify] = useState<VerifyResponse | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);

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

  function set<K extends keyof AddressDto>(k: K, v: string) {
    setEditing((e) => (e ? { ...e, address: { ...e.address, [k]: v } } : e));
    setVerify(null);
  }

  function handle(e: unknown) {
    if (e instanceof ApiError) {
      const fields = (e.details as { fields?: Record<string, string> } | undefined)?.fields;
      setFieldErrors(fields ?? {});
      setError(fields ? "Please fix the highlighted fields." : e.message);
    } else {
      setError(GENERIC_ERROR);
    }
  }

  async function submit(ev: FormEvent) {
    ev.preventDefault();
    if (!editing) return;
    setBusy(true);
    setError(undefined);
    setFieldErrors({});
    try {
      const r = await accountApi.verifyAddress(editing.address);
      if (r.deliverable && r.suggested && oneLine(r.suggested) === oneLine(editing.address).toUpperCase()) {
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

  async function save(address: AddressDto, verified: boolean) {
    if (!editing) return;
    setBusy(true);
    try {
      if (editing.id) await accountApi.updateAddress(editing.id, address, verified, editing.isDefault, editing.version ?? 0);
      else await accountApi.createAddress(address, verified, editing.isDefault);
      setEditing(null);
      setVerify(null);
      load();
    } catch (e) {
      handle(e);
    } finally {
      setBusy(false);
    }
  }

  async function remove(id: string) {
    await accountApi.deleteAddress(id).then(load).catch(handle);
  }

  if (loadError) return <ErrorState error={loadError} onRetry={load} />;
  if (!items) return <PageSkeleton />;

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <h1 className="text-2xl font-semibold">Your addresses</h1>
        {!editing && items.length < 20 && (
          <Button onClick={() => setEditing({ isDefault: items.length === 0, address: { ...EMPTY } })}>Add address</Button>
        )}
      </div>
      {error && !editing && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}

      {editing && (
        <form onSubmit={submit} className="space-y-4 rounded-lg border border-line p-6" noValidate aria-label={editing.id ? "Edit address" : "New address"}>
          {error && (
            <p role="alert" className="text-sm text-danger-600">
              {error}
            </p>
          )}
          <TextField label="Full name" autoComplete="name" required value={editing.address.receiverName ?? ""} error={fieldErrors.receiverName} onChange={(e) => set("receiverName", e.target.value)} />
          <TextField label="Phone number" type="tel" autoComplete="tel" required value={editing.address.phone ?? ""} error={fieldErrors.phone} onChange={(e) => set("phone", e.target.value)} />
          <TextField label="Street address" autoComplete="address-line1" required value={editing.address.line1 ?? ""} error={fieldErrors.line1} onChange={(e) => set("line1", e.target.value)} />
          <TextField label="Apt, suite, unit (optional)" autoComplete="address-line2" value={editing.address.line2 ?? ""} onChange={(e) => set("line2", e.target.value)} />
          <TextField label="City" autoComplete="address-level2" required value={editing.address.city ?? ""} error={fieldErrors.city} onChange={(e) => set("city", e.target.value)} />
          <div className="flex flex-col gap-1">
            <label htmlFor="region" className="text-sm font-medium">
              State <span aria-hidden="true">*</span>
            </label>
            <select
              id="region"
              required
              autoComplete="address-level1"
              aria-invalid={fieldErrors.region ? true : undefined}
              aria-describedby={fieldErrors.region ? "region-error" : undefined}
              className="min-h-11 rounded-[var(--radius-control)] border border-line px-3"
              value={editing.address.region ?? ""}
              onChange={(e) => set("region", e.target.value)}
            >
              <option value="">Select a state</option>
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
          <TextField label="ZIP code" inputMode="numeric" autoComplete="postal-code" required value={editing.address.postalCode ?? ""} error={fieldErrors.postalCode} onChange={(e) => set("postalCode", e.target.value)} />
          <label className="flex items-center gap-2 text-sm">
            <input type="checkbox" checked={editing.isDefault} onChange={(e) => setEditing({ ...editing, isDefault: e.target.checked })} />
            Make this my default address
          </label>

          {verify && (
            <div role="status" className="space-y-3 rounded border border-line p-4 text-sm">
              {verify.skipped ? (
                <p>We couldn&apos;t verify this address right now. Please double-check it before saving.</p>
              ) : verify.deliverable && verify.suggested ? (
                <p>We found a standardized version of your address.</p>
              ) : (
                <p>{verify.messages?.[0] ?? "We couldn't confirm this address. Please check it."}</p>
              )}
              {verify.military && <p>We don&apos;t ship to APO/FPO/DPO addresses yet.</p>}
              {verify.poBox && <p>Some items can&apos;t be delivered to a PO Box.</p>}
              <div className="flex flex-wrap gap-2">
                {verify.deliverable && verify.suggested && (
                  <Button type="button" loading={busy} onClick={() => save(verify.suggested!, true)}>
                    Use {oneLine(verify.suggested)}
                  </Button>
                )}
                <Button type="button" variant="secondary" loading={busy} onClick={() => save(editing.address, false)}>
                  Keep as entered
                </Button>
              </div>
            </div>
          )}

          {!verify && (
            <div className="flex gap-2">
              <Button type="submit" loading={busy}>
                Save address
              </Button>
              <Button type="button" variant="ghost" onClick={() => { setEditing(null); setVerify(null); setError(undefined); }}>
                Cancel
              </Button>
            </div>
          )}
        </form>
      )}

      {items.length === 0 && !editing ? (
        <EmptyState title="No saved addresses" description="Add an address to check out faster." />
      ) : (
        <ul className="grid gap-4 sm:grid-cols-2">
          {items.map((a) => (
            <li key={a.id} className="rounded-lg border border-line p-4">
              <p className="font-medium">
                {a.address?.receiverName} {a.isDefault && <span className="ml-2 rounded bg-surface-muted px-2 py-0.5 text-xs">Default</span>}
              </p>
              <p className="text-sm text-ink-muted">{oneLine(a.address)}</p>
              <div className="mt-3 flex gap-3 text-sm">
                <button className="underline" onClick={() => setEditing({ id: a.id, version: a.version, isDefault: a.isDefault ?? false, address: { ...EMPTY, ...a.address } })}>
                  Edit
                </button>
                <button className="underline" onClick={() => remove(a.id!)}>
                  Delete
                </button>
              </div>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
