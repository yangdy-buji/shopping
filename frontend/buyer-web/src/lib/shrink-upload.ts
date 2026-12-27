import { prepareImage } from "@yuanyuan/api-client";

/**
 * 买家上传的评价图与凭证先在浏览器里压缩（cn-#135）：最长边不超过 2048（与后端给评价图留的尺寸一致），并去掉照片的拍摄位置。
 * 必须在申请上传地址之前调用：签名里包含文件大小与类型。视频原样返回。
 */
export async function shrinkUpload(file: File): Promise<File> {
  return (await prepareImage(file, { maxEdge: 2048, quality: 0.85 })).file;
}
