# invest

个人财务与投资复盘项目，目前已建立后端基础骨架、平均成本计算、未对外暴露的 JDBC 交易存储和认证核心实验切片，其他业务仍处于设计阶段。

项目文档：[文档索引](docs/README.md)。

本地验证：`JAVA_HOME=/usr/local/opt/openjdk@17 PATH=/usr/local/opt/openjdk@17/bin:$PATH mvn -o clean package`。项目使用 Java 17；Spring Boot 2.7.18 暂用于本地基础验证，正式部署版本尚未确定。
