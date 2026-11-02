# 转发到后端的请求头。Host / X-Forwarded-Host 用 $http_host（带浏览器看到的端口）：
# 网关在容器内监听 8000 / 8001，宿主机映射端口不同（staging 为 9000 / 9001），后端按转发头生成重定向地址，
# 若用 $host + $server_port 会把重定向写成容器内端口（staging 跳到 dev）。
proxy_set_header Host $http_host;
# 来源 IP（迭代 4 #120，自查 U-02）：网关是 dev / staging 的边缘节点，用 $remote_addr 覆盖而不是追加客户端带来的 X-Forwarded-For。
# 浏览器经 Docker 端口映射到达时 $remote_addr 是网桥地址，后端把它算作可信代理网段；若只追加，左侧伪造值会被当成客户端 IP。
# 后端（common TrustedProxyFilter）只采信可信对端的转发头并取最右侧不可信地址。生产在 ALB 后面时由 ALB 追加真实地址。
proxy_set_header X-Forwarded-For $remote_addr;
# 客户端自带的这些转发头不得穿透到后端（Spring 的 Forwarded: for= 优先于 X-Forwarded-For；空值 = 不转发该头）
proxy_set_header Forwarded "";
proxy_set_header X-Forwarded-Port "";
proxy_set_header X-Forwarded-Prefix "";
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;
proxy_set_header X-Forwarded-Host $http_host;
proxy_http_version 1.1;
proxy_read_timeout 30s;
