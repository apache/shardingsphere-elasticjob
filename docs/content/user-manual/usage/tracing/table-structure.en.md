+++
title = "Table Structure"
weight = 4
chapter = true
+++

When the relational database (RDB) tracing is used, ElasticJob automatically creates two tables `JOB_EXECUTION_LOG` and `JOB_STATUS_TRACE_LOG` in the database of the tracing data source, and creates the index `TASK_ID_STATE_INDEX` on the `task_id` and `state` columns of `JOB_STATUS_TRACE_LOG`.
The tables and the index `TASK_ID_STATE_INDEX` are only created when the tables do not exist, and existing tables are not altered except for a one-time unique index migration on `JOB_STATUS_TRACE_LOG.id` in MySQL (see MySQL `JOB_STATUS_TRACE_LOG` Unique Index Migration below).
A table of the same name in another schema of the database counts only if the data source reaches it without a schema name, for example through the schema search path.

The column lengths below are the same as the DDL of every database, while the type names vary slightly between databases, for example Oracle uses `NUMBER` for integer columns, `is_success` is `BOOLEAN` in PostgreSQL and GaussDB, and SQLServer uses `DATETIME` for time columns.
The DDL of each database is defined in `META-INF/sql/{database type}.properties` of `elasticjob-tracing-rdb`.
In MySQL, both tables use the auto increment column `auto_id` as the primary key, while `id` is a unique key (`id` in `JOB_EXECUTION_LOG`, and `uq_job_status_trace_log_id` in newly created `JOB_STATUS_TRACE_LOG` tables or `JOB_STATUS_TRACE_LOG_ID_UNIQUE` after migration).
In the tables which this version creates on SQL Server, the columns `job_name`, `task_id`, `original_task_id`, `hostname`, `failure_cause` and `message` are `NVARCHAR` instead of `VARCHAR`.

## JOB_EXECUTION_LOG Columns

| Column name      | Column type   | Required | Describe                                                                                |
|------------------|:--------------|:---------|:----------------------------------------------------------------------------------------|
| id               | VARCHAR(40)   | Yes      | Primary key (unique key in MySQL, where `auto_id` is the primary key)                   |
| job_name         | VARCHAR(100)  | Yes      | Job name                                                                                |
| task_id          | VARCHAR(255)  | Yes      | Task name, see below for the format.                                                    |
| hostname         | VARCHAR(255)  | Yes      | Hostname                                                                                |
| ip               | VARCHAR(50)   | Yes      | IP                                                                                      |
| sharding_item    | INT           | Yes      | Sharding item                                                                           |
| execution_source | VARCHAR(20)   | Yes      | Source of job execution. The value options are `NORMAL_TRIGGER`, `MISFIRE`, `FAILOVER`. |
| failure_cause    | VARCHAR(4000) | No       | The reason for execution failure, truncated to 4000 characters, or to 4000 bytes of UTF-8 on Oracle, DB2, SQL Server, GaussDB and PostgreSQL with `SQL_ASCII` server encoding.                         |
| is_success       | INT           | Yes      | Execute successfully or not                                                             |
| start_time       | TIMESTAMP     | No       | Job start time                                                                          |
| complete_time    | TIMESTAMP     | No       | Job end time                                                                            |

`JOB_EXECUTION_LOG` records the execution history of each sharding item in each job execution.
There are two steps:

1. When the job is executed, program will create one record in the `JOB_EXECUTION_LOG`, and all fields except `failure_cause` and `complete_time` are not empty.
1. When the job completes execution, program will update the record, update the columns of `is_success`, `complete_time` and `failure_cause`(if the job execution fails).

## JOB_STATUS_TRACE_LOG Columns

| Column name      | Column type   | Required | Describe                                                                                                       |
|------------------|:--------------|:---------|:---------------------------------------------------------------------------------------------------------------|
| id               | VARCHAR(40)   | Yes      | Primary key (unique key in MySQL, where `auto_id` is the primary key)                                          |
| job_name         | VARCHAR(100)  | Yes      | Job name                                                                                                       |
| original_task_id | VARCHAR(255)  | Yes      | Original task name, the same as task_id if there is no original task.                    |
| task_id          | VARCHAR(255)  | Yes      | Task name, see below for the format.                                                                           |
| slave_id         | VARCHAR(50)   | Yes      | IP address of the server executing the job                                                                     |
| execution_type   | VARCHAR(20)   | Yes      | Type of job execution, the value options are `READY`, `FAILOVER`.                                              |
| sharding_item    | VARCHAR(100)  | Yes      | Collection of sharding items, see below for the format, `[]` if there is none.                                                        |
| state            | VARCHAR(20)   | Yes      | State of job execution, the values written by ElasticJob are `TASK_STAGING`, `TASK_RUNNING`, `TASK_FINISHED`, `TASK_ERROR`. |
| message          | VARCHAR(4000) | No       | Message, truncated to 4000 characters, or to 4000 bytes of UTF-8 on Oracle, DB2, SQL Server, GaussDB and PostgreSQL with `SQL_ASCII` server encoding.                                                                         |
| creation_time    | TIMESTAMP     | No       | Create time                                                                                                    |

`JOB_STATUS_TRACE_LOG` record the job status changes.
Through the `task_id`, user can query the life cycle and running track of the job status change.

## Format of Task Name and Sharding Items

The format of `task_id` is `{job name}@-@{sharding items}@-@{execution type}@-@{job instance ID}`, where the sharding items are all the sharding items executed by the job instance in this run, and the execution type is the same as the `execution_type` column of `JOB_STATUS_TRACE_LOG`.
The job instance ID is `{IP}@-@{process ID}-{random suffix}`, where the random suffix is 8 hexadecimal digits generated once for each JVM.
When a job instance executes the same sharding items many times, the `task_id` stays the same, and the executions can be told apart by the `creation_time` of `JOB_STATUS_TRACE_LOG`.
The `sharding_item` column of `JOB_STATUS_TRACE_LOG` uses the same format for sharding items.

Sharding items are sorted and deduplicated, then every 3 or more consecutive sharding items are written as a range `first-last`, and the segments are separated by commas.
For example, sharding items `0, 1, 2, 3, 5, 7, 8, 9` are written as `0-3,5,7-9`, and the `task_id` looks like `myJob@-@0-3,5,7-9@-@READY@-@192.168.0.1@-@12345-53e6b20e`; sharding items `0, 1` are still written as `0,1`.
The built-in sharding strategies assign each job instance a consecutive range of sharding items plus at most one remaining sharding item, so the length of `task_id` and `sharding_item` hardly grows with the sharding total count.
Records written by earlier versions list every sharding item, for example `0,1,2` in `task_id` and `[0, 1, 2]` in `sharding_item`.

Oracle, DB2, GaussDB (except in PG compatibility mode) and PostgreSQL with `SQL_ASCII` server encoding count the length of `VARCHAR` in bytes. `job_name` is not truncated, so writing the tracing data fails if it is longer than 100 bytes, such as more than 33 Chinese characters in UTF-8. Shorten the job name or widen the column.

On SQL Server, new tables have `NVARCHAR` columns for `job_name`, `task_id`, `original_task_id`, `hostname`, `failure_cause` and `message`, so that they store any character whatever the collation of the database. Their length counts UTF-16 code units, so `job_name` holds 100 Chinese characters.
ElasticJob binds these values as national character strings, so they are also kept if the connection URL has `sendStringParametersAsUnicode=false`.
jTDS 1.3.1 cannot do this: with jTDS and `sendStringParametersAsUnicode=false`, characters missing from the code page are still stored as `?`, so leave the property at its default `true`.
Tables created by earlier versions have `VARCHAR` columns, which store the characters missing from the code page of the collation as `?`, and count the length in bytes. Change them manually, with the lengths of your tables if you have widened them, while no job is writing tracing data:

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

Characters which have already been stored as `?` cannot be recovered.

SQL Server limits the key of a nonclustered index to 1700 bytes, so `TASK_ID_STATE_INDEX` on `(task_id, state)` covers a `task_id` of at most `NVARCHAR(840)`.
If you have widened `task_id` beyond 840, keep your length, at most 4000, and create the index with `task_id` as an included column, instead of the last statement above:

```sql
CREATE INDEX TASK_ID_STATE_INDEX ON JOB_STATUS_TRACE_LOG (state) INCLUDE (task_id);
```

Queries by `task_id` then scan the index instead of seeking in it. With `(task_id, state)` as the key, creating the index fails if a stored `task_id` is too long for it, and otherwise writing the tracing data of a `task_id` of more than 840 characters may fail.
Do the same when you widen `task_id` of a table which already has `NVARCHAR` columns beyond 840.
Check that the index has been created successfully, as ElasticJob only creates it together with the table and never adds it to an existing table.

If a custom sharding strategy assigns many non-consecutive sharding items to a job instance, `task_id` and `sharding_item` may still exceed the column lengths above, and writing the tracing data will fail.
Since ElasticJob does not alter existing column definitions, the related columns need to be widened manually, for example in MySQL:

```sql
ALTER TABLE JOB_EXECUTION_LOG MODIFY task_id VARCHAR(1000) NOT NULL;
ALTER TABLE JOB_STATUS_TRACE_LOG MODIFY original_task_id VARCHAR(1000) NOT NULL, MODIFY task_id VARCHAR(1000) NOT NULL, MODIFY sharding_item VARCHAR(1000) NOT NULL;
```

In PostgreSQL:

```sql
ALTER TABLE JOB_EXECUTION_LOG ALTER COLUMN task_id TYPE VARCHAR(1000);
ALTER TABLE JOB_STATUS_TRACE_LOG ALTER COLUMN original_task_id TYPE VARCHAR(1000), ALTER COLUMN task_id TYPE VARCHAR(1000), ALTER COLUMN sharding_item TYPE VARCHAR(1000);
```

For other databases, please use the corresponding syntax.
Altering columns of a large table may lock or rebuild the table, so please do it during off-peak hours.

## MySQL JOB_STATUS_TRACE_LOG Unique Index Migration

In MySQL, `JOB_STATUS_TRACE_LOG` tables created by ElasticJob 3.0.1 to 3.0.5 only define `PRIMARY KEY (auto_id)` and have no unique index on `id`.
Newly created tables define `UNIQUE KEY uq_job_status_trace_log_id (id)`.

When RDB tracing initializes for a MySQL data source while a job bootstrap is created, if an existing `JOB_STATUS_TRACE_LOG` table has no unique index on `id`, ElasticJob runs the following migration statements synchronously on the startup thread:

1. If the `auto_id` column exists, scan for duplicated `id` values with `SELECT id FROM JOB_STATUS_TRACE_LOG GROUP BY id HAVING COUNT(*) > 1`.
1. For each duplicated `id`, query `SELECT auto_id FROM JOB_STATUS_TRACE_LOG WHERE id = ? ORDER BY auto_id` and delete every row except the one with the lowest `auto_id` using `DELETE FROM JOB_STATUS_TRACE_LOG WHERE auto_id = ?`.
1. Add the unique constraint with `ALTER TABLE JOB_STATUS_TRACE_LOG ADD CONSTRAINT JOB_STATUS_TRACE_LOG_ID_UNIQUE UNIQUE (id)`.

Because the full-table scan and index build run synchronously during startup, job bootstrap creation blocks until they finish, which can take significant time on a large table (for example, millions of rows, since ElasticJob does not delete old tracing rows).
The migration requires the `SELECT` and `ALTER` privileges on `JOB_STATUS_TRACE_LOG` (and `DELETE` if duplicate `id` rows exist), and deletes duplicate history rows with the same `id`.

If the migration fails (for example, because the database account lacks the `ALTER` privilege), ElasticJob logs a warning and continues using the existing table without the unique constraint so that the RDB tracing listener stays registered and tracing events continue to be written.
Because the table still lacks a unique index on `id`, duplicate status events with the same `id` are not deduplicated by the database, and the next process start (or another `DataSource` instance) will attempt the migration again.

To avoid blocking application startup on a large table, deduplicate rows with the same `id` and add a unique index on `id` manually during off-peak hours before upgrading, for example:

```sql
ALTER TABLE JOB_STATUS_TRACE_LOG ADD CONSTRAINT JOB_STATUS_TRACE_LOG_ID_UNIQUE UNIQUE (id);
```

ElasticJob checks whether any unique index on `id` already exists in the current schema and skips the startup migration once one is present.
