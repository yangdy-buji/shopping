"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { GENERIC_ERROR } from "@/lib/copy";
import { cardLabel, expiryLabel, paymentMethodApi, type SavedPaymentMethod } from "@/lib/payment-methods";

/**
 * 账号 · 支付方式（买家端“已保存的支付方式”，切片 P A28）：查看已保存的卡、设为默认、删除。卡在结算页付款时勾选“保存此卡”保存。
 */
export function PaymentMethods() {
  const [items, setItems] = useState<SavedPaymentMethod[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  const load = useCallback(() => {
    paymentMethodApi.list().then((list) => {
      setError(null);
      setItems(list);
    }, setError);
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const act = async (id: string, fn: () => Promise<void>, done: string) => {
    setBusy(id);
    setMessage(null);
    try {
      await fn();
      setMessage(done);
      load();
    } catch (e) {
      setMessage(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(null);
    }
  };

  if (error && !items) return <ErrorState error={error} onRetry={load} />;
  if (!items) return <PageSkeleton />;
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Payment methods</h1>
      {message && (
        <p role="status" className="text-sm">
          {message}
        </p>
      )}
      {items.length === 0 ? (
        <EmptyState title="No saved cards" description="Check “Save this card” when you pay to use it again next time." />
      ) : (
        <ul className="space-y-3">
          {items.map((m) => (
            <li key={m.id} className="flex items-center justify-between gap-4 rounded-lg border border-line p-4">
              <div className="space-y-1">
                <p className="font-medium">
                  {cardLabel(m)}
                  {m.isDefault && <span className="ml-2 rounded bg-surface-muted px-2 py-0.5 text-xs text-brand-700">Default</span>}
                </p>
                <p className="text-sm text-ink-muted">{expiryLabel(m)}</p>
              </div>
              <div className="flex gap-2">
                {!m.isDefault && (
                  <Button
                    variant="secondary"
                    loading={busy === m.id}
                    onClick={() => act(m.id ?? "", () => paymentMethodApi.setDefault(m.id ?? ""), "Default card updated.")}
                  >
                    Make default
                  </Button>
                )}
                <Button
                  variant="secondary"
                  loading={busy === m.id}
                  aria-label={`Remove ${cardLabel(m)}`}
                  onClick={() => act(m.id ?? "", () => paymentMethodApi.remove(m.id ?? ""), "Card removed.")}
                >
                  Remove
                </Button>
              </div>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
