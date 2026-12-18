"use client";

import { useEffect, useRef } from "react";

/**
 * 放在原生 details 里：打开时按 Esc 或点击外部收起，Esc 收起后焦点回到 summary。
 * details 自身只能点 summary 开合；弹层式用法（筛选面板）需要这两种常见的关闭方式。
 */
export function DetailsDismiss() {
  const ref = useRef<HTMLSpanElement>(null);
  useEffect(() => {
    const details = ref.current?.closest("details");
    if (!details) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape" || !details.open) return;
      details.open = false;
      details.querySelector("summary")?.focus();
    };
    const onDown = (e: MouseEvent) => {
      if (details.open && !details.contains(e.target as Node)) details.open = false;
    };
    document.addEventListener("keydown", onKey);
    document.addEventListener("mousedown", onDown);
    return () => {
      document.removeEventListener("keydown", onKey);
      document.removeEventListener("mousedown", onDown);
    };
  }, []);
  return <span ref={ref} hidden />;
}
