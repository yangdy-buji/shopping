import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Image, Input, Space } from "antd";
import { useRef, useState } from "react";
import { t } from "../../i18n";
import { b2bApi, type UploadTicket } from "./b2bApi";

const MAX_BYTES = 10 * 1024 * 1024;
const TYPES = ["image/jpeg", "image/png", "image/webp"];

/** 上传失败的本地化文案（可直接展示）。 */
export class UploadError extends Error {}

/** 浏览器直传：后端签发预签名 PUT 地址，传完返回对象 key（展示图只收公开前缀下的 jpg / png / webp）。 */
export async function uploadImage(file: File): Promise<UploadTicket> {
  if (!TYPES.includes(file.type)) throw new UploadError(t("图片只能是 jpg、png 或 webp"));
  if (file.size > MAX_BYTES) throw new UploadError(t("图片不能超过 10 MB"));
  const ticket = await b2bApi.upload(file);
  const res = await fetch(ticket.putUrl!, { method: "PUT", headers: { "Content-Type": ticket.contentType! }, body: file }).catch(() => {
    throw new UploadError(t("上传到存储失败，请检查网络后重试"));
  });
  if (!res.ok) throw new UploadError(t("上传到存储失败（{{status}}），请重试", { status: res.status }));
  return ticket;
}

/** 选图并上传的按钮；成功回调 onUploaded(ticket)。 */
export function UploadButton({ label, disabled, onUploaded }: { label: string; disabled?: boolean; onUploaded: (t: UploadTicket) => void }) {
  const { message } = App.useApp();
  const ref = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);
  const run = async (file: File) => {
    setBusy(true);
    try {
      onUploaded(await uploadImage(file));
      message.success(t("已上传"));
    } catch (e) {
      message.error(e instanceof UploadError ? e.message : errorMessage(e, t("上传失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <>
      <Button loading={busy} disabled={disabled} onClick={() => ref.current?.click()}>
        {label}
      </Button>
      <input
        ref={ref}
        type="file"
        accept="image/jpeg,image/png,image/webp"
        hidden
        data-testid="b2b-image-file"
        aria-label={label}
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) void run(f);
          e.target.value = "";
        }}
      />
    </>
  );
}

/** 类目封面（Form.Item 受控组件）：值为对象 key，可直接填，也可上传。 */
export function CoverInput({ value, onChange, label }: { value?: string; onChange?: (v: string) => void; label: string }) {
  const [preview, setPreview] = useState<string>();
  return (
    <Space.Compact style={{ width: "100%" }}>
      <Input aria-label={label} value={value} placeholder="public/…" onChange={(e) => onChange?.(e.target.value)} />
      <UploadButton
        label={t("上传封面")}
        onUploaded={(tk) => {
          onChange?.(tk.objectKey ?? "");
          setPreview(tk.publicUrl);
        }}
      />
      {preview ? <Image src={preview} width={32} height={32} preview={false} alt={t("封面预览")} /> : null}
    </Space.Compact>
  );
}
