+++
title = "Dump Job Information"
weight = 2
chapter = true
+++

Using ElasticJob may meet some distributed problem which is not easy to observe.

Because of developer cannot debug in production environment, ElasticJob provide `dump` command to export job runtime information for debugging.

For security reason, the information dumped had already mask sensitive information: real IPv4 and IPv6 addresses are replaced with `ip1`, `ip2` ...  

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

## Connection Limits

The listener has no authentication, so open the port only to hosts which you trust. It limits what a connection may use:

* a command must be complete within 5 seconds and have at most 1024 characters;
* at most 16 connections are served at a time;
* sending the response must finish within 30 seconds, which a client that reads too slowly prevents.

A connection which exceeds one of the first two limits is closed without a response.
When the listener is closed, it closes its connections, except those whose response is being sent, which receive it completely within the limit above.
A connection whose response is not sent in time is reset, so what was received of the response is incomplete.
On macOS, a client which is still receiving may miss the reset. It then receives nothing more, and `dump` of the operation API fails after its timeout.
The `dump` method of the operation API fails if it cannot connect within 10 seconds or receives nothing for 60 seconds,
and if the connection is closed or reset instead of responding completely,
which is also the case for a job name which the listener does not accept, such as one with `/` or `@`.

## Dump Content

Each line of the dump is a node of the job in the registry center, in the format of `path | value`. The value is read from the registry center directly.

If the value read through the cache of the registry center is different from the value read directly, the line is in the format of `path | value | path | cache value`.
It may indicate that the cache is not in sync with the registry center.
