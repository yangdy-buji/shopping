import { currentStaffAuthMode, networkError, pageLanguage, readCookie, redirectToPassportSignIn, toApiError } from "@yuanyuan/api-client";

/** 响应头里的文件名（filename*= 优先）；没有用兜底名。 */
export function fileNameOf(disposition: string | null, fallback: string): string {
  const star = disposition?.match(/filename\*=(?:UTF-8|utf-8)''([^;]+)/)?.[1];
  if (star) {
    try {
      return decodeURIComponent(star.trim());
    } catch {
      // 编码不合规：退回普通 filename
    }
  }
  return disposition?.match(/filename=([^;]+)/)?.[1]?.replaceAll('"', "").trim() || fallback;
}

/**
 * 下载接口返回的文件：先取内容再另存，失败（403、404、会话过期）按统一错误抛出，由页面提示；
 * 不用 <a href> 直接打开：出错时会整页显示 JSON。给 body 时用 POST（带 XSRF）。
 */
export async function downloadFile(path: string, fallbackName: string, body?: unknown): Promise<void> {
  const lang = pageLanguage();
  const send = () => {
    const h: Record<string, string> = { Accept: "*/*" };
    if (lang) h["Accept-Language"] = lang;
    if (body === undefined) return fetch(path, { credentials: "include", headers: h });
    h["Content-Type"] = "application/json";
    const xsrf = readCookie("XSRF-TOKEN");
    if (xsrf) h["X-XSRF-TOKEN"] = xsrf;
    return fetch(path, { credentials: "include", headers: h, method: "POST", body: JSON.stringify(body) });
  };
  let res: Response;
  let blob: Blob | undefined;
  try {
    const hadToken = readCookie("XSRF-TOKEN") !== undefined;
    res = await send();
    // 首个写请求还没有 XSRF Cookie：后端拒绝的同时下发了，再发一次（同 api-client request）
    if (body !== undefined && res.status === 403 && !hadToken && readCookie("XSRF-TOKEN") !== undefined) res = await send();
    if (res.ok) blob = await res.blob();
  } catch {
    throw networkError(lang);
  }
  if (!blob) {
    if (res.status === 401 && currentStaffAuthMode() === "PASSPORT") redirectToPassportSignIn();
    throw await toApiError(res, lang);
  }
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = fileNameOf(res.headers.get("content-disposition"), fallbackName);
  document.body.appendChild(a);
  a.click();
  a.remove();
  // 有的浏览器点击后才开始读：延后释放
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

/**
 * 新窗口打开 PDF：先同步开空窗口（之后再开会被拦），取一次确认能打开，再让窗口直接打开接口地址
 * （不用 blob 地址：会带上后台页面的 CSP，浏览器的 PDF 查看器打不开）。失败（429 限流、404）关掉窗口并抛错，由页面提示。
 * 返回 false 表示窗口被浏览器拦了。
 */
export async function openPdf(path: string): Promise<boolean> {
  const w = window.open("about:blank", "_blank");
  if (!w) return false;
  w.opener = null;
  const lang = pageLanguage();
  try {
    let res: Response;
    try {
      res = await fetch(path, { credentials: "include", headers: { Accept: "*/*", ...(lang ? { "Accept-Language": lang } : {}) } });
    } catch {
      throw networkError(lang);
    }
    if (!res.ok) {
      if (res.status === 401 && currentStaffAuthMode() === "PASSPORT") redirectToPassportSignIn();
      throw await toApiError(res, lang);
    }
    void res.body?.cancel();
  } catch (e) {
    w.close();
    throw e;
  }
  w.location.replace(path);
  return true;
}
