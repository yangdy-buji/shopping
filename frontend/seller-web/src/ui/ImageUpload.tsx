import { DeleteOutlined, PlusOutlined } from "@ant-design/icons";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Flex, Upload } from "antd";
import { uploadProductImage } from "../api";
import { t } from "../i18n";
import { Button } from "./async";
import { Thumb } from "./common";

/** 商品图：值为公开地址列表，第一张是主图。 */
export function ImageUpload({ value = [], onChange, max = 9 }: { value?: string[]; onChange?: (urls: string[]) => void; max?: number }) {
  const { message } = App.useApp();
  const upload = async (file: File) => {
    try {
      const url = await uploadProductImage(file);
      onChange?.([...value, url]);
    } catch (e) {
      message.error(errorMessage(e, t("上传失败，请重试")));
    }
  };
  return (
    <Flex wrap gap={12}>
      {value.map((url) => (
        <Flex key={url} vertical align="center" gap={4}>
          <Thumb src={url} />
          <Button type="text" size="small" icon={<DeleteOutlined />} aria-label={t("删除图片")} onClick={() => onChange?.(value.filter((u) => u !== url))} />
        </Flex>
      ))}
      {value.length < max && (
        <Upload accept="image/jpeg,image/png,image/webp" showUploadList={false} customRequest={async ({ file, onSuccess }) => { await upload(file as File); onSuccess?.({}); }}>
          <Button icon={<PlusOutlined />}>{t("上传图片")}</Button>
        </Upload>
      )}
    </Flex>
  );
}
