+++
title = "Table Structure"
weight = 4
chapter = true
+++

When the relational database (RDB) tracing is used, ElasticJob automatically creates two tables `JOB_EXECUTION_LOG` and `JOB_STATUS_TRACE_LOG` in the database of the tracing data source, and creates the index `TASK_ID_STATE_INDEX` on the `task_id` and `state` columns of `JOB_STATUS_TRACE_LOG`.
The tables and the index are only created when the tables do not exist, and existing tables are never altered.
A table of the same name in another schema of the database counts only if the data source reaches it without a schema name, for example through the schema search path.

The column lengths below are the same as the DDL of every database, while the type names vary slightly between databases, for example Oracle uses `NUMBER` for integer columns, `is_success` is `BOOLEAN` in PostgreSQL and GaussDB, and SQLServer uses `DATETIME` for time columns.
The DDL of each database is defined in `META-INF/sql/{database type}.properties` of `elasticjob-tracing-rdb`.
In MySQL, both tables use the auto increment column `auto_id` as the primary key.

## JOB_EXECUTION_LOG Columns

| Column name      | Column type   | Required | Describe                                                                                |
|------------------|:--------------|:---------|:----------------------------------------------------------------------------------------|
| id               | VARCHAR(40)   | Yes      | Primary key                                                                             |
| job_name         | VARCHAR(100)  | Yes      | Job name                                                                                |
| task_id          | VARCHAR(255)  | Yes      | Task name, see below for the format.                                                    |
| hostname         | VARCHAR(255)  | Yes      | Hostname                                                                                |
| ip               | VARCHAR(50)   | Yes      | IP                                                                                      |
| sharding_item    | INT           | Yes      | Sharding item                                                                           |
| execution_source | VARCHAR(20)   | Yes      | Source of job execution. The value options are `NORMAL_TRIGGER`, `MANUAL_TRIGGER`, `MISFIRE`, `FAILOVER`. `MANUAL_TRIGGER` is a run of a scheduled job which was started by `JobOperateAPI#trigger`, a one-off job is always recorded as `NORMAL_TRIGGER`. |
| failure_cause    | VARCHAR(4000) | No       | The reason for execution failure, truncated to 4000 characters, or to 4000 bytes of UTF-8 on Oracle, DB2, SQL Server and GaussDB.                         |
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
| id               | VARCHAR(40)   | Yes      | Primary key                                                                                                    |
| job_name         | VARCHAR(100)  | Yes      | Job name                                                                                                       |
| original_task_id | VARCHAR(255)  | Yes      | Original task name, the same as task_id if there is no original task.                    |
| task_id          | VARCHAR(255)  | Yes      | Task name, see below for the format.                                                                           |
| slave_id         | VARCHAR(50)   | Yes      | IP address of the server executing the job                                                                     |
| execution_type   | VARCHAR(20)   | Yes      | Type of job execution, the value options are `READY`, `FAILOVER`.                                              |
| sharding_item    | VARCHAR(100)  | Yes      | Collection of sharding items, see below for the format, `[]` if there is none.                                                        |
| state            | VARCHAR(20)   | Yes      | State of job execution, the values written by ElasticJob are `TASK_STAGING`, `TASK_RUNNING`, `TASK_FINISHED`, `TASK_ERROR`. |
| message          | VARCHAR(4000) | No       | Message, truncated to 4000 characters, or to 4000 bytes of UTF-8 on Oracle, DB2, SQL Server and GaussDB.                                                                         |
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

Oracle, DB2, SQL Server and GaussDB (except in PG compatibility mode) count the length of `VARCHAR` in bytes. `job_name` is not truncated, so writing the tracing data fails if it is longer than 100 bytes, such as more than 33 Chinese characters in UTF-8. Shorten the job name or widen the column.

If a custom sharding strategy assigns many non-consecutive sharding items to a job instance, `task_id` and `sharding_item` may still exceed the column lengths above, and writing the tracing data will fail.
Since existing tables are never altered, the related columns need to be widened manually, for example in MySQL:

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
