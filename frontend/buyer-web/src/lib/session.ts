"use client";

import { ApiError, request } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";

/** 当前买家会话（GET /api/buyer/v1/auth/session；未登录返回 401）。 */
export interface BuyerSession {
  userId: string;
  displayName: string;
}

export type SessionState =
  | { status: "loading" }
  | { status: "anonymous" }
  | { status: "authenticated"; session: BuyerSession }
  | { status: "error"; error: ApiError };

/** 登录、登出后广播（变更 iteration-5 #696）：常驻布局里的组件（页头账号入口）不会因换页重新挂载，靠它重读会话。 */
export const SESSION_CHANGED_EVENT = "vs:session-changed";

export function notifySessionChanged(): void {
  if (typeof window !== "undefined") window.dispatchEvent(new Event(SESSION_CHANGED_EVENT));
}

export function useSession(): SessionState {
  const [state, setState] = useState<SessionState>({ status: "loading" });
  useEffect(() => {
    let active = true;
    const load = () => {
      request<BuyerSession>("/api/buyer/v1/auth/session")
        .then((session) => active && setState({ status: "authenticated", session }))
        .catch((e: unknown) => {
          if (!active) return;
          if (e instanceof ApiError && (e.isUnauthenticated || e.status === 404)) setState({ status: "anonymous" });
          else setState({ status: "error", error: e as ApiError });
        });
    };
    load();
    window.addEventListener(SESSION_CHANGED_EVENT, load);
    return () => {
      active = false;
      window.removeEventListener(SESSION_CHANGED_EVENT, load);
    };
  }, []);
  return state;
}
