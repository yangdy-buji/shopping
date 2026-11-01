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

export function useSession(): SessionState {
  const [state, setState] = useState<SessionState>({ status: "loading" });
  useEffect(() => {
    let active = true;
    request<BuyerSession>("/api/buyer/v1/auth/session")
      .then((session) => active && setState({ status: "authenticated", session }))
      .catch((e: unknown) => {
        if (!active) return;
        if (e instanceof ApiError && (e.isUnauthenticated || e.status === 404)) setState({ status: "anonymous" });
        else setState({ status: "error", error: e as ApiError });
      });
    return () => {
      active = false;
    };
  }, []);
  return state;
}
