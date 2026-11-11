-- 归属：fulfillment。运费按官网口径（VS Mall 改版，docs/design-changes/iteration-5.md #660–#662）：
-- 只发美国本土；Standard 全美统一 $5.95（满 $75 免运费由营销 FREE_SHIPPING 活动实现，不在运费模板里），Expedited 统一 $14.95。
--
-- 只改自营默认模板（seller 1、平台配送、名称 Standard shipping）的两条 ALL 兜底规则：首费改为官网金额、续重清零，
-- charge_mode 保持 BY_WEIGHT——FIXED 是整模板设置，改成 FIXED 会让 AK / HI / PR 规则丢掉续重加价（$12.99 + 每 16 oz $2.00），
-- 而这条规则与海外属地 / 军邮不配送规则按用户决定前保留不动（#661，请用户决定）。续重清零后 BY_WEIGHT 下任何重量都只收首费。
--
-- 前向兼容、只改未被运营改过的数据：条件里带当初的种子值（V202611191802），按业务字段匹配而不是规则 id
-- （管理后台保存或 init-data --update 会整体替换规则，id 会变）；运营已调整过的规则不覆盖。
-- 改了规则的模板 version + 1，让改前打开的后台编辑表单保存时按版本冲突处理，不会把旧金额写回。

UPDATE freight_template t
   SET t.version = t.version + 1, t.updated_at = UTC_TIMESTAMP(3)
 WHERE t.seller_id = 1 AND t.delivery_by = 'PLATFORM' AND t.name = 'Standard shipping'
   AND EXISTS (SELECT 1 FROM freight_template_rule r
                WHERE r.template_id = t.id AND r.region_type = 'ALL' AND r.undeliverable = 0 AND r.currency = 'USD'
                  AND r.first_unit = 16 AND r.additional_unit = 16
                  AND ((r.service_level = 'STANDARD' AND r.first_fee = 5.99 AND r.additional_fee = 1.00)
                    OR (r.service_level = 'EXPEDITED' AND r.first_fee = 14.99 AND r.additional_fee = 2.00)));

UPDATE freight_template_rule r
  JOIN freight_template t ON t.id = r.template_id
   SET r.first_fee = 5.95, r.additional_unit = 0, r.additional_fee = 0
 WHERE t.seller_id = 1 AND t.delivery_by = 'PLATFORM' AND t.name = 'Standard shipping'
   AND r.service_level = 'STANDARD' AND r.region_type = 'ALL' AND r.undeliverable = 0
   AND r.first_unit = 16 AND r.first_fee = 5.99 AND r.additional_unit = 16 AND r.additional_fee = 1.00
   AND r.currency = 'USD';

UPDATE freight_template_rule r
  JOIN freight_template t ON t.id = r.template_id
   SET r.first_fee = 14.95, r.additional_unit = 0, r.additional_fee = 0
 WHERE t.seller_id = 1 AND t.delivery_by = 'PLATFORM' AND t.name = 'Standard shipping'
   AND r.service_level = 'EXPEDITED' AND r.region_type = 'ALL' AND r.undeliverable = 0
   AND r.first_unit = 16 AND r.first_fee = 14.99 AND r.additional_unit = 16 AND r.additional_fee = 2.00
   AND r.currency = 'USD';
