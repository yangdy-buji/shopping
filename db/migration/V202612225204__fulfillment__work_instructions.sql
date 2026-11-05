-- 归属：fulfillment。功能收尾 C（变更 iteration-5 #358）：作业指引（PickInstructionExt），建发货单时按标签与扩展属性生成，进拣货单。
ALTER TABLE delivery_order ADD COLUMN work_instructions JSON NULL COMMENT '作业指引文本列表（英文，不含个人信息）';
