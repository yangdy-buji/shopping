# 转发到后端的请求头。Host / X-Forwarded-Host 用 $http_host（带浏览器看到的端口）：
# 网关在容器内监听 8000 / 8001，宿主机映射端口不同（staging 为 9000 / 9001），后端按转发头生成重定向地址，
# 若用 $host + $server_port 会把重定向写成容器内端口（staging 跳到 dev）。
proxy_set_header Host $http_host;
proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
# 上游 TLS 代理给出的协议优先（templates/gateway.conf.template 的 map）
proxy_set_header X-Forwarded-Proto $shop_forwarded_proto;
proxy_set_header X-Forwarded-Host $http_host;
proxy_http_version 1.1;
proxy_read_timeout 30s;
