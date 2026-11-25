# 路径护栏（设计 22 / 评审修复 1）：只放特定前缀的主机（b2b-api、open、hooks）用。原始请求路径（? 之前）含 ;、%3b、..、%2e、//、反斜杠或 %5c
# 一律 404（防 /api/b2b/..;/admin/… 经 Tomcat 去路径参数后落到别的接口）。判定在 gateway.conf.template 的 map（$shop_bad_path）；查询串不受限
if ($shop_bad_path) { return 404; }
