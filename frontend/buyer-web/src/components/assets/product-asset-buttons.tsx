"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { buyerAssetApi } from "@/lib/buyer-assets";
import { GENERIC_ERROR } from "@/lib/copy";
import { useSession } from "@/lib/session";

function useSignIn(returnTo: string) {
  const router = useRouter();
  return () => router.push(`/login?next=${encodeURIComponent(returnTo)}`);
}

/** 详情页“收藏”（买家端 #4）：详情页是 ISR，状态由浏览器在登录后取；未登录点击去登录。 */
export function FavoriteButton({ productId, returnTo }: { productId: string; returnTo: string }) {
  const session = useSession();
  const signIn = useSignIn(returnTo);
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const signedIn = session.status === "authenticated";

  useEffect(() => {
    if (!signedIn) return;
    let active = true;
    buyerAssetApi
      .state(productId)
      .then((s) => active && setSaved(Boolean(s.favorited)))
      .catch(() => undefined);
    return () => {
      active = false;
    };
  }, [signedIn, productId]);

  const toggle = async () => {
    if (!signedIn) {
      signIn();
      return;
    }
    setBusy(true);
    setMessage(null);
    try {
      if (saved) await buyerAssetApi.removeFavorite(productId);
      else await buyerAssetApi.addFavorite(productId);
      setSaved(!saved);
    } catch (e) {
      if (e instanceof ApiError && e.isUnauthenticated) signIn();
      else setMessage(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="space-y-1">
      <Button variant="secondary" aria-pressed={saved} loading={busy} onClick={toggle} data-testid="favorite-button">
        {saved ? "Saved to favorites" : "Save to favorites"}
      </Button>
      {message && (
        <p role="alert" className="text-sm text-danger-600">
          {message}
        </p>
      )}
    </div>
  );
}

/** 详情页“到货通知”（买家端 #4）：只在无货的实物商品上显示。订阅说明写清楚发什么、发几次。 */
export function StockAlertButton({
  productId,
  offerId,
  returnTo,
}: {
  productId: string;
  offerId: string;
  returnTo: string;
}) {
  const session = useSession();
  const signIn = useSignIn(returnTo);
  const [waiting, setWaiting] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const signedIn = session.status === "authenticated";

  useEffect(() => {
    if (!signedIn) return;
    let active = true;
    buyerAssetApi
      .state(productId, offerId)
      .then((s) => active && setWaiting(Boolean(s.stockAlertWaiting)))
      .catch(() => undefined);
    return () => {
      active = false;
    };
  }, [signedIn, productId, offerId]);

  const run = async (action: () => Promise<unknown>, next: boolean) => {
    if (!signedIn) {
      signIn();
      return;
    }
    setBusy(true);
    setMessage(null);
    try {
      await action();
      setWaiting(next);
    } catch (e) {
      if (e instanceof ApiError && e.isUnauthenticated) signIn();
      else setMessage(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="space-y-1" data-testid="stock-alert">
      {waiting ? (
        <>
          <p className="text-sm font-medium">We&apos;ll email you when this item is back in stock.</p>
          <Button
            variant="ghost"
            loading={busy}
            onClick={() => run(() => buyerAssetApi.cancelStockAlert(offerId), false)}
          >
            Cancel alert
          </Button>
        </>
      ) : (
        <>
          <Button
            variant="secondary"
            className="w-full"
            loading={busy}
            onClick={() => run(() => buyerAssetApi.subscribeStockAlert(productId, offerId), true)}
          >
            Email me when it&apos;s back
          </Button>
          <p className="text-xs text-ink-muted">
            We&apos;ll send one email if this item comes back within 90 days. It doesn&apos;t reserve an item for you.
          </p>
        </>
      )}
      {message && (
        <p role="alert" className="text-sm text-danger-600">
          {message}
        </p>
      )}
    </div>
  );
}
