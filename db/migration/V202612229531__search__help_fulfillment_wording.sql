-- 归属：search（内容管理子模块）。帮助文章 “Cancel or change an order” 第 2 版（用户决定 A4，2026-11-29；设计变更 iteration-5 #804）：
-- 美国站用第三方 3PL 发货，不宣称自营仓："before the order leaves our warehouse" 改为 "before the order leaves the fulfillment center"（与配送政策同一说法）。
-- 已发布版本只追加、不修改：基于第 1 版正文追加 version_no = 2，只在运营还没发过新版本（不存在 version_no ≥ 2）时写入，否则跳过（运营须在后台按同一措辞再发一版）；
-- 立即生效，effective_announced_at 记为迁移时刻（与 V202612225802 对存量版本的处理一致，帮助文章没有重大变更通知）。
INSERT INTO cms_page_version (id, page_id, version_no, title, body, change_summary, material_change, effective_at, effective_announced_at, status, published_by, published_at, created_by, created_at, updated_at)
SELECT 47030202, 470302, 2, 'Cancel or change an order',
   'Open the order from [your orders](/orders). The actions you can still take are shown on the order page.\n\n## Cancel\n\nIf **Cancel** is shown, you can cancel right away and we refund you to your original payment method. Once an order has shipped it can no longer be canceled, but you can [return it](/help/return-an-item).\n\n## Change the shipping address\n\nIf **Change address** is shown, you can update the address before the order leaves the fulfillment center. See our [Shipping Policy](/policies/shipping) for details.',
   'Wording: the order leaves the fulfillment center', 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), 'PUBLISHED', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM DUAL
 WHERE EXISTS (SELECT 1 FROM cms_page WHERE id = 470302 AND slug = 'cancel-or-change-an-order' AND type = 'HELP')
   AND NOT EXISTS (SELECT 1 FROM cms_page_version WHERE page_id = 470302 AND version_no >= 2);

UPDATE cms_page SET version = version + 1, updated_at = UTC_TIMESTAMP(3)
 WHERE id = 470302
   AND EXISTS (SELECT 1 FROM cms_page_version WHERE id = 47030202 AND page_id = 470302 AND version_no = 2);
