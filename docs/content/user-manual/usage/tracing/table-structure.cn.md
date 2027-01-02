+++
title = "表结构说明"
weight = 4
chapter = true
+++

使用关系型数据库（RDB）事件追踪时，ElasticJob 会在事件追踪数据源对应的库中自动创建 JOB_EXECUTION_LOG 和 JOB_STATUS_TRACE_LOG 两张表，并在 JOB_STATUS_TRACE_LOG 的 task_id 和 state 字段上创建索引 TASK_ID_STATE_INDEX。
表和索引只在表不存在时创建，已有的表不会被修改。
数据库其他 schema 中的同名表，仅当数据源不带 schema 名即可访问时（例如通过 schema 搜索路径）才视为已存在。

下表中的字段长度与各数据库的建表语句一致，字段类型名称因数据库而略有差异，例如 Oracle 的整数字段为 `NUMBER`，PostgreSQL 和 GaussDB 的 `is_success` 为 `BOOLEAN`，SQLServer 的时间字段为 `DATETIME`。
各数据库的建表语句见 `elasticjob-tracing-rdb` 中的 `META-INF/sql/{数据库类型}.properties`。
在 MySQL 中，两张表以自增列 `auto_id` 作为主键。
本版本在 SQL Server 上新建的表中，`job_name`、`task_id`、`original_task_id`、`hostname`、`failure_cause` 和 `message` 字段为 `NVARCHAR`，而不是 `VARCHAR`。

## JOB_EXECUTION_LOG 字段含义

| 字段名称             | 字段类型          | 是否必填 | 描述                                           |
|------------------|:--------------|:-----|:---------------------------------------------|
| id               | VARCHAR(40)   | 是    | 主键                                           |
| job_name         | VARCHAR(100)  | 是    | 作业名称                                         |
| task_id          | VARCHAR(255)  | 是    | 任务名称，格式见下文                                   |
| hostname         | VARCHAR(255)  | 是    | 主机名称                                         |
| ip               | VARCHAR(50)   | 是    | 主机IP                                         |
| sharding_item    | INT           | 是    | 分片项                                          |
| execution_source | VARCHAR(20)   | 是    | 作业执行来源。可选值为NORMAL_TRIGGER, MANUAL_TRIGGER, MISFIRE, FAILOVER。MANUAL_TRIGGER 表示通过 `JobOperateAPI#trigger` 触发的定时作业执行，一次性作业始终记录为 NORMAL_TRIGGER |
| failure_cause    | VARCHAR(4000) | 否    | 执行失败原因，超过 4000 个字符（Oracle、DB2、SQL Server、GaussDB 和服务器编码为 `SQL_ASCII` 的 PostgreSQL 上为 4000 字节的 UTF-8 编码）的部分会被截断                    |
| is_success       | INT           | 是    | 是否执行成功                                       |
| start_time       | TIMESTAMP     | 否    | 作业开始执行时间                                     |
| complete_time    | TIMESTAMP     | 否    | 作业结束执行时间                                     |

JOB_EXECUTION_LOG 记录作业每次执行时每个分片项的执行历史。
分为两个步骤：

1. 作业开始执行时向数据库插入数据，除 failure_cause 和 complete_time 外的其他字段均不为空。
1. 作业完成执行时向数据库更新数据，更新 is_success, complete_time 和 failure_cause(如果作业执行失败)。

## JOB_STATUS_TRACE_LOG 字段含义

| 字段名称             | 字段类型          | 是否必填 | 描述                                                                         |
|------------------|:--------------|:-----|:---------------------------------------------------------------------------|
| id               | VARCHAR(40)   | 是    | 主键                                                                         |
| job_name         | VARCHAR(100)  | 是    | 作业名称                                                                       |
| original_task_id | VARCHAR(255)  | 是    | 原任务名称，没有原任务时与 task_id 相同                                         |
| task_id          | VARCHAR(255)  | 是    | 任务名称，格式见下文                                                                 |
| slave_id         | VARCHAR(50)   | 是    | 执行作业服务器的 IP 地址                                                             |
| execution_type   | VARCHAR(20)   | 是    | 任务执行类型，可选值为READY, FAILOVER                                                 |
| sharding_item    | VARCHAR(100)  | 是    | 分片项集合，格式见下文，没有分片项时为 `[]`                                                                |
| state            | VARCHAR(20)   | 是    | 任务执行状态，ElasticJob 写入的值为TASK_STAGING, TASK_RUNNING, TASK_FINISHED, TASK_ERROR |
| message          | VARCHAR(4000) | 否    | 相关信息，超过 4000 个字符（Oracle、DB2、SQL Server、GaussDB 和服务器编码为 `SQL_ASCII` 的 PostgreSQL 上为 4000 字节的 UTF-8 编码）的部分会被截断                                                    |
| creation_time    | TIMESTAMP     | 否    | 记录创建时间                                                                     |

JOB_STATUS_TRACE_LOG 记录作业状态变更痕迹表。
可通过 task_id 查询作业状态变化的生命周期和运行轨迹。

## 任务名称与分片项格式

task_id 的格式为 `{作业名称}@-@{分片项}@-@{执行类型}@-@{作业实例 ID}`，其中的分片项是作业实例本次执行的全部分片项，执行类型与 JOB_STATUS_TRACE_LOG 的 execution_type 字段取值相同。
作业实例 ID 的格式为 `{IP}@-@{进程 ID}-{随机后缀}`，其中的随机后缀是每个 JVM 进程生成一次的 8 位十六进制数。
同一作业实例以相同的分片项多次执行时 task_id 相同，可通过 JOB_STATUS_TRACE_LOG 的 creation_time 区分各次执行。
JOB_STATUS_TRACE_LOG 的 sharding_item 字段使用相同的分片项格式。

分片项会先排序去重，再将 3 个及以上的连续分片项写成 `起始-结束` 形式的区间，各段之间以逗号分隔。
例如分片项 `0, 1, 2, 3, 5, 7, 8, 9` 写作 `0-3,5,7-9`，task_id 形如 `myJob@-@0-3,5,7-9@-@READY@-@192.168.0.1@-@12345-53e6b20e`；分片项 `0, 1` 仍写作 `0,1`。
内置分片策略分配给每个作业实例的分片项是一段连续区间，至多再加 1 个余数分片项，因此 task_id 和 sharding_item 的长度基本不随分片总数增长。
旧版本写入的记录会列出每个分片项，例如 task_id 中的 `0,1,2` 和 sharding_item 中的 `[0, 1, 2]`。

Oracle、DB2、GaussDB（PG 兼容模式除外）和服务器编码为 `SQL_ASCII` 的 PostgreSQL 按字节计算 `VARCHAR` 的长度。job_name 不会被截断，超过 100 字节时（例如 UTF-8 编码下超过 33 个汉字），事件追踪数据写入失败，请缩短作业名称或加宽该字段。

在 SQL Server 上，新建的表中 `job_name`、`task_id`、`original_task_id`、`hostname`、`failure_cause` 和 `message` 字段为 `NVARCHAR`，因此无论数据库使用何种排序规则（collation）都能存储任意字符。其长度按 UTF-16 编码单元计算，所以 `job_name` 可容纳 100 个汉字。
ElasticJob 以国家字符集字符串（national character string）绑定这些值，因此连接 URL 中设置 `sendStringParametersAsUnicode=false` 时也能完整保存。
jTDS 1.3.1 不支持这样绑定：使用 jTDS 且设置 `sendStringParametersAsUnicode=false` 时，代码页中没有的字符仍会存储为 `?`，请保留该属性的默认值 `true`。
旧版本创建的表使用 `VARCHAR` 字段，排序规则的代码页中没有的字符会存储为 `?`，且长度按字节计算。请在没有作业写入事件追踪数据时手动修改这些字段，如果曾经加宽过字段，请使用实际的长度：

```sql
DROP INDEX TASK_ID_STATE_INDEX ON JOB_STATUS_TRACE_LOG;
ALTER TABLE JOB_EXECUTION_LOG ALTER COLUMN job_name NVARCHAR(100) NOT NULL;
ALTER TABLE JOB_EXECUTION_LOG ALTER COLUMN task_id NVARCHAR(255) NOT NULL;
ALTER TABLE JOB_EXECUTION_LOG ALTER COLUMN hostname NVARCHAR(255) NOT NULL;
ALTER TABLE JOB_EXECUTION_LOG ALTER COLUMN failure_cause NVARCHAR(4000) NULL;
ALTER TABLE JOB_STATUS_TRACE_LOG ALTER COLUMN job_name NVARCHAR(100) NOT NULL;
ALTER TABLE JOB_STATUS_TRACE_LOG ALTER COLUMN original_task_id NVARCHAR(255) NOT NULL;
ALTER TABLE JOB_STATUS_TRACE_LOG ALTER COLUMN task_id NVARCHAR(255) NOT NULL;
ALTER TABLE JOB_STATUS_TRACE_LOG ALTER COLUMN message NVARCHAR(4000) NULL;
CREATE INDEX TASK_ID_STATE_INDEX ON JOB_STATUS_TRACE_LOG (task_id, state);
```

已经存储为 `?` 的字符无法恢复。

SQL Server 限制非聚集索引的键最多 1700 字节，因此以 `(task_id, state)` 为键的 `TASK_ID_STATE_INDEX` 最多支持 `NVARCHAR(840)` 的 `task_id`。
如果 `task_id` 已加宽到超过 840，请保留原长度（最大 4000），并把 `task_id` 作为包含列来创建索引，用以下语句替换上面的最后一条语句：

```sql
CREATE INDEX TASK_ID_STATE_INDEX ON JOB_STATUS_TRACE_LOG (state) INCLUDE (task_id);
```

此时按 `task_id` 查询只能扫描该索引，无法按键查找。如果仍以 `(task_id, state)` 为键，已存储的 `task_id` 过长时索引会创建失败；否则，`task_id` 超过 840 个字符的事件追踪数据可能写入失败。
把已经是 `NVARCHAR` 字段的表的 `task_id` 加宽到超过 840 时，也请同样处理。
请确认索引已创建成功：ElasticJob 只在建表时一并创建该索引，不会为已有的表补建。

如果自定义分片策略给作业实例分配了大量不连续的分片项，task_id 和 sharding_item 仍可能超出上述字段长度，导致事件追踪数据写入失败。
由于已有的表不会被修改，此时需要手动加宽相关字段，例如 MySQL：

```sql
ALTER TABLE JOB_EXECUTION_LOG MODIFY task_id VARCHAR(1000) NOT NULL;
ALTER TABLE JOB_STATUS_TRACE_LOG MODIFY original_task_id VARCHAR(1000) NOT NULL, MODIFY task_id VARCHAR(1000) NOT NULL, MODIFY sharding_item VARCHAR(1000) NOT NULL;
```

PostgreSQL：

```sql
ALTER TABLE JOB_EXECUTION_LOG ALTER COLUMN task_id TYPE VARCHAR(1000);
ALTER TABLE JOB_STATUS_TRACE_LOG ALTER COLUMN original_task_id TYPE VARCHAR(1000), ALTER COLUMN task_id TYPE VARCHAR(1000), ALTER COLUMN sharding_item TYPE VARCHAR(1000);
```

其他数据库请使用相应的语法。
在数据量较大的表上修改字段可能会锁表或重建表，请在业务低峰期执行。
