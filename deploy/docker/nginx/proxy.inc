# 转发到后端的请求头。Host / X-Forwarded-Host 用 $http_host（带浏览器看到的端口）：
# 网关在容器内监听 8000 / 8001，宿主机映射端口不同（staging 为 9000 / 9001），后端按转发头生成重定向地址，
# 若用 $host + $server_port 会把重定向写成容器内端口（staging 跳到 dev）。
proxy_set_header Host $http_host;
# 来源 IP（迭代 4 #120，自查 U-02）：用 $remote_addr 覆盖而不是追加客户端带来的 X-Forwarded-For。$remote_addr 已经过 realip 模块：
# 只有来自 GATEWAY_REALIP_FROM（生产：宿主机 TLS 代理）的连接才按其 X-Forwarded-For 还原真实客户端 IP（模板中 set_real_ip_from），
# dev / staging 网关是边缘节点，未配置上游代理，$remote_addr 即对端地址。
# 浏览器经 Docker 端口映射到达时 $remote_addr 是网桥地址，后端把它算作可信代理网段；若只追加，左侧伪造值会被当成客户端 IP。
# 后端（common TrustedProxyFilter）只采信可信对端的转发头并取最右侧不可信地址。生产在 ALB 后面时由 ALB 追加真实地址。
proxy_set_header X-Forwarded-For $remote_addr;
# 客户端自带的这些转发头不得穿透到后端（Spring 的 Forwarded: for= 优先于 X-Forwarded-For；空值 = 不转发该头）
proxy_set_header Forwarded "";
proxy_set_header X-Forwarded-Port "";
proxy_set_header X-Forwarded-Prefix "";
proxy_set_header X-Real-IP $remote_addr;
# 上游 TLS 代理给出的协议优先（templates/gateway.conf.template 的 map）
proxy_set_header X-Forwarded-Proto $shop_forwarded_proto;
proxy_set_header X-Forwarded-Host $http_host;
proxy_http_version 1.1;
# B2B 边缘密钥与边缘带来的客户端 IP（设计 22）：只有 b2b-api 主机原样透传（gateway.conf.template 的 map，按 $server_name），其他主机一律清空，
# 客户端自带的 X-Edge-* 不得穿透到后端（空值 = 不转发该头）
proxy_set_header X-Edge-Key $shop_edge_key;
proxy_set_header X-Edge-Client-IP $shop_edge_client_ip;
# 读超时 30s 不在本文件：同一 location 内重复写 proxy_read_timeout 会报错，聊天事件流（SSE）要在 location 里改成 900s；
# 各 server 块在 server 级写 proxy_read_timeout 30s，location 用正则单独覆盖
# HSTS 只由网关下发（gateway.conf.template 的 $shop_hsts；staging 走查 SEC7-1）：去掉上游带的，避免一个响应两条且值不同
proxy_hide_header Strict-Transport-Security;
