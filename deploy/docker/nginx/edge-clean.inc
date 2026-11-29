# 不含 proxy.inc 的代理 location 用：清空客户端自带的 X-Edge-Key / X-Edge-Client-IP，不让它们穿透到后端 / MinIO / Grafana
# （设计 22；含 proxy.inc 的 location 由其中的 $shop_edge_key / $shop_edge_client_ip 处理，两者不要同时出现在一个 location 里）
proxy_set_header X-Edge-Key "";
proxy_set_header X-Edge-Client-IP "";
# HSTS 只由网关下发（gateway.conf.template 的 $shop_hsts；staging 走查 SEC7-1）：去掉上游带的，避免一个响应两条且值不同
proxy_hide_header Strict-Transport-Security;
