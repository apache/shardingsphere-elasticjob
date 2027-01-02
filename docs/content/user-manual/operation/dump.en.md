+++
title = "Dump Job Information"
weight = 2
chapter = true
+++

Using ElasticJob may meet some distributed problem which is not easy to observe.

Because of developer cannot debug in production environment, ElasticJob provide `dump` command to export job runtime information for debugging.

For security reason, the information dumped had already mask sensitive information: real IPv4 and IPv6 addresses are replaced with `ip1`, `ip2` ...  
In `jobExtraConfigurations` of the job configuration, which holds the data source of RDB tracing, values whose key, ignoring case, contains `password`, `secret` or `userOverrides`, or ends with `user`, `users`, `username`, `token`, `apiKey`, `url` or `properties`, are replaced with `******`.
Other content is dumped as it is, including `props` and `jobParameter` of the job, so check the dump for secrets before you share it.

## Open Listener Port

To open listener port using Java, refer to [Java API job information export configuration](/en/user-manual/usage/job-api/java-api/#job-dump).
To open listener port using Spring Boot Starter, refer to [Spring Boot Starter job information export configuration](/en/user-manual/configuration/spring-boot-starter/#dump-job-info-configuration).
To open listener port using Spring Namespace, refer to [Spring namespace job information export configuration](/en/user-manual/configuration/spring-namespace).

## Execute Dump

The command and its output are always encoded in UTF-8. If the job name contains non-ASCII characters, run the command in a UTF-8 terminal.

**Dump to stdout**

```bash
echo "dump@jobName" | nc <job server IP address> 9888
```

![Dump](https://shardingsphere.apache.org/elasticjob/current/img/dump/dump.jpg)

**Dump to file**

```bash
echo "dump@jobName" | nc <job server IP address> 9888 > job_debug.txt
```

## Dump Content

Each line of the dump is a node of the job in the registry center, in the format of `path | value`. The value is read from the registry center directly.

If the value read through the cache of the registry center is different from the value read directly, the line is in the format of `path | value | path | cache value`.
It may indicate that the cache is not in sync with the registry center.
