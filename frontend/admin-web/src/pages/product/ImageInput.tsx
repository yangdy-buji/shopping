import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Image, Input, Space } from "antd";
import { useRef, useState } from "react";
import { libraryApi } from "../../api";
import { t } from "../../i18n";
import { prepareUpload } from "../../prepareUpload";

/**
 * 图片地址输入（Form.Item 受控组件）：可直接填 URL，或选择文件后由后端签发预签名 PUT 地址、浏览器直传对象存储（本地为 MinIO），
 * 上传完成后回填公开地址。
 */
export function ImageInput({ value, onChange, label = t("上传") }: { value?: string; onChange?: (v?: string) => void; label?: string }) {
  const { message } = App.useApp();
  const ref = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);

  async function upload(original: File) {
    setBusy(true);
    try {
      const { file, warning } = await prepareUpload(original);
      const ticket = await libraryApi.upload(file);
      const res = await fetch(ticket.putUrl!, { method: "PUT", headers: { "Content-Type": ticket.contentType! }, body: file });
      if (!res.ok) throw new Error(`upload failed: ${res.status}`);
      onChange?.(ticket.publicUrl);
      if (warning) message.warning(warning);
      else message.success(t("已上传"));
    } catch (e) {
      message.error(errorMessage(e, t("上传失败")));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Space.Compact style={{ width: "100%" }}>
      <Input value={value} placeholder="https://…" onChange={(e) => onChange?.(e.target.value || undefined)} />
      <Button loading={busy} onClick={() => ref.current?.click()}>
        {label}
      </Button>
      <input
        ref={ref}
        type="file"
        accept="image/jpeg,image/png,image/webp"
        hidden
        data-testid="image-file"
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) void upload(f);
          e.target.value = "";
        }}
      />
      {value ? <Image src={value} width={32} height={32} preview={false} alt="" /> : null}
    </Space.Compact>
  );
}
