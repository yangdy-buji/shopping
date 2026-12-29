import type { BuyerComponents } from "@yuanyuan/api-client";
import { inWechatBrowser } from "./device";

type S = BuyerComponents["schemas"];
type LoginOptions = S["PasskeyLoginOptionsResponse"];
type RegistrationOptions = S["PasskeyRegistrationOptionsResponse"];

/**
 * 通行密钥（指纹 / 面容登录，cn-#152）的浏览器部分。二进制与 base64url 互转自己做：
 * parseCreationOptionsFromJSON、toJSON 在较旧的手机浏览器里没有。
 */

/** 本机能不能用：安全页面、有指纹 / 面容 / 锁屏密码。微信内置浏览器先不开放，实测可用再打开。 */
export async function passkeySupported(): Promise<boolean> {
  try {
    if (typeof window === "undefined" || !window.isSecureContext || inWechatBrowser()) return false;
    if (!window.PublicKeyCredential || !navigator.credentials) return false;
    return await window.PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable();
  } catch {
    return false;
  }
}

const nameOf = (e: unknown) => (e as { name?: unknown } | null)?.name;

/** 买家取消、超时，或本机没有可用的通行密钥：浏览器不区分，统一是这一种。 */
export function passkeyCancelled(e: unknown): boolean {
  return nameOf(e) === "NotAllowedError" || nameOf(e) === "AbortError";
}

/** 本机已经开通过（excludeCredentials 命中）。 */
export function passkeyExists(e: unknown): boolean {
  return nameOf(e) === "InvalidStateError";
}

export function fromBase64Url(s: string): Uint8Array<ArrayBuffer> {
  const raw = atob(s.replace(/-/g, "+").replace(/_/g, "/"));
  const out = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) out[i] = raw.charCodeAt(i);
  return out;
}

export function toBase64Url(b: ArrayBuffer): string {
  let raw = "";
  for (const v of new Uint8Array(b)) raw += String.fromCharCode(v);
  return btoa(raw).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** 弹出系统的指纹 / 面容确认，返回提交给登录接口的内容；signal 取消时抛 AbortError。 */
export async function getPasskey(o: LoginOptions, signal: AbortSignal): Promise<S["PasskeyLoginRequest"]> {
  const c = (await navigator.credentials.get({
    signal,
    publicKey: {
      challenge: fromBase64Url(o.challenge!),
      rpId: o.rpId,
      timeout: o.timeoutSeconds! * 1000,
      userVerification: "required",
    },
  })) as PublicKeyCredential;
  const r = c.response as AuthenticatorAssertionResponse;
  return {
    credentialId: toBase64Url(c.rawId),
    userHandle: r.userHandle ? toBase64Url(r.userHandle) : undefined,
    clientDataJSON: toBase64Url(r.clientDataJSON),
    authenticatorData: toBase64Url(r.authenticatorData),
    signature: toBase64Url(r.signature),
  };
}

/** 在本机创建通行密钥。必须直接由点击触发：苹果浏览器在点击之后又等了几个请求时会拒绝，所以参数要提前取好。 */
export async function createPasskey(o: RegistrationOptions): Promise<S["PasskeyRegisterRequest"]> {
  const c = (await navigator.credentials.create({
    publicKey: {
      challenge: fromBase64Url(o.challenge!),
      rp: { id: o.rpId, name: o.rpName! },
      user: { id: fromBase64Url(o.userId!), name: o.accountName!, displayName: o.accountName! },
      pubKeyCredParams: o.algorithms!.map((alg) => ({ type: "public-key" as const, alg })),
      excludeCredentials: o.excludeCredentials!.map((e) => ({
        type: "public-key" as const,
        id: fromBase64Url(e.id!),
        transports: e.transports as AuthenticatorTransport[],
      })),
      authenticatorSelection: {
        authenticatorAttachment: "platform",
        residentKey: "required",
        requireResidentKey: true,
        userVerification: "required",
      },
      attestation: "none",
      timeout: o.timeoutSeconds! * 1000,
    },
  })) as PublicKeyCredential;
  const r = c.response as AuthenticatorAttestationResponse;
  return {
    clientDataJSON: toBase64Url(r.clientDataJSON),
    attestationObject: toBase64Url(r.attestationObject),
    transports: r.getTransports?.() ?? [],
  };
}
