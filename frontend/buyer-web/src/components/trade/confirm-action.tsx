"use client";

import { useState } from "react";
import { Button } from "@/components/ui/button";

/** 不可撤销操作的就地二次确认（取消订单 iteration-5 #838、删除订单 cn-#130）：先问一句再调接口，不弹窗。 */
export function ConfirmAction({
  label,
  question,
  yes,
  no,
  testId,
  variant = "secondary",
  onConfirm,
}: {
  label: string;
  question: string;
  yes: string;
  no: string;
  testId: string;
  variant?: "secondary" | "ghost";
  onConfirm: () => Promise<void>;
}) {
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);
  if (!asking) {
    return (
      <Button variant={variant} onClick={() => setAsking(true)}>
        {label}
      </Button>
    );
  }
  const confirm = async () => {
    setBusy(true);
    try {
      await onConfirm();
    } finally {
      setBusy(false);
      setAsking(false);
    }
  };
  return (
    <div role="group" aria-label={label} className="flex basis-full flex-col gap-2 vs-box p-3" data-testid={testId}>
      <p className="text-sm">{question}</p>
      <div className="flex gap-2">
        <Button variant="secondary" loading={busy} disabled={busy} onClick={confirm}>
          {yes}
        </Button>
        <Button variant="ghost" disabled={busy} onClick={() => setAsking(false)}>
          {no}
        </Button>
      </div>
    </div>
  );
}
