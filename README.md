# invest

个人财务与投资 Agent 工作台。[工作台原型](prototype/workbench.html)的大部分页面仍使用虚构数据。财务概览、首页对话及工作台的本人支出只读入口已接入默认关闭的财务助手授权实验；自动化调度和多来源工作流仍是演示；直接打开本地文件不会连接真实数据。Java 后端另有认证、平均成本、JDBC 成交与人民币收支实验，尚未部署或完成真实 MySQL 验收。

项目文档：[文档索引](docs/README.md)。

本地验证：`JAVA_HOME=/usr/local/opt/openjdk@17 PATH=/usr/local/opt/openjdk@17/bin:$PATH mvn -o clean package`。项目使用 Java 17；Spring Boot 2.7.18 暂用于本地基础验证，正式部署版本尚未确定。
