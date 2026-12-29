"use client";

import { useEffect, useState } from "react";
import { passkeySupported } from "@/lib/passkey";

/** 本机能否用指纹 / 面容登录；判断完成前为 undefined（服务端渲染不知道设备情况）。 */
export function usePasskeySupported(enabled = true): boolean | undefined {
  const [supported, setSupported] = useState<boolean>();
  useEffect(() => {
    if (!enabled) return;
    let alive = true;
    passkeySupported().then((ok) => alive && setSupported(ok));
    return () => {
      alive = false;
    };
  }, [enabled]);
  return enabled ? supported : false;
}
