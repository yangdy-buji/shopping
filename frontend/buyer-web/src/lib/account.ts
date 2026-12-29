import { request, type BuyerComponents } from "@yuanyuan/api-client";
import { sitePath } from "./site-path";

type S = BuyerComponents["schemas"];
export type SendOtpResponse = S["SendOtpResponse"];
export type BuyerSession = S["BuyerSessionResponse"];
export type AddressDto = S["AddressDto"];
export type AddressResponse = S["AddressResponse"];
export type VerifyResponse = S["VerifyResponse"];
export type SessionItem = S["SessionItem"];
export type Profile = S["ProfileResponse"];
export type PasskeyList = S["PasskeyListResponse"];
export type PasskeyLoginOptions = S["PasskeyLoginOptionsResponse"];
export type PasskeyAssertion = S["PasskeyLoginRequest"];
export type PasskeyRegistrationOptions = S["PasskeyRegistrationOptionsResponse"];
export type PasswordStatus = S["PasswordStatusResponse"];

/** 账号相关接口（浏览器直接调用同域 /api/buyer，带会话 Cookie 与 XSRF 头）。 */
export type SocialIdentity = S["SocialIdentityItem"];

export const accountApi = {
  socialIdentities: () => request<SocialIdentity[]>("/api/buyer/v1/auth/social/identities"),
  unbindSocial: (provider: string) =>
    request<void>(`/api/buyer/v1/auth/social/identities/${encodeURIComponent(provider)}`, { method: "DELETE" }),
  providers: () => request<S["ProvidersResponse"]>("/api/buyer/v1/auth/providers"),
  sendOtp: (email: string, challengeToken?: string) =>
    request<SendOtpResponse>("/api/buyer/v1/auth/otp/send", { method: "POST", body: { email, challengeToken } }),
  // 手机号验证码（中国站，cn-#27）：与邮箱同一接口，只带 phone
  sendPhoneOtp: (phone: string, challengeToken?: string) =>
    request<SendOtpResponse>("/api/buyer/v1/auth/otp/send", { method: "POST", body: { phone, challengeToken } }),
  verifyPhoneOtp: (body: { challengeId: string; phone: string; code: string; challengeToken?: string; agreementAccepted?: boolean }) =>
    request<BuyerSession>("/api/buyer/v1/auth/otp/verify", { method: "POST", body }),
  // 微信、支付宝首次登录绑定手机号的验证码：注册与登录分开后，只有带 wechatBind 才给未注册的手机号发码（cn-#97）
  sendWechatBindOtp: (phone: string, challengeToken?: string) =>
    request<SendOtpResponse>("/api/buyer/v1/auth/otp/send", { method: "POST", body: { phone, challengeToken, wechatBind: true } }),
  // 手机号注册、密码登录与找回密码（中国站 cn-#97）
  registerSendCode: (phone: string, challengeToken?: string) =>
    request<SendOtpResponse>("/api/buyer/v1/auth/register/otp", { method: "POST", body: { phone, challengeToken } }),
  register: (body: S["PhoneRegisterRequest"]) => request<BuyerSession>("/api/buyer/v1/auth/register", { method: "POST", body }),
  /** 连续输错多次后后端要求人机验证，带令牌重试（cn-#98）。 */
  passwordLogin: (phone: string, password: string, challengeToken?: string) =>
    request<BuyerSession>("/api/buyer/v1/auth/password/login", { method: "POST", body: { phone, password, challengeToken } }),
  resetSendCode: (phone: string, challengeToken?: string) =>
    request<SendOtpResponse>("/api/buyer/v1/auth/password/reset/otp", { method: "POST", body: { phone, challengeToken } }),
  resetPassword: (body: S["PasswordResetRequest"]) =>
    request<BuyerSession>("/api/buyer/v1/auth/password/reset", { method: "POST", body }),
  passwordStatus: () => request<PasswordStatus>("/api/buyer/v1/auth/password"),
  setPassword: (newPassword: string, currentPassword?: string) =>
    request<void>("/api/buyer/v1/auth/password", { method: "PUT", body: { currentPassword, newPassword } }),
  // 指纹 / 面容登录（通行密钥，中国站 cn-#152）
  passkeyLoginOptions: () => request<S["PasskeyLoginOptionsResponse"]>("/api/buyer/v1/auth/passkeys/login/options", { method: "POST" }),
  passkeyLogin: (body: S["PasskeyLoginRequest"]) => request<BuyerSession>("/api/buyer/v1/auth/passkeys/login", { method: "POST", body }),
  passkeys: () => request<PasskeyList>("/api/buyer/v1/auth/passkeys"),
  passkeySendCode: (challengeToken?: string) =>
    request<S["PasskeyCodeResponse"]>("/api/buyer/v1/auth/passkeys/verification", { method: "POST", body: { challengeToken } }),
  passkeyConfirmCode: (challengeId: string, code: string) =>
    request<void>("/api/buyer/v1/auth/passkeys/verification/confirm", { method: "POST", body: { challengeId, code } }),
  passkeyRegistrationOptions: () =>
    request<PasskeyRegistrationOptions>("/api/buyer/v1/auth/passkeys/registration/options", { method: "POST" }),
  registerPasskey: (body: S["PasskeyRegisterRequest"]) =>
    request<S["PasskeyItemResponse"]>("/api/buyer/v1/auth/passkeys", { method: "POST", body }),
  removePasskey: (id: string) => request<void>(`/api/buyer/v1/auth/passkeys/${encodeURIComponent(id)}`, { method: "DELETE" }),
  // 微信登录首次绑定手机号（中国站 cn-#28）：H5 的绑定令牌在服务端会话里，不用传
  wechatBindPhone: (body: S["BindPhoneRequest"]) =>
    request<BuyerSession>("/api/buyer/v1/auth/wechat/bind-phone", { method: "POST", body }),
  // 支付宝首次登录绑定手机号（中国站 cn-#122）：短信验证码，或已有账号的登录密码；绑定令牌在服务端会话里
  alipayBindPhone: (body: S["AlipayBindPhoneRequest"]) =>
    request<BuyerSession>("/api/buyer/v1/auth/alipay/bind-phone", { method: "POST", body }),
  verifyOtp: (body: { challengeId: string; email: string; code: string; marketingEmailOptIn: boolean; challengeToken?: string }) =>
    request<BuyerSession>("/api/buyer/v1/auth/otp/verify", { method: "POST", body }),
  confirmSocialBind: (challengeId: string, code: string) =>
    request<BuyerSession>("/api/buyer/v1/auth/social/bind", { method: "POST", body: { challengeId, code } }),
  logout: () => request<void>("/api/buyer/v1/auth/logout", { method: "POST" }),
  logoutAll: () => request<void>("/api/buyer/v1/auth/logout-all", { method: "POST" }),
  sessions: () => request<SessionItem[]>("/api/buyer/v1/auth/sessions"),
  revokeSession: (id: string) => request<void>(`/api/buyer/v1/auth/sessions/${id}`, { method: "DELETE" }),
  addresses: () => request<AddressResponse[]>("/api/buyer/v1/addresses"),
  verifyAddress: (address: AddressDto) => request<VerifyResponse>("/api/buyer/v1/addresses/verify", { method: "POST", body: address }),
  createAddress: (address: AddressDto, verified: boolean, isDefault: boolean) =>
    request<AddressResponse>("/api/buyer/v1/addresses", { method: "POST", body: { address, verified, isDefault } }),
  updateAddress: (id: string, address: AddressDto, verified: boolean, isDefault: boolean, version: number) =>
    request<AddressResponse>(`/api/buyer/v1/addresses/${id}`, { method: "PUT", body: { address, verified, isDefault, version } }),
  deleteAddress: (id: string) => request<void>(`/api/buyer/v1/addresses/${id}`, { method: "DELETE" }),
  // 更换邮箱（一期收尾 A2，设计变更 iteration-4 #314、#315）
  emailChangeStart: () => request<S["EmailChangeStartResponse"]>("/api/buyer/v1/auth/email-change/start", { method: "POST" }),
  emailChangeConfirmCurrent: (body: { changeNo: string; challengeId: string; code: string; newEmail: string }) =>
    request<S["EmailChangeStepResponse"]>("/api/buyer/v1/auth/email-change/confirm-current", { method: "POST", body }),
  emailChangeConfirmNew: (body: { changeNo: string; challengeId: string; code: string }) =>
    request<BuyerSession>("/api/buyer/v1/auth/email-change/confirm-new", { method: "POST", body }),
  emailChangeUndo: (token: string) =>
    request<S["EmailChangeUndoResponse"]>("/api/buyer/v1/auth/email-change/undo", { method: "POST", body: { token } }),
  // 资料：显示名（买家端 #19；变更 iteration-5 #705）
  profile: () => request<Profile>("/api/buyer/v1/account/profile"),
  updateProfile: (nickname: string) =>
    request<Profile>("/api/buyer/v1/account/profile", { method: "PUT", body: { nickname } }),
  // 注销（一期收尾 A2，设计变更 iteration-4 #316、#317）
  closureCheck: () => request<S["ClosureCheckResponse"]>("/api/buyer/v1/account/closure-check"),
  closeAccount: (requestId: string) =>
    request<S["CloseAccountResponse"]>("/api/buyer/v1/account/close", { method: "POST", body: { requestId, confirm: true } }),
};

/** 昵称上限，与后端 BuyerProfileRules 相同（按字符计）；后端仍做完整校验（空白合并、不可见字符）。 */
export const NAME_MAX = 50;

/** 敏感操作要求重新登录（AUTH_REAUTH_REQUIRED）时去登录页，登录后回到当前页。 */
export function reauthUrl(returnTo: string): string {
  return `/login?next=${encodeURIComponent(safeNext(returnTo))}&reauth=1`;
}

/** 只允许站内相对路径，防开放重定向（与后端 safeNext 一致；控制字符、反斜杠、规范化后 // 开头一律回落 "/"）。 */
export function safeNext(next: string | null | undefined): string {
  return sitePath(next) ?? "/";
}

export const US_STATES: [string, string][] = [
  ["AL", "Alabama"], ["AK", "Alaska"], ["AZ", "Arizona"], ["AR", "Arkansas"], ["CA", "California"], ["CO", "Colorado"],
  ["CT", "Connecticut"], ["DE", "Delaware"], ["DC", "District of Columbia"], ["FL", "Florida"], ["GA", "Georgia"],
  ["HI", "Hawaii"], ["ID", "Idaho"], ["IL", "Illinois"], ["IN", "Indiana"], ["IA", "Iowa"], ["KS", "Kansas"],
  ["KY", "Kentucky"], ["LA", "Louisiana"], ["ME", "Maine"], ["MD", "Maryland"], ["MA", "Massachusetts"],
  ["MI", "Michigan"], ["MN", "Minnesota"], ["MS", "Mississippi"], ["MO", "Missouri"], ["MT", "Montana"],
  ["NE", "Nebraska"], ["NV", "Nevada"], ["NH", "New Hampshire"], ["NJ", "New Jersey"], ["NM", "New Mexico"],
  ["NY", "New York"], ["NC", "North Carolina"], ["ND", "North Dakota"], ["OH", "Ohio"], ["OK", "Oklahoma"],
  ["OR", "Oregon"], ["PA", "Pennsylvania"], ["RI", "Rhode Island"], ["SC", "South Carolina"], ["SD", "South Dakota"],
  ["TN", "Tennessee"], ["TX", "Texas"], ["UT", "Utah"], ["VT", "Vermont"], ["VA", "Virginia"], ["WA", "Washington"],
  ["WV", "West Virginia"], ["WI", "Wisconsin"], ["WY", "Wyoming"],
];
