"use client";

import { useTranslations } from "next-intl";
import { useEffect, useId, useRef, useState } from "react";
import { Button } from "@/components/ui/button";

/**
 * 阿里云验证码 2.0（Web / H5 V3 架构，中国站，cn-#98）：站点 key 为“身份标:场景 ID”。官方要求脚本从阿里云 CDN 动态加载、不能自托管，
 * 且只在后端要求验证时才加载。通过后 success 回调给出 captchaVerifyParam，原样作为令牌交后端校验（一次性）。
 */
export const ALIYUN_CAPTCHA_SCRIPT = "https://o.alicdn.com/captcha-frontend/aliyunCaptcha/AliyunCaptcha.js";

/** Turnstile 的站点 key 不含冒号（lib/site.ts 按提供方校验格式）。 */
export function isAliyunSiteKey(siteKey: string): boolean {
  return siteKey.includes(":");
}

type InitAliyunCaptcha = (options: Record<string, unknown>) => void;

declare global {
  interface Window {
    AliyunCaptchaConfig?: { region: string; prefix: string };
    initAliyunCaptcha?: InitAliyunCaptcha;
  }
}

let loading: Promise<InitAliyunCaptcha> | undefined;

function loadAliyunCaptcha(prefix: string): Promise<InitAliyunCaptcha> {
  if (window.initAliyunCaptcha) return Promise.resolve(window.initAliyunCaptcha);
  if (!loading) {
    // 必须在脚本加载之前设置
    window.AliyunCaptchaConfig = { region: "cn", prefix };
    loading = new Promise((resolve, reject) => {
      const script = document.createElement("script");
      script.src = ALIYUN_CAPTCHA_SCRIPT;
      script.async = true;
      const fail = () => {
        loading = undefined;
        script.remove();
        reject(new Error("aliyun captcha failed to load"));
      };
      script.onload = () => (window.initAliyunCaptcha ? resolve(window.initAliyunCaptcha) : fail());
      script.onerror = fail;
      document.head.appendChild(script);
    });
  }
  return loading;
}

/** 自动弹出时，这么久还没加载好就按失败处理，不让页面一直转圈。 */
const OPEN_TIMEOUT_MS = 10_000;

interface AliyunCaptchaInstance {
  show?: () => void;
}

/**
 * 缺省点按钮弹出验证；autoOpen 时加载好直接弹出、页面上不显示按钮（cn-#155）。通过后回调 onToken，弹出或加载失败时回调 onOpened。
 * 换新令牌时由调用方换 key 重建。
 */
export function AliyunCaptchaWidget({ siteKey, onToken, autoOpen = false, onOpened }: {
  siteKey: string;
  onToken: (token: string | undefined) => void;
  autoOpen?: boolean;
  onOpened?: () => void;
}) {
  const tr = useTranslations("challenge.challenge");
  // useId 含冒号等字符，不能直接用在选择器里
  const id = `captcha-${useId().replace(/[^A-Za-z0-9_-]/g, "")}`;
  const [state, setState] = useState<"loading" | "ready" | "passed" | "failed">("loading");
  const callback = useRef(onToken);
  const opened = useRef(onOpened);
  useEffect(() => {
    callback.current = onToken;
    opened.current = onOpened;
  });

  useEffect(() => {
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const update = (s: "ready" | "failed") => {
      clearTimeout(timer);
      if (cancelled) return;
      setState(s);
      opened.current?.();
    };
    if (autoOpen) timer = setTimeout(() => update("failed"), OPEN_TIMEOUT_MS);
    const [prefix, sceneId] = siteKey.split(":");
    loadAliyunCaptcha(prefix)
      .then((init) => {
        if (cancelled) return;
        init({
          SceneId: sceneId,
          mode: "popup",
          element: `#${id}-box`,
          button: `#${id}-button`,
          language: "cn",
          success: (param: string) => {
            if (cancelled) return;
            setState("passed");
            callback.current(param);
          },
          getInstance: (instance: AliyunCaptchaInstance) => {
            if (cancelled) return;
            // 官方要求用实例的 show 弹出，模拟点击按钮可能被判为机器人
            if (autoOpen) instance.show?.();
            update("ready");
          },
          onError: () => update("failed"),
        });
      })
      .catch(() => update("failed"));
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [id, siteKey, autoOpen]);

  return (
    <div className="space-y-2" data-testid="challenge">
      {!autoOpen && <p className="text-sm">{tr("pleaseConfirmYoureNotA")}</p>}
      <div id={`${id}-box`} />
      {autoOpen ? (
        // 组件初始化必须有触发按钮，自动弹出时藏起来
        <button id={`${id}-button`} type="button" hidden />
      ) : (
        <Button id={`${id}-button`} type="button" variant="secondary" className="w-full" disabled={state !== "ready"}>
          {state === "passed" ? tr("verified") : tr("startVerification")}
        </Button>
      )}
      {state === "failed" && (
        <p role="alert" className="text-sm text-danger-600">{tr("theSecurityCheckCouldntLoad")}</p>
      )}
    </div>
  );
}
