# 恢复演练用的 MySQL 镜像（scripts/ops/restore-drill.sh）：官方 mysql:8.4.13 镜像是 minimal 版，不含 mysqlbinlog，
# 时间点恢复（重放 binlog）需要它。从同版本的 mysql-community-client RPM 中只取出 mysqlbinlog（官方 GPG 密钥校验签名；解包用的 cpio 装完即删），
# 不改动镜像里的服务器与其他工具。只在恢复演练 / 实际恢复时使用，生产 MySQL 容器仍用官方镜像。
#   docker build -t shop-mysql-tools:8.4.13 deploy/docker/mysql-tools
FROM mysql:8.4.13
ARG CLIENT_VERSION=8.4.13-1.el9
RUN set -eux; \
    arch=$(uname -m); \
    cd /tmp; \
    curl -fsSLO "https://repo.mysql.com/yum/mysql-8.4-community/el/9/${arch}/mysql-community-client-${CLIENT_VERSION}.${arch}.rpm"; \
    rpm --import /etc/pki/rpm-gpg/RPM-GPG-KEY-mysql* 2>/dev/null || true; \
    rpm -K "mysql-community-client-${CLIENT_VERSION}.${arch}.rpm"; \
    microdnf install -y --nodocs cpio >/dev/null; \
    rpm2cpio "mysql-community-client-${CLIENT_VERSION}.${arch}.rpm" | cpio -idm ./usr/bin/mysqlbinlog; \
    install -m 0755 usr/bin/mysqlbinlog /usr/bin/mysqlbinlog; \
    microdnf remove -y cpio >/dev/null; microdnf clean all; rm -rf /tmp/*; \
    mysqlbinlog --version
# 非 root 运行（trivy AVD-DS-0002）：官方入口脚本以 mysql 用户启动时跳过 chown，数据目录在镜像内已属 mysql，新卷继承该属主
USER mysql
