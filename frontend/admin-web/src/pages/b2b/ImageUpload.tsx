import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Input } from "antd";
import { useRef, useState } from "react";
import { t } from "../../i18n";
import { prepareUpload } from "../../prepareUpload";
import { b2bApi, type UploadTicket } from "./b2bApi";
import { Thumb } from "./Thumb";

/** 原生文件框只做视觉隐藏（不用 display:none / hidden，也不会被紧凑布局样式显出来）；由按钮触发，自身不进 Tab 顺序。 */
const VISUALLY_HIDDEN = { position: "absolute", width: "1px", height: "1px", margin: "-1px", padding: 0, border: 0, overflow: "hidden", clip: "rect(0, 0, 0, 0)", whiteSpace: "nowrap" } as const;
const MAX_BYTES = 10 * 1024 * 1024;
const TYPES = ["image/jpeg", "image/png", "image/webp"];

/** 上传失败的本地化文案（可直接展示）。 */
export class UploadError extends Error {}

/** 浏览器直传：后端签发预签名 PUT 地址，传完返回对象 key（展示图只收公开前缀下的 jpg / png / webp）。 */
export async function uploadImage(original: File, sign: (file: File) => Promise<UploadTicket> = b2bApi.upload): Promise<UploadTicket> {
  if (!TYPES.includes(original.type)) throw new UploadError(t("图片只能是 jpg、png 或 webp"));
  const { file } = await prepareUpload(original);
  if (file.size > MAX_BYTES) throw new UploadError(t("图片不能超过 10 MB"));
  const ticket = await sign(file);
  const res = await fetch(ticket.putUrl!, { method: "PUT", headers: { "Content-Type": ticket.contentType! }, body: file }).catch(() => {
    throw new UploadError(t("上传到存储失败，请检查网络后重试"));
  });
  if (!res.ok) throw new UploadError(t("上传到存储失败（{{status}}），请重试", { status: res.status }));
  return ticket;
}

/** 选图并上传的按钮；成功回调 onUploaded(ticket)。 */
export function UploadButton({ label, disabled, onUploaded, sign, testId = "b2b-image-file" }: { label: string; disabled?: boolean; onUploaded: (t: UploadTicket) => void; sign?: (file: File) => Promise<UploadTicket>; testId?: string }) {
  const { message } = App.useApp();
  const ref = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);
  const run = async (file: File) => {
    setBusy(true);
    try {
      onUploaded(await uploadImage(file, sign));
      message.success(t("已上传"));
    } catch (e) {
      message.error(e instanceof UploadError ? e.message : errorMessage(e, t("上传失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <span style={{ position: "relative", display: "inline-block" }}>
      <Button loading={busy} disabled={disabled} onClick={() => ref.current?.click()}>
        {label}
      </Button>
      <input
        ref={ref}
        type="file"
        accept="image/jpeg,image/png,image/webp"
        tabIndex={-1}
        style={VISUALLY_HIDDEN}
        data-testid={testId}
        aria-hidden="true"
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) void run(f);
          e.target.value = "";
        }}
      />
    </span>
  );
}

/** 类目封面（Form.Item 受控组件）：值为对象 key，可直接填，也可上传。 */
export function CoverInput({
  value,
  onChange,
  label,
  alt,
  savedKey,
  savedUrl,
}: {
  value?: string;
  onChange?: (v: string) => void;
  label: string;
  alt: string;
  /** 已保存的封面 key 与读侧地址：值没变时显示它 */
  savedKey?: string;
  savedUrl?: string;
}) {
  const [previews, setPreviews] = useState<Record<string, string>>({});
  const shown = value ? (previews[value] ?? (value === savedKey ? savedUrl : undefined)) : undefined;
  return (
    <div style={{ display: "flex", gap: 8, alignItems: "center", width: "100%" }}>
      <Input style={{ flex: 1 }} aria-label={label} value={value} placeholder="public/…" onChange={(e) => onChange?.(e.target.value)} />
      <UploadButton
        label={t("上传封面")}
        onUploaded={(tk) => {
          onChange?.(tk.objectKey ?? "");
          if (tk.objectKey && tk.publicUrl) setPreviews((p) => ({ ...p, [tk.objectKey!]: tk.publicUrl! }));
        }}
      />
      {shown ? <Thumb url={shown} alt={alt} size={64} /> : null}
    </div>
  );
}
