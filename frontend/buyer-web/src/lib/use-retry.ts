"use client";

import { useState } from "react";

/**
 * 加载失败后的“重试”（review 2026-12-19）：把返回的 attempt 放进取数 effect 的依赖；retry 先清掉错误（页面回到骨架屏），
 * 再让 effect 重跑一次。用于取数逻辑写在 effect 里、没有现成 load 函数的页面，配合 ErrorState 的 onRetry。
 */
export function useRetry(clearError: () => void): readonly [attempt: number, retry: () => void] {
  const [attempt, setAttempt] = useState(0);
  const retry = () => {
    clearError();
    setAttempt((n) => n + 1);
  };
  return [attempt, retry] as const;
}
