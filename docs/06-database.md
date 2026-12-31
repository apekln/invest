# MySQL 数据库表设计（评审草案）

> 2026-12-14。用于讨论和评审，尚非正式迁移：实验脚本已在隔离 MySQL 验证、未连接 RDS、未完成并发/恢复验证。业务需求以 [产品文档](01-product.md) 为准，实现与现状见 [技术设计](02-architecture.md) 和 [计划](04-plan.md)。

## 一、设计目标与边界

- 支持多用户财务月度快照、固定及单次收支、投资成交和做 T、复盘与财报知识库。
- 用户数据以 `user_id` 隔离，用户身份来自服务端认证上下文。所有查询、更新、删除、文件读取与关联校验均带用户范围；不能仅靠前端传递的用户 ID。公共证券和行情可共享，用户财务与文档不能共享。
- 成交与资金、收支、定投关联清晰，不重复计入净资产或收益。历史原始事实、人工修订、计算结果分开，保留修改审计。
- 表名和字段是候选方案；实际 MySQL 版本、表名前缀、索引、字段精度、枚举编码与迁移工具待隔离环境验证。

## 二、表清单和主要关系

| 模块 | 表 | 作用 | 阶段建议 |
| --- | --- | --- | --- |
| 用户 | `app_user` | 用户、手机号身份和密码哈希凭证 | 首期 |
| 用户 | `auth_session` | 登录会话及失效控制（验证码通过短信服务临时保存，持久化策略待定） | 首期 |
| 基础 | `bank_dict` | 常用银行目录及自定义银行 | 首期 |
| 基础 | `category` | 按用户维护资产、负债、收入、支出分类 | 首期 |
| 财务 | `finance_account` | 银行、证券、支付宝等账户和资产负债项目 | 首期 |
| 财务 | `account_month_snapshot` | 每月账户余额、利息、确认与估值状态 | 首期 |
| 财务 | `cashflow_rule` / `cashflow_rule_version` | 固定收入、支出的规则及生效版本 | 首期 |
| 财务 | `cashflow_month_override` | 某月固定收支的金额或未发生例外 | 首期 |
| 财务 | `cashflow_entry` | 单次收入、支出及其他已发生/认定的收支事实 | 首期 |
| 投资 | `security` | 股票、基金标的及市场，支持代码和名称搜索 | 首期 |
| 投资 | `trade_record` / `trade_fee` | 实际成交与各项费用 | 首期 |
| 投资 | `position_opening` | 指定截止时刻的期初持仓和成本 | 首期 |
| 投资 | `investment_plan_link` | 定投计划与实际成交的关联 | 首期 |
| 投资 | `t_operation` / `t_operation_trade` | 做 T 复盘及多笔、部分成交关联 | 首期 |
| 投资 | `corporate_action` / `corporate_action_entry` | 公开权益事件与用户实际到账、持仓变化 | 首期范围待定 |
| 投资 | `market_quote` / `exchange_rate` | 行情及汇率数据快照、来源和时间 | 首期 |
| 投资 | `broker_fee_rule` | 账户、市场、品种和生效期对应的参考费率 | 首期 |
| 复盘 | `investment_thesis` / `review_record` | 投资逻辑及月度/标的/做 T 复盘 | 首期 |
| 文件 | `file_object` / `review_attachment` | 受控文件元数据与复盘附件 | 首期 |
| 知识库 | `report_document` / `report_segment` | 财报版本、解析状态及可追溯原文分段 | 首期 |
| 知识库 | `analysis_session` / `analysis_citation` | 仅基于所选财报的分析和引用 | 首期 |
| 导入 | `import_batch` / `import_row` | 导入预览、去重、确认、错误追踪 | 首期范围待确认 |
| 治理 | `audit_event` | 交易等关键对象的变更审计 | 首期 |

## 三、通用约定

- 内部主键 `id CHAR(26)`：建议应用生成 ULID，ASCII 二进制比较；用户拥有的数据另有 `user_id`，并在被关联表提供唯一键 `(user_id,id)`，有条件地使用复合外键。实际 ID 方案可调整；不可把 ID 当成授权凭据。
- 金额、数量默认 `DECIMAL(28,8)`，汇率/高精度指标候选 `DECIMAL(28,12)`；交易原始币种、结算币种分开存。比例和中间计算使用 `BigDecimal`，超精度拒绝或走明确规则，不能由数据库悄悄截断。各市场实际精度及舍入待确认。
- 时刻为 UTC 的 `DATETIME(6)`，应用层明确 UTC 读写；交易业务日期、月度月份、预计日分开保存，月度使用 `CHAR(7)`（`YYYY-MM`）。现有实验代码采用秒+纳秒，正式方案要有明确迁移和精度策略，不能混用。
- 金额未知使用 `NULL` 并记录状态，不用零代替；零金额只有确认真实为零时使用。多币种汇总仅使用已明确的汇率和来源，不能将不同币种直接相加。
- 用户表通常保留 `created_at`、`updated_at`、`version`；逻辑删除/停用的行为按业务定义，历史交易不做无痕物理删除。审计包含操作者、原因、变更时间、前后值；限制查询权限，敏感数据不得写入应用日志。
- 统一使用 InnoDB、`utf8mb4`；关键代码/外部 ID 采用明确区分大小写的排序规则。数据库版本、索引长度、隔离级别、字符集和时区必须在目标 MySQL 验证，不能依赖 H2 测试推断。

## 四、核心字段和规则

下列 `FK` 说明逻辑关联；正式外键是否全部启用需结合用户隔离、迁移及性能验证。任何不使用复合外键的地方，服务端必须在同一事务中验证所有关联归属。

### 4.1 用户、分类与账户

| 表 | 主要字段 | 关键约束 / 说明 |
| --- | --- | --- |
| `app_user` | id、username、phone 密文/保护值、phone 查找摘要、password_hash、password_algorithm、status、created_at | 用户名独立且唯一，大小写/字符规则和修改策略待确定；密码须使用带盐的自适应哈希并保留算法升级能力；注册完成须有密码凭证；手机号保护方式及唯一性待安全设计；验证码不明文持久化；手机号变化需明确身份恢复 |
| `auth_session` | id、user_id、token_hash、expires_at、revoked_at、created_at | 保存令牌哈希，不保存明文；登出/停用后失效 |
| `bank_dict` | id、owner_user_id（系统项可空）、bank_name、status | 系统预设常用银行，用户可补充；名称冲突及合并策略待定 |
| `category` | id、user_id、domain、name、color、status、sort_order | domain 区分资产/负债/收入/支出；启用项供下拉选择，停用不删除历史；历史分类名称保留策略待确认 |
| `finance_account` | id、user_id、category_id、name、bank_id、parent_id、currency、balance_mode、status | 一人可有多个账户；父子关系避免循环；证券账户现金和持仓分别计入；其他账户可录总额；切换模式保留历史，避免父子重复汇总 |
| `account_month_snapshot` | id、user_id、account_id、month、amount、interest_amount、currency、balance_date、source、confirmation_status、confirmed_at、valuation_time、exchange_rate_id、version | UNIQUE(user_id,account_id,month)；带出上月≠本月确认；未还本金与利息分别保存并相加，未确认不计已确认总额；保留修订审计 |

3.4 实验把统计模式放在月份快照上，账户内持仓与基金分列。月度快照保存的是确认时的口径及汇率，行情刷新不覆盖已确认快照。账户总额模式和子项明细同月不能重复汇总。

### 4.2 收入、支出和定投

| 表 | 主要字段 | 关键约束 / 说明 |
| --- | --- | --- |
| `cashflow_rule` | id、user_id、direction、category_id、name、rule_kind、status | `direction` 收入/支出；类型和名称必填；定投属于支出但有投资投入属性 |
| `cashflow_rule_version` | id、user_id、rule_id、amount、currency、expected_day、effective_from_month、effective_to_month、version | 每个版本记录金额及生效起止月；一个规则的有效区间不得重叠；短月 29–31 日日期规则待定 |
| `cashflow_month_override` | id、user_id、rule_id、month、amount_override、state、reason | UNIQUE(user_id,rule_id,month)；支持调整、未到账、未发生；自动认定要保留来源，并可手动修正 |
| `cashflow_entry` | id、user_id、direction、category_id、name、amount、currency、occurred_at、status、source_type、source_id、note | 单次收入/支出及实际来源；类型、名称、金额、日期必填；预计与实际和自动认定区分；导入来源需幂等 |
| `investment_plan_link` | id、user_id、rule_id、plan_month、trade_id、matched_amount、status | 可关联多笔实际成交；跨月按成交月份计入实际支出；计划与成交仅计一次；费用/部分成交对应口径待定 |

月度固定项目建议按规则与单月例外按需计算，**不同时把同一笔固定规则和自动生成流水再次求和**。如果未来采用物化实例，要用唯一键 `user_id + rule_id + month` 保证生成幂等，并定义与单次流水的唯一归属。固定收支过预计日自动认定实际，但不能误称银行确认；定投例外，以实际成交为准。

### 4.3 成交、持仓和收益

| 表 | 主要字段 | 关键约束 / 说明 |
| --- | --- | --- |
| `security` | id、market、code、name、instrument_type、quote_currency、status、source、updated_at | UNIQUE(market,code)，相同代码不同市场不能混淆；简称变化和多来源映射需设计 |
| `trade_record` | id、user_id、account_id、security_id、side、executed_at、time_order、quantity、price、trade_currency、gross_amount、settlement_currency、net_settlement、fee_status、settlement_fee_included、source_type、source_ref、status、version | 原始成交事实；用户范围的账户、证券归属必须校验；按成交时刻和明确顺序重放；同一时间顺序冲突禁止保存；费项和净额是否包含关系必须明确 |
| `trade_fee` | id、user_id、trade_id、fee_type、amount、currency、value_source | UNIQUE(user_id,trade_id,fee_type,currency)；来源区分估算/手动/账单；NULL 表示未知，不能自动填零；需核对估算值与账单 |
| `position_opening` | id、user_id、account_id、security_id、currency、cutoff_at、quantity、cost、realized_profit、source | 一个账户标的按选定期初快照重放其后成交；历史不完整要提示；期初与成交不能交叠 |
| `t_operation` | id、user_id、account_id、security_id、title、state、reason、review_text、version | 跨交易日关联；独立复盘，不直接成为额外成交或收益 |
| `t_operation_trade` | id、user_id、operation_id、trade_id、allocated_qty | 多笔与部分成交；事务内检查关联成交的账户、证券一致，跨操作占用数量不可超过成交数量；完成/未完成按数量规则判断 |
| `corporate_action` | id、security_id、type、source、source_ref、announcement_at、effective_date、status、payload | 公告/数据源事件不是用户实际到账；唯一来源引用与更正版本规则待定 |
| `corporate_action_entry` | id、user_id、account_id、security_id、action_id、event_date、quantity_change、cash_after_tax、currency、actual_status、source | 分红税后实际到账、送拆股等需要用户/对账核对，未确认不得自动改写已实现收益或持仓 |
| `market_quote` | id、security_id、price、currency、quote_at、fetched_at、source、delay_status | 保存行情时点和来源；延迟/失败明确；索引 `(security_id,quote_at)` |
| `exchange_rate` | id、base_currency、quote_currency、rate、rate_at、fetched_at、source、rate_type | 明确兑换方向和报价时间；快照引用采用的汇率，历史不被新报价覆盖；实际人民币结算优先 |
| `broker_fee_rule` | id、user_id、account_id、market、instrument_type、side、rate、minimum_fee、currency、effective_from、effective_to、source | 有效区间不重叠；费率/最低额/舍入不明确时不可臆测；费率用于估算，不替代实际费用 |

持仓和收益建议由期初状态与交易按顺序重放，计算结果可作为**可重建缓存**而不是原始事实。候选缓存需要保存来源版本、算法版本、重算状态与截止时间；历史交易修改必须重算，不能静默覆盖审计。做 T 价差是独立复盘指标，不重复加入总收益。

### 4.4 复盘、财报、导入与审计

| 表 | 主要字段 | 关键约束 / 说明 |
| --- | --- | --- |
| `investment_thesis` | id、user_id、security_id、thesis_text、assumptions、risks、effective_at、revision | 保存投资逻辑版本，历史不随修改消失 |
| `review_record` | id、user_id、review_type、security_id、t_operation_id、month、facts、judgment、action、reviewed_at | 月度、股票、做 T 复盘；关联对象需同用户校验；事实与判断分开 |
| `file_object` | id、user_id、storage_key、original_name、mime_type、size_bytes、sha256、status、created_at | 文件不直接存 MySQL；文件访问需鉴权，限制类型大小，隔离存储；元数据及对象一起备份 |
| `review_attachment` | user_id、review_id、file_id | 复盘与文件关系；同用户约束，防止越权；文件可多处关联时删除需引用检查 |
| `report_document` | id、user_id、security_id、file_id、report_type、period_start、period_end、revision、parse_status | 报告版本、期间和解析状态；替换/删除需提示引用影响，允许用户校对期间 |
| `report_segment` | id、user_id、document_id、revision、page_no、section、content、index_version | 原文与页码/章节对应；索引可重建，段落与原件同权限；不执行报告中的指令 |
| `analysis_session` | id、user_id、security_id、question、answer、model_config_id、status、created_at | 不联网搜索；记录实际采用的模型配置及范围，不能默认为允许外发财报 |
| `analysis_citation` | id、user_id、session_id、document_id、segment_id、page_no、quote_locator | 分析引用报告版本和页码/章节；文档删除后如何保留历史引用待定 |
| `import_batch` | id、user_id、account_id、file_id、source_type、status、created_at | 导入先预览校验再确认；原文件和用户数据严格隔离 |
| `import_row` | id、user_id、batch_id、row_number、source_ref、validation_status、error_code、trade_id | 同批次行号唯一；外部流水唯一性及修订由券商账单格式决定，不能仅按日期金额强制去重 |
| `audit_event` | id、user_id、actor_id、entity_type、entity_id、action、before_data、after_data、reason、created_at | 与业务更新同事务；限制访问并避免密码、验证码等内容；保留期限待确定 |

## 五、核心事务、索引和风险

1. **成交写入及修改**：用户范围验证 → 锁账户/证券的持仓范围 → 保存成交和费用 → 校验历史顺序及可售数量 → 重算并更新缓存 → 同事务记录审计 → 提交。补录、修改或撤销触发后续重算。需要考虑乐观版本、重复请求、重复导入和竞争写入；大流水全量重放可能长时间持锁，应测试后设计分段/异步方案，不能未经验证放入定时任务。
2. **做 T 关联**：在同一事务内锁定涉及的成交/分配记录，校验所有者、账户、标的和可分配数量，新增/修改关联；不能改写交易事实或把配对差额重复加进总收益。跨日、部分成交、撤销和并发竞争需测试。
3. **固定收支与月度汇总**：规则版本生效区间与单月例外保持唯一；定时认定及导入必须可重试和幂等。固定项目月初计入对比；定投以成交金额及成交月计入，不重复统计。
4. **用户隔离**：用户作用域联合索引需以用户 ID 开头；常用索引候选如 `(user_id,account_id,security_id,executed_at,time_order)`、`(user_id,month,direction,category_id)`、`(user_id,security_id,period_end)`。最终以 SQL 访问模式和 `EXPLAIN` 为依据。
5. **财报及附件**：原件、元数据、提取结果和引用应能一起恢复；用户确认外部模型前不向其发送财报。数据索引可否重建、删除与保留政策须验证。

## 六、现有实验表的兼容关系

现有 [001-trade-ledger.sql](sql/001-trade-ledger.sql) 和 `JdbcTradeLedger` 是仅支持单币种净额与空期初的**隔离实验**，并非上述正式模型的建表或迁移。正式 `trade_record` 在字段、主键、时刻精度、用户归属、费用和审计等方面均不同；不得在其上直接拼接新表或假设自动兼容。若实验库已有数据，需先确认实际使用情况、备份并设计有校验的迁移；目前没有证据表明任何环境执行过该脚本。

[核心成交表 DDL 草案](sql/002-design-core-draft.sql) 是本设计的局部示例，**不是迁移脚本**；完整表设计尚待评审。上线前需确定表结构、迁移和回滚、数据备份及恢复演练，严禁未经验证对生产执行。

## 七、需确认的关键事项

- 贷款和信用卡已明确按未还本金加利息统计，未出账金额和分期的归属仍待明确。
- 支出/收入分类改名是否影响历史展示；短月预计日期、自动认定日期、汇率来源及月末估值。
- 做 T 部分成交匹配与费用分摊；年化收益现金流及无解情况；分红、送股、配股和基金再投资的首期范围。
- 数据导入账单样本及去重；财报/OCR、模型服务和是否允许传出报告内容；短信和行情数据源。
- 数据库 MySQL 版本、标识策略、外键、归档、审计保留、实际备份恢复目标；都需要在实施前结合实际环境确定。

## 八、初始化脚本同步规范（用户要求）

- 每次新增或调整表、字段、索引、约束和必要初始化数据时，必须在同一个变更中更新**最新版完整初始化脚本**、本表设计、增量迁移脚本及回滚/恢复说明。新环境执行初始化脚本，已有环境按顺序执行未应用的增量迁移；不得对已有业务库重新执行完整初始化脚本代替迁移。
- 已应用的历史迁移脚本保持不可变，修正使用新的增量迁移；历史与最新初始化脚本产生的最终表结构和必要初始数据应一致。
- 验证至少覆盖：隔离 MySQL 中全新初始化、从受支持的旧版本升级、结构及必要数据比对、关键业务测试和备份恢复/回滚；记录数据库版本与结果。不能用 H2 验证代替 MySQL。涉及不可逆数据修改时明确影响和恢复方式。
- 当前的 `001-trade-ledger.sql` 是实验表，`002-design-core-draft.sql` 是局部评审片段；**两者都不是完整初始化脚本或可直接上线的迁移**。已建立仅针对当前实验表的 `init-experimental.sql`、`003-trade-audit-experimental.sql` 与 `004-trade-version-audit-experimental.sql`；正式基线脚本及版本化迁移尚未创建，须待表结构评审及 MySQL 环境验证后建立。

2026-12-14：实验表增加版本、操作者和修改原因字段，已同步实验初始化和增量脚本；H2 只验证列元数据一致，正式 MySQL 脚本及迁移仍待验证。

2026-12-14：确认手机号短信与账号密码两种登录，注册强制设置密码；用户密码凭证纳入逻辑表设计。无正式用户表或迁移脚本已执行，正式落表时须同步初始化及增量脚本。

2026-12-14：确认独立用户名；用户名和已验证手机号属于同一用户，正式表需设计用户名唯一约束并同步初始化与增量脚本。

2026-12-17：新增实验 `auth_user` 与 `auth_challenge`，字段和约束见 [005 实验增量](sql/005-auth-experimental.sql)，同时同步实验初始化脚本；与本文件正式候选模型不同，未在 MySQL 上验证或应用。正式模型需补齐手机号安全、会话、验证码生命周期、密钥轮换及迁移方案。

新增实验 [006 Dypns 请求表](sql/006-dypns-requests-experimental.sql)（手机号频控行及验证码请求状态），已同步实验初始化；正式设计尚须补齐过期清理、并发竞争、配额与历史数据处理，未在 MySQL 实测。

新增实验会话表 [007-session-experimental.sql](sql/007-session-experimental.sql)，同步实验初始化脚本；仅保存令牌摘要，实验 H2 已验证列一致，正式 MySQL、会话清理及数据保留策略待验证。

密码频控增加实验表 [008-password-throttle-experimental.sql](sql/008-password-throttle-experimental.sql)，以维度和 HMAC 摘要为键，记录窗口和次数；已同步实验初始化脚本，尚未用于 MySQL 或生产，清理策略和并发实测待设计。

收支新增实验表 [009-cashflow-experimental.sql](sql/009-cashflow-experimental.sql)，同步实验初始化脚本；当前仅人民币、规则变更与单月例外实验，尚缺审计和正式模型，不得直接应用生产。


## 财务助手权限实验表（阶段 2）

`assistant_finance_permission` 以 `user_id` 为主键并关联 `auth_user`，保存 `assistant_enabled`、`tool_enabled`、`scope_enabled` 三项开关；缺少行或任一项关闭均拒绝。范围目前固定为本人已登记人民币支出，不能指定其他用户。查询锁定授权行并在同一事务读取财务数据；设置操作锁用户行，再更新或创建权限，防止并发首次保存重复插入。涉及的行锁及长期查询可能增加等待，必须在隔离 MySQL 实测。该表无权限变更审计与版本历史，不是正式权限模型。

[010 实验增量](sql/010-assistant-permission-experimental.sql)与 [实验初始化](sql/init-experimental.sql)已同步。回退先停止助手调用和授权写入、备份并确认保留要求；删除表会丢失所有授权，恢复后默认拒绝。仅在隔离环境验证后执行增量脚本中的回滚说明；不对已有库重跑完整初始化。尚未执行 MySQL/RDS 迁移或恢复演练。

## 3.2 收支修订实验

[011 增量及回滚](sql/011-cash-revision-experimental.sql)适用于已执行 010 的隔离实验库。[完整初始化](sql/init-experimental.sql)用于新库。无新增种子数据，历史迁移保持原样。

| 表 | 变化与用途 |
| --- | --- |
| cash_category | revision INT 默认 1。方向不变，停用保留原关联。按 user_id 锁定用户后校验同方向名称，存量同名项不自动合并 |
| cash_single_entry | revision INT 默认 1，note VARCHAR(300) 可空。沿用 DECIMAL(28,8)、用户与分类联合外键、用户日期索引 |
| cash_revision | 主键为 user_id、entity_kind、entity_id、revision。每次修订保存被替换版本的名称和替换时间（Unix 秒）。CATEGORY 保存方向、启用状态，ENTRY 保存分类编号、金额、发生日、备注。仅本人可操作，user_id 同时为操作者和所有者 |

最新版本在业务表，旧版本在历史表。升级前的当前记录从版本 1 开始，已有流水备注为空。无法推断升级前已丢失的历史。查询汇总仅使用当前表。上线前检查存量重名、排序规则、并发锁和审计保留策略。DDL 可能等待元数据锁或隐式提交，停写备份后执行，逐项核对版本、金额及历史。回退优先恢复备份，直接删除历史表及新增列会丢失修订历史与备注。

## 3.3 固定项目及审计实验

[012 增量和回滚说明](sql/012-fixed-history-experimental.sql)适用于 011 基线，已同步[完整初始化](sql/init-experimental.sql)。无新增种子数据。

- cash_fixed_rule 增加 revision INT 默认 1 和 investment SMALLINT 默认 0。旧记录按普通规则保留原统计范围，升级前须人工核对是否曾用普通规则代记定投，不按名称猜测。新建定投必须显式标记。项目名称、分类和用途创建后不变。
- cash_fixed_version 继续按用户、规则和起始月保存版本，生效区间首尾均包含，末版可无结束月份。cash_fixed_override 按用户、规则、目标月唯一。既有例外不受改价影响。
- cash_fixed_history 主键为 user_id、rule_id、revision，联合外键指向本人规则。保存被替换版本的起止月、金额、预计日、目标月原例外标志、金额与原因，另存操作类型 VERSION、ADJUST、SKIP 或 RESTORE 以及 Unix 秒。旧例外不存在时 skipped 为空。最新值保存在业务表。仅本人可操作，未回填升级前缺失的历史。
- 不可直接回退含定投的库，否则旧应用会把定投计入普通支出。优先恢复备份，历史快照和版本列删除后不可恢复。

## 3.4 账户与月度快照实验

[013 增量与回滚说明](sql/013-monthly-balance-experimental.sql)适用于 012 实验基线，已同步[完整初始化](sql/init-experimental.sql)。本阶段 14 家常用银行作为页面默认选项，补充机构名称随账户保存，页面复用当月本人账户中的银行名称。无数据库种子数据，未实施正式 bank_dict 和外币折算。

| 实验表 | 字段与规则 |
| --- | --- |
| balance_account | user_id 和 id 联合主键，关联 auth_user。同一用户同类别名称唯一。kind、name、bank_name、currency、start_month、end_month、revision 分别保存类别、名称、银行、币种、起止月份和并发版本 |
| balance_snapshot | user_id、account_id、target_month、revision 联合主键，联合外键指向本人账户。按用户名下月份、账户及版本建索引。余额日期、来源和服务端确认秒数随版本保存 |

金额均为 DECIMAL(28,8)。TOTAL 仅存 amount，DETAIL 按账户存 cash_amount、holding_amount（不含基金）及 fund_amount，DEBT 仅存 principal 和 interest_amount。非本模式列为 NULL。每月每户最大版本为当前确认值，旧版本保留供审计。未确认不插入快照，前月仅用作建议。账户基础信息修改增加版本，历史页面显示现名。先锁本人账户再读版本和写入，防止并发重复确认、用旧上月值确认以及停用时截断已确认月份。

## 3.5 月度财务复盘实验

[014 增量和回滚说明](sql/014-monthly-review-experimental.sql)以 013 为基线，已同步[完整初始化](sql/init-experimental.sql)。无新增种子数据。

finance_month_review 以 user_id、target_month、revision 为联合主键，user_id 外键指向 auth_user。target_month 为 YYYYMM。facts、judgment、action_plan 分别存事实、判断、计划，saved_seconds 为服务端保存时间。提交时核对前一版，修订只追加，按本人和月份取最大版本。正文为个人信息，备份、访问和日志均需控制。没有复制财务金额或账户明细。

## 第四阶段实验表（2026-12-31）

[015 增量及空库回退](sql/015-investment-experimental.sql)从 014 升级，已同步[完整初始化](sql/init-experimental.sql)，无种子数据。以下为本地物理实现，前文设计表仅供评审。

| 表 | 职责 |
| --- | --- |
| invest_book | 本人证券账户下市场与代码唯一，保存期初数量、人民币总成本、截止秒及并发版本 |
| invest_fill | 按成交版本扩展价格、实际费用、定投计划与计划月，汇总仅取当前有效买入 |
| invest_record | 按本人、账本、记录和修订号保存复盘、分红与市值版本 |
| invest_t_leg | 按复盘版本保存参与配对的成交编号和数量，重算使用最新成交 |

沿用 ledger_scope、ledger_trade 和审计，旧实验流水不自动认领。应用事务校验用户、账户有效期、计划及跨组数量。回退须覆盖原账本，详见[部署风险和本地验证](05-deployment.md)。

## 第五阶段实验表

[016 增量与空库回退](sql/016-research-experimental.sql)基于 015，已同步[完整初始化](sql/init-experimental.sql)。两张表均以 user_id、book_id 外键关联本人 invest_book，无种子数据。

- invest_snapshot 按本人、账本、来源、行情 UTC 秒唯一，保存获取时间、币种、价格、汇率及时间、公告标题、地址和发布时间。重复时点保留首条，不覆盖历史。
- invest_report 按本人、账本、报告编号定位。报告期可纠正，同期不同内容各自保存。原件 SHA-256 在本人账本内唯一。MEDIUMBLOB 保存原件，MEDIUMTEXT 按换页符保存原页序文本，状态 READY、PARTIAL、EMPTY 分别对应有文字、部分空页和全部无文字。删除整行，不另存检索索引或引用副本。
