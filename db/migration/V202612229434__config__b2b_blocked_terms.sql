-- 归属：config（sys_config）。B2B 贸易站步 1 T3：违禁词初稿里的「第一」按包含匹配，会误伤「第一步」等正常说法，换成具体的绝对化宣称。
-- 只改仍是初稿（V202612229431）的环境；运营已改过的不动。
UPDATE sys_config
   SET config_value = 'alibaba
1688
aliexpress
taobao
dhgate
made-in-china
supplier
factory price
wholesale price
阿里巴巴
淘宝
供应商
货源
工厂价
出厂价
FDA approved
medical grade
cure
antibacterial 99
100% safe
best in the world
医用级
治愈
最佳
行业第一
全国第一
销量第一
第一品牌
国家级',
       version = version + 1,
       updated_at = UTC_TIMESTAMP(3)
 WHERE config_key = 'b2b.listing.blocked-terms'
   AND config_value = 'alibaba
1688
aliexpress
taobao
dhgate
made-in-china
supplier
factory price
wholesale price
阿里巴巴
淘宝
供应商
货源
工厂价
出厂价
FDA approved
medical grade
cure
antibacterial 99
100% safe
best in the world
医用级
治愈
最佳
第一
国家级';
