-- 归属：invoice。平台入驻商家自己开票（变更 iteration-5 #1073）：开票方是商家的申请记下商家编号，由商家上传发票。
-- invoice_record.status 新增 SELLER_TODO（等商家开票）与 VOID（商家开票前金额或抬头变了，换成新记录）；商家上传的文件存对象存储，pdf_url 存键。
ALTER TABLE invoice_request
  ADD COLUMN seller_id BIGINT NULL COMMENT '由入驻商家开票时的商家编号；为空由平台开具',
  ADD KEY idx_invoice_request_seller (seller_id, status, updated_at);
