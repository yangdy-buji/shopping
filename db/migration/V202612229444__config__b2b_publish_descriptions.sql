-- 归属：config。B2B 发布参数的说明与实现对齐（b2b-#6、#7）：去抖有上限，上线超时从进入等待上线算。只改说明，不动运营改过的值。
UPDATE sys_config
   SET description = 'B2B 内容变更后自动发布的去抖时间（秒）：最后一次变更起这么久没有新变更就发布；一直有变更时，最早一次变更起两倍时间也发布；产品封禁的强制发布不等',
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key IN ('b2b.publish.debounce-seconds');
UPDATE sys_config
   SET description = 'B2B 发布从触发站点构建到站点确认上线的最长等待（秒）：第一次超时自动补触发一次构建，再超时记失败并告警',
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key IN ('b2b.publish.live-timeout-seconds');
