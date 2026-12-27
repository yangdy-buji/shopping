import { prepareImage } from "@yuanyuan/api-client";
import { t } from "./i18n";

/** 原图最长边上限：买家端最大用到 1600 宽的小图，3000 留足余量（cn-#135） */
const MAX_EDGE = 3000;
/** 低于这个像素，详情页大图会发虚 */
const MIN_EDGE = 800;
/** 与后端的上传上限一致 */
const MAX_BYTES = 10 * 1024 * 1024;

/** 后台图片上传前：过大的自动缩小并去掉拍摄位置；过小的照常上传，返回提示文案。 */
export async function prepareUpload(original: File): Promise<{ file: File; warning?: string }> {
  const { file, longestEdge } = await prepareImage(original, { maxEdge: MAX_EDGE, maxBytes: MAX_BYTES });
  if (longestEdge !== null && longestEdge < MIN_EDGE) {
    return { file, warning: t("已上传，但图片偏小（最长边 {{px}} 像素），详情页大图会不清晰，建议换 800 像素以上的", { px: longestEdge }) };
  }
  return { file };
}
