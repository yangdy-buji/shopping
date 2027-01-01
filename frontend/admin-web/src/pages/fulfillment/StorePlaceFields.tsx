import { Button, Form, Input, Space, Tag } from "antd";
import { t } from "../../i18n";
import { UploadButton } from "../b2b/ImageUpload";
import { Thumb } from "../b2b/Thumb";
import { storeApi, type StorePhoto } from "./virtualApi";

const MAX_PHOTOS = 3;
const PICKER = "https://lbs.amap.com/tools/picker";

/** “经度,纬度” → 两个字符串；格式不对或不在中国范围内（多半是填反了）返回 null。 */
export function parseLocation(v: string | undefined): { longitude: string; latitude: string } | null {
  const m = /^\s*(\d{1,3}(?:\.\d+)?)\s*[,，]\s*(\d{1,2}(?:\.\d+)?)\s*$/.exec(v ?? "");
  if (!m) return null;
  const [lng, lat] = [Number(m[1]), Number(m[2])];
  return lng >= 73 && lng <= 136 && lat >= 3 && lat <= 54 ? { longitude: m[1], latitude: m[2] } : null;
}

/** 门店的地图位置与照片（cn-#151）：买家在结算页和订单页看到，用来找到门店。 */
export function StorePlaceFields({ required = false }: { required?: boolean }) {
  const form = Form.useFormInstance();
  const at = parseLocation(Form.useWatch("location", form) as string | undefined);
  return (
    <>
      <Form.Item
        name="location"
        label={t("地图位置（经度,纬度）")}
        required={required}
        rules={[
          {
            validator: (_, v: string | undefined) =>
              (!v?.trim() && !required) || parseLocation(v) ? Promise.resolve() : Promise.reject(new Error(t("请填“经度,纬度”，例如 119.978000,30.247000"))),
          },
        ]}
        extra={
          <Space wrap>
            <a href={PICKER} target="_blank" rel="noopener noreferrer">{t("去高德地图选点，复制坐标")}</a>
            {at && (
              <a href={`https://uri.amap.com/marker?position=${at.longitude},${at.latitude}&src=vsshop&coordinate=gaode`} target="_blank" rel="noopener noreferrer">
                {t("在地图上核对这个点")}
              </a>
            )}
          </Space>
        }
      >
        <Input aria-label={t("地图位置（经度,纬度）")} placeholder="119.978000,30.247000" allowClear />
      </Form.Item>
      <Form.Item name="photos" label={t("门店照片")} extra={t("最多 3 张，第一张是门头照；其余可以拍小区入口、货架位置")}>
        <PhotosInput />
      </Form.Item>
    </>
  );
}

function PhotosInput({ value = [], onChange }: { value?: StorePhoto[]; onChange?: (v: StorePhoto[]) => void }) {
  return (
    <Space wrap align="start">
      {value.map((p, i) => (
        <Space key={p.key} orientation="vertical" size={4} align="center">
          <Thumb url={p.url} alt={i === 0 ? t("门头照") : t("门店照片 {{n}}", { n: i + 1 })} size={88} />
          {i === 0 ? (
            <Tag color="green">{t("门头照")}</Tag>
          ) : (
            <Button size="small" type="link" onClick={() => onChange?.([p, ...value.filter((x) => x !== p)])}>{t("设为门头照")}</Button>
          )}
          <Button size="small" type="link" danger aria-label={t("删除门店照片 {{n}}", { n: i + 1 })} onClick={() => onChange?.(value.filter((x) => x !== p))}>{t("删除")}</Button>
        </Space>
      ))}
      {value.length < MAX_PHOTOS && (
        <UploadButton
          label={value.length === 0 ? t("上传门头照") : t("上传照片")}
          testId="store-photo-file"
          sign={storeApi.uploadPhoto}
          onUploaded={(tk) => tk.objectKey && onChange?.([...value, { key: tk.objectKey, url: tk.publicUrl }])}
        />
      )}
    </Space>
  );
}
