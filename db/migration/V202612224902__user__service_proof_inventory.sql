-- 归属：user（data_inventory）。切片 W2F（变更 iteration-5 #285）：完工照片、签名与定位纳入删除请求（专题“增值服务”隐私），由履约处理器执行；工单终结满 2 年到期删除。
-- 序列号不含个人信息，字段范围不变；留存理由随处理器回执（FulfillmentPrivacyHandler）。
UPDATE data_inventory
   SET retention = '2 years after the visit ends',
       deletion_method = 'DELETE',
       handler = 'fulfillment',
       retained_reason = NULL
 WHERE id = 3902;
