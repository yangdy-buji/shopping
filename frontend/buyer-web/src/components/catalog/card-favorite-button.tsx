"use client";

import { ApiError } from "@yuanyuan/api-client";
import clsx from "clsx";
import { useState } from "react";
import { buyerAssetApi } from "@/lib/buyer-assets";
import { useTranslations } from "next-intl";

/**
 * 商品卡上的收藏按钮（VS Mall 改版 #627）：列表一页 24 张卡，不逐张查收藏状态（避免 24 个请求），初始显示未收藏；
 * 点击即收藏（PUT 幂等，已收藏过也不会重复），再点取消。未登录（接口 401）去登录并带回当前页。完整状态在详情页与“收藏”页。
 */
export function CardFavoriteButton({ productId, title, subtle = false }: { productId: string; title: string; /** 中国站商品卡：无阴影、小一号（cn-#113） */ subtle?: boolean }) {
  const t = useTranslations("catalog.cardFavorite");
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);

  const signIn = () => {
    const back = `${window.location.pathname}${window.location.search}`;
    // 整页跳转：卡片也在测试与无 App Router 上下文的地方渲染，不用 useRouter；登录页本来就是整页加载
    // eslint-disable-next-line @next/next/no-location-assign-relative-destination
    window.location.href = `/login?next=${encodeURIComponent(back)}`;
  };

  // 不在每张卡上取会话（useSession 每次挂载都会请求一次）：直接调用，未登录时后端返回 401 再去登录
  const toggle = async () => {
    setBusy(true);
    try {
      if (saved) await buyerAssetApi.removeFavorite(productId);
      else await buyerAssetApi.addFavorite(productId);
      setSaved(!saved);
    } catch (e) {
      if (e instanceof ApiError && e.isUnauthenticated) signIn();
    } finally {
      setBusy(false);
    }
  };

  return (
    <button
      type="button"
      onClick={toggle}
      disabled={busy}
      aria-pressed={saved}
      aria-label={saved ? t("removeFromSaved", { title }) : t("save", { title })}
      data-testid="card-favorite"
      className={clsx(
        "flex items-center justify-center rounded-full text-ink transition-colors duration-150 hover:text-brand-700 disabled:opacity-60",
        subtle ? "h-10 w-10 bg-surface/80 hover:bg-surface" : "h-11 w-11 bg-surface shadow-[0_2px_8px_rgba(58,42,34,0.16)] hover:bg-brand-50",
      )}
    >
      <svg
        width="20"
        height="20"
        viewBox="0 0 24 24"
        fill={saved ? "currentColor" : "none"}
        stroke="currentColor"
        strokeWidth="1.8"
        aria-hidden="true"
        focusable="false"
      >
        <path d="M12 20s-7-4.5-7-10a4 4 0 0 1 7-2.5A4 4 0 0 1 19 10c0 5.5-7 10-7 10z" />
      </svg>
    </button>
  );
}
