# B2B 步 1 验收演示报告

运行号 717864，开始 2026-11-24T18:50:37Z，站点 b2b.voyageseek.pages.dev

| 步骤 | 结果 | 秒 | 说明 |
| --- | --- | --- | --- |
| preflight | PASS | 0.33 | 站点版本 20261124T184200Z-d3bac8af，演示商品 enamel-pin-set |
| old_urls | PASS | 3.07 | 70 条全部 200，其中 0 条经跳转 |
| edit_title | PASS | 807.65 | enamel-pin-set：中英文页面 396.44s 更新（上限 900s），还原后 411.09s 回到原标题 |
| unpublish | PASS | 843.09 | enamel-pin-set：下架 386.61s 后页面、类目页、站点地图（中英）都没有；重新发布 380.79s 后回来 |
| manual_noop | PASS | 30.14 | 发布记录 2125308077030199297：SKIPPED |
| rollback | PASS | 573.99 | 20261124T191658Z-d3bac8af → 20261124T191046Z-4244bee1（76.89s），等 2 轮仍停留；知识库草稿修改后自动发布 SKIPPED（315.66s）站点仍在旧版；手动发布后回到 20261124T192642Z-d3bac8af |
| block | PASS | 467.68 | 不可逆：演示产品 2125310547957600258 已封禁（没有解封接口），展示 demo-717864 保持下架；自动下架 0.09s，页面消失 86.31s；别的商品不受影响 |
| backend_down | SKIPPED | 0.0 | 没加 --backend-down |
