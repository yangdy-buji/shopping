"use client";

import { ApiError } from "@yuanyuan/api-client";
import { useTranslations } from "next-intl";
import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { AliyunCaptchaWidget, isAliyunSiteKey } from "./aliyun-captcha";

/**
 * 人机验证（Cloudflare Turnstile，一期收尾 A6，设计变更 iteration-4 #300、#301；中国站为阿里云验证码，cn-#98）：
 * - 站点 key 来自运行时设置（/site/settings，未启用为空）；未启用时不加载任何第三方脚本，后端 CHALLENGE 按“稍后再试”提示。
 * - 只有后端返回需要挑战（RISK_CHALLENGE_REQUIRED / PROMO_CODE_CHALLENGE_REQUIRED，且不是“稍后再试”的 Retry-After 形态）时才渲染组件，
 *   买家完成后带令牌重试；令牌一次性，用过即重置组件。
 */
const ChallengeContext = createContext<string | undefined>(undefined);

export function ChallengeProvider({ siteKey, children }: { siteKey?: string; children: ReactNode }) {
  return <ChallengeContext.Provider value={siteKey}>{children}</ChallengeContext.Provider>;
}

export function useChallengeSiteKey(): string | undefined {
  return useContext(ChallengeContext);
}

const CHALLENGE_CODES = new Set(["RISK_CHALLENGE_REQUIRED", "PROMO_CODE_CHALLENGE_REQUIRED"]);

/** 错误是否要求完成人机验证后重试（未启用人机验证时恒 false，沿用错误文案“稍后再试”）。 */
export function needsChallenge(e: unknown, siteKey: string | undefined): boolean {
  if (!siteKey || !(e instanceof ApiError) || !CHALLENGE_CODES.has(e.code)) return false;
  return e.details?.retryAfterSeconds === undefined || e.details?.challengeProvider !== undefined;
}

export const TURNSTILE_SCRIPT = "https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit";

interface TurnstileApi {
  render: (el: HTMLElement, options: Record<string, unknown>) => string;
  remove: (id: string) => void;
}

declare global {
  interface Window {
    turnstile?: TurnstileApi;
  }
}

let loading: Promise<TurnstileApi> | undefined;

function loadTurnstile(): Promise<TurnstileApi> {
  if (typeof window === "undefined") return Promise.reject(new Error("no window"));
  if (window.turnstile) return Promise.resolve(window.turnstile);
  if (!loading) {
    loading = new Promise((resolve, reject) => {
      const script = document.createElement("script");
      script.src = TURNSTILE_SCRIPT;
      script.async = true;
      script.defer = true;
      script.onload = () => (window.turnstile ? resolve(window.turnstile) : reject(new Error("turnstile missing")));
      script.onerror = () => {
        loading = undefined;
        reject(new Error("turnstile failed to load"));
      };
      document.head.appendChild(script);
    });
  }
  return loading;
}

/**
 * Turnstile 组件：拿到令牌回调 onToken；过期或出错时回调 onToken(undefined)。
 */
export function TurnstileWidget({ siteKey, onToken }: { siteKey: string; onToken: (token: string | undefined) => void }) {
  const tr = useTranslations("challenge.challenge");
  const ref = useRef<HTMLDivElement>(null);
  const [failed, setFailed] = useState(false);
  const callback = useRef(onToken);
  useEffect(() => {
    callback.current = onToken;
  });

  useEffect(() => {
    let widget: string | undefined;
    let cancelled = false;
    loadTurnstile()
      .then((api) => {
        if (cancelled || !ref.current) return;
        widget = api.render(ref.current, {
          sitekey: siteKey,
          callback: (t: string) => callback.current(t),
          "expired-callback": () => callback.current(undefined),
          "error-callback": () => callback.current(undefined),
        });
      })
      .catch(() => setFailed(true));
    return () => {
      cancelled = true;
      if (widget && window.turnstile) window.turnstile.remove(widget);
    };
  }, [siteKey]);

  return (
    <div className="space-y-2" data-testid="challenge">
      <p className="text-sm">{tr("pleaseConfirmYoureNotA")}</p>
      <div ref={ref} />
      {failed && (
        <p role="alert" className="text-sm text-danger-600">{tr("theSecurityCheckCouldntLoad")}</p>
      )}
    </div>
  );
}

function ChallengeWidget({ autoOpen, onOpened, ...props }: {
  siteKey: string;
  onToken: (token: string | undefined) => void;
  autoOpen: boolean;
  onOpened: () => void;
}) {
  return isAliyunSiteKey(props.siteKey) ? (
    <AliyunCaptchaWidget {...props} autoOpen={autoOpen} onOpened={onOpened} />
  ) : (
    <TurnstileWidget {...props} />
  );
}

/**
 * 表单内使用的人机验证状态：出错时 {@link ChallengeState.handle} 判断是否需要挑战；需要时渲染 {@link ChallengeState.widget}；
 * 提交时取 {@link ChallengeState.token}，用过调用 reset。
 */
export interface ChallengeState {
  required: boolean;
  token?: string;
  /**
   * 错误要求人机验证时返回 true 并显示组件。给了 retry 时一步完成（cn-#155）：阿里云验证码直接弹出，通过后带令牌自动调用 retry，
   * 买家不用再点一次；没给时由表单读 token 后自己重新提交。
   */
  handle: (e: unknown, retry?: (token: string) => void) => boolean;
  /** 正在加载验证，还没弹出来。 */
  opening: boolean;
  /** 令牌用过：换一个新的组件，仍要求验证。 */
  reset: () => void;
  /** 这一步不再要求验证（令牌已用掉且请求已处理、或切换了表单）；后端再要求时重新出现。 */
  clear: () => void;
  widget: ReactNode;
}

export function useChallenge(): ChallengeState {
  const siteKey = useChallengeSiteKey();
  const [required, setRequired] = useState(false);
  const [token, setToken] = useState<string>();
  const [round, setRound] = useState(0);
  const [opening, setOpening] = useState(false);
  const [autoOpen, setAutoOpen] = useState(false);
  const pending = useRef<((token: string) => void) | undefined>(undefined);
  const onToken = (value: string | undefined) => {
    const retry = pending.current;
    if (!retry) return setToken(value);
    if (!value) return;
    pending.current = undefined;
    retry(value);
  };
  return {
    required,
    token,
    opening,
    handle: (e: unknown, retry?: (token: string) => void) => {
      if (!needsChallenge(e, siteKey)) return false;
      pending.current = retry;
      setAutoOpen(!!retry);
      setOpening(!!retry && !!siteKey && isAliyunSiteKey(siteKey));
      setRequired(true);
      setToken(undefined);
      setRound((r) => r + 1);
      return true;
    },
    reset: () => {
      setToken(undefined);
      setRound((r) => r + 1);
    },
    clear: () => {
      pending.current = undefined;
      setOpening(false);
      setRequired(false);
      setToken(undefined);
      setRound((r) => r + 1);
    },
    widget: required && siteKey ? <ChallengeWidget key={round} siteKey={siteKey} onToken={onToken} autoOpen={autoOpen} onOpened={() => setOpening(false)} /> : null,
  };
}
