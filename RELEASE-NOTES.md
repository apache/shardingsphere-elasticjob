## 3.0.6-SNAPSHOT

### API Changes

1. Kernel: `ShardingContext#getFencingToken()` returns a number which grows every time the sharding item is assigned to a job instance again, by resharding or by failover, when a job with a single sharding item and the `SINGLE_SHARDING_BALANCE` sharding strategy moves on to the next job instance, or when a job instance takes back a sharding item which the sharding has assigned to it. A downstream system can use it to reject a write which carries a smaller number than one it has already seen for the sharding item. `ShardingContext` has one more constructor argument for it, and `ShardingContexts` carries the number of each sharding item - [#1549](https://github.com/apache/shardingsphere-elasticjob/issues/1549)
1. Registry Center: Adds the abstract method `CoordinatorRegistryCenter#compareAndSet(key, expectedValue, value, ephemeral)`, which creates the key as an ephemeral one if `ephemeral` is `true`. A registry center provider which implements `CoordinatorRegistryCenter` has to implement it - [#1549](https://github.com/apache/shardingsphere-elasticjob/issues/1549)
1. Kernel: `JobFacade` has the new abstract methods `registerRunningNode`, `isItemAssignedTo`, `getFencingTokens`, `updateFailoverCompleteIfOwned`, `rearmFailoverItemIfOwned`, `getRegistryCenterConnectionVersion`, `isExecutionFenced`, `setMisfire`, `awaitRegistryCenterReconnection`, `isAwaitingRegistryCenterReconnection` and `failoverIfNoneClaimed`. An implementation of `JobFacade` outside this repository has to implement them - [#1549](https://github.com/apache/shardingsphere-elasticjob/issues/1549)
1. Kernel: `JobFacade` has the new abstract method `completeJobListeners`. An implementation of `JobFacade` outside this repository has to implement it - [#2919](https://github.com/apache/shardingsphere-elasticjob/pull/2919)
1. Registry Center: Adds `ConnectionStateChangedEventListener.State#LOST`, which a registry center reports when its session is lost or may be lost soon, while `UNAVAILABLE` only says that the connection is interrupted. A registry center provider outside this repository has to report `LOST`, or the running sharding items are not interrupted on a session loss - [#1549](https://github.com/apache/shardingsphere-elasticjob/issues/1549)
1. Registry Center: With etcd and Nacos, the `DataChangedEvent` of a deleted key carries the value which the key had, as with ZooKeeper, instead of an empty one - [#1549](https://github.com/apache/shardingsphere-elasticjob/issues/1549)
1. Registry Center: Adds the default method `CoordinatorRegistryCenter#isReportingConnectionStatesOnCurrentThread`. Unless a registry center answers `false`, ElasticJob restores a job on another thread after `RECONNECTED`, so that another loss of the connection is reported while the job is still being restored. A registry center which reports `RECONNECTED` on a thread which calls it, and whose call may only return once the job is restored, has to answer `false` on that thread - [#1549](https://github.com/apache/shardingsphere-elasticjob/issues/1549)
1. Spring: The jobs use an `ElasticJobListener` bean of the Spring container in preference to the listener of the same type registered by SPI. A listener which is both, for example a `@Component` with an SPI file, was loaded by SPI as a new instance for each job, and is now the bean, which is a singleton by default. If such a distributed listener is used by more than one job, the application fails to start unless the scope of the bean is `prototype` - [#2603](https://github.com/apache/shardingsphere-elasticjob/pull/2603)
1. Spring Boot Starter: The defaults of `monitorExecution`, `misfire` and `reconcileIntervalMinutes` of `elasticjob.jobs.<name>` are `true`, `true` and `10` like those of `JobConfiguration`, they were `false`, `false` and `0` - [#2591](https://github.com/apache/shardingsphere-elasticjob/pull/2591)
1. Registry Center: Adds the default method `CoordinatorRegistryCenter#executeInLeader(key, callback, giveUp)`, with which the job stops waiting for the leader latch while it is shut down and the registry center is unavailable - [#2914](https://github.com/apache/shardingsphere-elasticjob/pull/2914)
1. Kernel: `AbstractDistributeOnceElasticJobListener` throws an `IllegalArgumentException` for a timeout of 0 or less, which meant no time limit before, pass `Long.MAX_VALUE` instead. A listener registered through SPI which still passes such a value fails the loading of every job listener type, the built-in ones included - [#2580](https://github.com/apache/shardingsphere-elasticjob/pull/2580)
1. Spring Boot Starter: Rename `ZookeeperProperties` to `RegistryCenterProperties`, the registry center type is selected by the new `elasticjob.reg-center.type` property - [#2554](https://github.com/apache/shardingsphere-elasticjob/pull/2554)
1. Bootstrap: Adds the abstract method `JobBootstrap#remove`, which shuts a job down and removes its data from the registry center - [#2600](https://github.com/apache/shardingsphere-elasticjob/pull/2600)
1. Kernel: A job with a `label` only runs on the job instances which have the label in `elasticjob.instance.labels`, so a job which already has a `label` now runs only on the job instances carrying it - [#2388](https://github.com/apache/shardingsphere-elasticjob/issues/2388)
1. Kernel: Adds the `maxWaitMillis` option, which bounds how long the sharding and leader election wait loops block, to `JobConfiguration` and to the YAML, Spring Boot, Spring Namespace and annotation configurations - [#2546](https://github.com/apache/shardingsphere-elasticjob/pull/2546)
1. Registry Center: Removes `getRawClient` and `getRawCache` from the registry center API, `elasticjob-kernel` depends on `elasticjob-registry-center-api` instead of the ZooKeeper registry center, and a project that uses the kernel, an executor or tracing without `elasticjob-bootstrap` has to add a registry center provider itself - [#2596](https://github.com/apache/shardingsphere-elasticjob/pull/2596)
1. Bootstrap: `OneOffJobBootstrap(regCenter, elasticJob)`, which reads the job configuration from `@ElasticJobConfiguration`, throws `IllegalArgumentException` for a job with a `cron` or a `fixedRateMillis`, like the other constructors - [#2598](https://github.com/apache/shardingsphere-elasticjob/pull/2598)
1. Build: Bumps SLF4J from 1.7.36 to 2.0.20 and Logback from 1.2.13 to 1.3.16, which still runs on Java 8. An application which combines Logback 1.2 with SLF4J 2.0 logs nothing, so upgrade Logback, for example to 1.3 or above. Spring Boot 2.7 stays supported with SLF4J 1.7 and Logback 1.2, see [SLF4J and Spring Boot 2](https://github.com/apache/shardingsphere-elasticjob/blob/master/docs/content/user-manual/configuration/spring-boot-starter.en.md#slf4j-and-spring-boot-2) - [#2425](https://github.com/apache/shardingsphere-elasticjob/issues/2425)
1. Registry Center: Adds `CoordinatorRegistryCenter#compareAndSet(key, expectedValue, value)`, which replaces the value of a key only if it still holds the expected value. It is a default method which calls `compareAndSet(key, expectedValue, value, ephemeral)`, so a registry center provider which implements `CoordinatorRegistryCenter` has to implement the latter - [#2658](https://github.com/apache/shardingsphere-elasticjob/pull/2658)
1. Lifecycle: Adds `JobStatisticsAPI#getAllJobNames()` to list job names without reading job status and exposes the job label in `JobBriefInfo` - [#2715](https://github.com/apache/shardingsphere-elasticjob/issues/2715)
1. Registry Center: Adds the abstract method `CoordinatorRegistryCenter#removeIfEquals`, which removes a key only if its value equals the expected value. A registry center provider which implements `CoordinatorRegistryCenter` has to implement it - [#2643](https://github.com/apache/shardingsphere-elasticjob/issues/2643)
1. Kernel: `JobFacade#registerJobCompleted` and `JobFacade#registerShardingItemsCompleted` take the ID of the job instance which executed the sharding items, so that their running nodes are removed only if they still belong to it. An implementation of `JobFacade` outside this repository has to be changed - [#2643](https://github.com/apache/shardingsphere-elasticjob/issues/2643)
1. API: Adds `org.apache.shardingsphere.elasticjob.infra.exception.ElasticJobPreconditions`, which checks a condition and throws the exception of a lazy supplier, and the source annotation `org.apache.shardingsphere.elasticjob.infra.annotation.HighFrequencyInvocation` - [#3010](https://github.com/apache/shardingsphere-elasticjob/issues/3010)
1. Bootstrap: Adds the default method `JobBootstrap#awaitTracingEvents(maxWaitMillis)`, which waits for the traced executions of a job which has been shut down and for its tracing events, before their storage is closed - [#3006](https://github.com/apache/shardingsphere-elasticjob/pull/3006)
1. Tracing: The exit of the JVM waits at most 120 seconds for the traced executions which are still running, also the ones of jobs which have been shut down, and for the tracing events. The shutdown hook of the sharding item thread pool, which is unchanged, can still wait for sharding items which do not return - [#3006](https://github.com/apache/shardingsphere-elasticjob/pull/3006)
1. Spring: Closing an application context shuts its jobs down at once, and waits at most 120 seconds for their traced executions and their tracing events before the beans are destroyed - [#3006](https://github.com/apache/shardingsphere-elasticjob/pull/3006)

### Enhancements

1. Tracing: Supports multiple tracing configurations for one job and adds a Micrometer tracing module for Prometheus-compatible execution, duration, failure, status, trigger delay, executor pool, running execution, misfire, failover, sharding and instance metrics - [#2237](https://github.com/apache/shardingsphere-elasticjob/issues/2237)
1. Build: Pins `codecov/codecov-action` to a commit and lets Dependabot update the GitHub Actions - [#2851](https://github.com/apache/shardingsphere-elasticjob/pull/2851)
1. Kernel: Supports IPv6 addresses of job servers, `elasticjob.preferred.network.ipv6` prefers them on a dual stack host. An IPv4 link-local address is only used if there is no other address, so a host which registered with one although it has another address gets another job server IP - [#2604](https://github.com/apache/shardingsphere-elasticjob/pull/2604)
1. Kernel: Supports region IDs such as `America/New_York` and `UTC` in `timeZone`. Upgrade all instances of a job before configuring a region ID because earlier versions reject it - [#2722](https://github.com/apache/shardingsphere-elasticjob/issues/2722)
1. Build: Support building and using ElasticJob with JDK25 - [#2518](https://github.com/apache/shardingsphere-elasticjob/pull/2518)
1. Spring: The `ElasticJobListener` beans of the Spring container can be used as job listeners - [#2603](https://github.com/apache/shardingsphere-elasticjob/pull/2603)
1. Build: Bump the JDK requirement for build time from JDK 8 to JDK 17 - [#2509](https://github.com/apache/shardingsphere-elasticjob/issues/2509)
1. Kernel: Adds `shutdownAfterLastFire` to shut down a job whose CRON expression has no more fire times - [#2602](https://github.com/apache/shardingsphere-elasticjob/pull/2602)
1. Build: Supports building ElasticJob GraalVM Native Images via GraalVM CE `25.0.2` - [#2520](https://github.com/apache/shardingsphere-elasticjob/pull/2520)
1. Kernel: Adds `fixedRateMillis`, an alternative to `cron` to trigger a job at a fixed rate. Earlier versions cannot read a job configuration which sets it, so upgrade all the instances of a job before using it - [#2598](https://github.com/apache/shardingsphere-elasticjob/pull/2598)
1. Registry Center: Support etcd as a registry center - [#2221](https://github.com/apache/shardingsphere-elasticjob/issues/2221)
1. Kernel: `jobErrorHandlerType` accepts several types separated by commas - [#2594](https://github.com/apache/shardingsphere-elasticjob/pull/2594)
1. Registry Center: Supports Nacos and in-memory storage as the registry center - [#2436](https://github.com/apache/shardingsphere-elasticjob/issues/2436)
1. Kernel: Adds `executionTimeoutMillis` to interrupt the execution of a sharding item that runs too long - [#2590](https://github.com/apache/shardingsphere-elasticjob/pull/2590)
1. Kernel: Adds job dependencies. A job with `dependsOn` runs after its upstream jobs have completed a round, instead of on a `cron` or `fixedRateMillis` schedule, so it cannot set either of them. `dependencyMode` `JOB` waits for every sharding item of the upstream jobs, `ITEM` only for the sharding item with the same index. A job whose dependencies form a cycle is rejected. Earlier versions cannot read a job configuration which sets `dependsOn`, so upgrade all the instances of a job before using it - [#2570](https://github.com/apache/shardingsphere-elasticjob/issues/2570)
1. Spring: Spring Boot Starter and Spring Namespace support etcd, Nacos and in-memory registry centers - [#2548](https://github.com/apache/shardingsphere-elasticjob/pull/2548)
1. Kernel: The default job instance ID is `IP@-@PID-<random suffix>`, so that the containers of different hosts that have the same IP and process ID no longer get the same ID, and adds `elasticjob.instance.ip` and `elasticjob.instance.labels`, with the environment variables `ELASTICJOB_INSTANCE_IP` and `ELASTICJOB_INSTANCE_LABELS` - [#2585](https://github.com/apache/shardingsphere-elasticjob/pull/2585)
1. Spring: Spring Boot Starter supports Spring Boot 2.7, 3.5 and 4.0, and Spring Namespace supports Spring Framework 5.3, 6.2 and 7.0 - [#2506](https://github.com/apache/shardingsphere-elasticjob/issues/2506)
1. Doc: Fixes the outdated and broken parts of the user manual, the FAQ and the roadmap - [#2578](https://github.com/apache/shardingsphere-elasticjob/pull/2578)
1. Annotation: Complete Annotation Job support - [#1445](https://github.com/apache/shardingsphere-elasticjob/issues/1445)
1. Registry Center: `ZookeeperRegistryCenter` connects to a Zookeeper Server with DIGEST-MD5 SASL authentication enabled under GraalVM Native Image, with the JAAS configuration in code or in a JAAS file. Since Zookeeper client 3.9.4, DIGEST-MD5 needs the system property `zookeeper.fips-mode` set to `false`, on the JVM as well - [#2457](https://github.com/apache/shardingsphere-elasticjob/issues/2457)
1. Doc: Fixes the Spring Boot Starter pages about the tracing job names, the dataflow job and `overwrite` - [#2577](https://github.com/apache/shardingsphere-elasticjob/pull/2577)
1. Doc: Documents how a Spring Boot 2.7 application gets the SnakeYAML 2.0 or above that ElasticJob needs, as Spring Boot 2.7 manages SnakeYAML 1.30, see [SnakeYAML and Spring Boot 2](https://github.com/apache/shardingsphere-elasticjob/blob/master/docs/content/user-manual/configuration/spring-boot-starter.en.md#snakeyaml-and-spring-boot-2) - [#2425](https://github.com/apache/shardingsphere-elasticjob/issues/2425)
1. Build: Bumps `graalvm/setup-graalvm` to v1.6.11, as the ASF no longer allows the version which the native test workflow used - [#2849](https://github.com/apache/shardingsphere-elasticjob/pull/2849)
1. Kernel: The election and failover listeners check the path of an event before they read the registry center, which saves up to 3 reads for each event of another path - [#2790](https://github.com/apache/shardingsphere-elasticjob/issues/2790)
1. Doc: Adds FAQ entry 15 explaining the `Sharding item for job '<name>' is empty.` trace message, when it is normal, and how to distinguish it from a defect - [#2776](https://github.com/apache/shardingsphere-elasticjob/issues/2776)

### Bug Fixes

1. Registry Center: Fixes the issue that an application which depends on `elasticjob-registry-center-etcd` fails to start the etcd registry center with `NoClassDefFoundError: io/grpc/InternalGlobalInterceptors`, because it resolved `grpc-api` at the version of ElasticJob's `grpc-bom` together with `grpc-core` from jetcd. The etcd module now declares the gRPC artifacts that jetcd uses so consumers get one gRPC version without importing that BOM - [#3015](https://github.com/apache/shardingsphere-elasticjob/issues/3015)
1. Tracing: Fixes the issue that multibyte failure causes and status messages exceeding 4000 bytes cannot be stored on PostgreSQL with `SQL_ASCII` server encoding - [#2990](https://github.com/apache/shardingsphere-elasticjob/issues/2990)
1. Doc: Fixes the HTTP job property name from `http.url` to `http.uri` in the English and Chinese guides - [#2948](https://github.com/apache/shardingsphere-elasticjob/pull/2948)
1. Doc: Fixes the favicon, broken badges and dead links on the documentation website - [#2927](https://github.com/apache/shardingsphere-elasticjob/pull/2927)
1. Doc: Fixes the Spring Boot Starter YAML example for multiple error handlers by placing `jobErrorHandlerType` and `props` under the job name - [#2949](https://github.com/apache/shardingsphere-elasticjob/pull/2949)
1. Error Handler: Fixes the issue that the EMAIL error handler throws `AddressException` and sends no notification when `email.cc` or `email.bcc` contains a comma-separated list of addresses - [#2696](https://github.com/apache/shardingsphere-elasticjob/issues/2696)
1. Error Handler: Fixes the issue that an invalid webhook URL or an empty or malformed response interrupts job execution in the DingTalk and WeChat error handlers - [#2703](https://github.com/apache/shardingsphere-elasticjob/issues/2703)
1. Kernel: Fixes the issue that a job instance which goes online while the leader is sharding is not assigned sharding items until the next change, because the sharding result removes the sharding flag which the change would have set. The same holds for a job instance which goes offline, and for a change of the sharding total count or of the label. The leader now shards again at once if they changed while it sharded - [#2830](https://github.com/apache/shardingsphere-elasticjob/issues/2830)
1. Kernel: Fixes the issue that the `SINGLE_SHARDING_BALANCE` sharding strategy does not rotate the sharding item among instances which have the same IP - [#2961](https://github.com/apache/shardingsphere-elasticjob/pull/2961)
1. Lifecycle: Fixes the issue that `removeJobConfiguration` with an empty job name removes every job of the namespace - [#2882](https://github.com/apache/shardingsphere-elasticjob/pull/2882)
1. Error Handler: Fixes the issue that the EMAIL error handler blocks the job thread forever when the SMTP server does not answer, with the new properties `email.connectTimeoutMilliseconds` (default 3000) and `email.readTimeoutMilliseconds` (default 5000, raise it for a slow SMTP server), and that all EMAIL error handlers of a JVM share the SMTP settings of the first one - [#2861](https://github.com/apache/shardingsphere-elasticjob/pull/2861)
1. Kernel: Fixes the issue that an unknown `jobShardingStrategyType` is stored without an error, and that a failing sharding strategy stops the leader from running its sharding items and makes the other instances wait at every fire - [#2930](https://github.com/apache/shardingsphere-elasticjob/pull/2930)
1. Kernel: Fixes the issue that an instance keeps starting sharding items after it has lost the connection to the registry center, although another instance has taken them over. While the connection is interrupted, the items which have not started wait for it. Once the session is lost, or may be lost soon, the items which are executing are interrupted and the ones which have not started are skipped. They run again later only if they are still assigned to this instance. Job code which ignores the interruption can still overlap with the new owner, so check the fencing token downstream - [#1549](https://github.com/apache/shardingsphere-elasticjob/issues/1549)
1. Spring: Fixes the issue that the job scanner registers the job bean of a composed annotation but never its job bootstrap - [#2963](https://github.com/apache/shardingsphere-elasticjob/pull/2963)
1. Lifecycle: Fixes the issue that `ShardingOperateAPI#disable` with a non-numeric item stops a job which has failover enabled - [#2883](https://github.com/apache/shardingsphere-elasticjob/pull/2883)
1. Kernel: Fixes the issue that a job with a single sharding item and the `SINGLE_SHARDING_BALANCE` sharding strategy fails with `UnsupportedOperationException` at each fire while its sharding item is disabled - [#2680](https://github.com/apache/shardingsphere-elasticjob/issues/2680)
1. Executor: Fixes the issue that an HTTP job succeeds although the response status is not `2xx`. Only `GET` and `HEAD` requests follow redirects now - [#2862](https://github.com/apache/shardingsphere-elasticjob/pull/2862)
1. Executor: Fixes HTTP jobs failing when `http.method` is written in lowercase or mixed case - [#2701](https://github.com/apache/shardingsphere-elasticjob/issues/2701)
1. Kernel: Fixes the issue that every stored job configuration contained `maxWaitMillis`, which 3.0.5 and earlier cannot read. Upgrade all instances of a job before setting `maxWaitMillis` to a value other than the default - [#2917](https://github.com/apache/shardingsphere-elasticjob/pull/2917)
1. Executor: Fixes the issue that the HTTP job reads the whole response body into memory, so a large response causes OutOfMemoryError - [#2965](https://github.com/apache/shardingsphere-elasticjob/pull/2965)
1. Kernel: Fixes the issue that a job configuration with a missing or invalid `cron` or `timeZone` is stored before it is validated - [#2884](https://github.com/apache/shardingsphere-elasticjob/pull/2884)
1. Kernel: Fixes the issue that a graceful shutdown, such as the one when the JVM exits, never returns when the execution which it waits for takes over a sharding item by failover - [#2840](https://github.com/apache/shardingsphere-elasticjob/issues/2840)
1. Registry Center: Fixes stale reads in the memory registry center after another instance in the same namespace updates or removes a key - [#2738](https://github.com/apache/shardingsphere-elasticjob/issues/2738)
1. Registry Center: Fixes the issue that the JVM may never exit when the jobs of a Nacos registry center shut down while it renews an expired session - [#2843](https://github.com/apache/shardingsphere-elasticjob/issues/2843)
1. Kernel: Fixes the issue that a new job whose name contains `/` is stored inside the node of another job - [#2885](https://github.com/apache/shardingsphere-elasticjob/pull/2885)
1. Error Handler: Fixes the issue that the WECHAT error handler sends a text longer than the 2048 bytes which the webhook accepts - [#2966](https://github.com/apache/shardingsphere-elasticjob/pull/2966)
1. Kernel: Fixes the issue that a `timeZone` with a GMT offset which cannot be parsed, such as `GMT+8:0`, silently scheduled the job in GMT. Such a value is now rejected, so correct stored configurations which contain one before upgrading - [#2918](https://github.com/apache/shardingsphere-elasticjob/pull/2918)
1. Executor: Fixes the issue that the script job passes the quote characters of quoted arguments to the script - [#2863](https://github.com/apache/shardingsphere-elasticjob/pull/2863)
1. Executor: Sends `Content-Length: 0` for HTTP POST and PUT jobs with no request body - [#2705](https://github.com/apache/shardingsphere-elasticjob/issues/2705)
1. Executor: HTTP jobs now escape non-ASCII characters and DEL as `\uXXXX` in the `shardingContext` request header. Receivers that read the raw header see the escapes. Parse the header as JSON to recover the original values. Escaping non-ASCII characters makes the header longer and may cause it to exceed the server header size limit - [#2692](https://github.com/apache/shardingsphere-elasticjob/issues/2692)
1. Registry Center: Fixes the issue that Nacos can report `UNAVAILABLE` only after the connection is back, while the server does not answer the status query of the client - [#2844](https://github.com/apache/shardingsphere-elasticjob/issues/2844)
1. Kernel: Fixes the issue that a job, listener or thread pool size provider type which cannot be found is stored before it is checked - [#2967](https://github.com/apache/shardingsphere-elasticjob/pull/2967)
1. API: Fixes the issue that a job whose name contains `@-@` is accepted and then never runs - [#2886](https://github.com/apache/shardingsphere-elasticjob/pull/2886)
1. Kernel: Fixes the issue that, when an instance is shut down gracefully, another instance takes over the sharding items which it is still executing, so that one item runs on two instances at the same time. The items are taken over after the shut down instance is gone - [#2643](https://github.com/apache/shardingsphere-elasticjob/issues/2643)
1. Kernel: Fixes the issue that a job listener which threw an exception kept the listeners after it from being called, and that an aborted execution did not call `afterJobExecuted` - [#2919](https://github.com/apache/shardingsphere-elasticjob/pull/2919)
1. Error Handler: Fixes the issue that the DINGTALK and WECHAT error handlers send `Content-Encoding: UTF-8` - [#2864](https://github.com/apache/shardingsphere-elasticjob/pull/2864)
1. Tracing: Fixes the issue that the Micrometer gauges of a job keep the old values once the job is shut down and created again - [#2968](https://github.com/apache/shardingsphere-elasticjob/pull/2968)
1. Kernel: Fixes the issue that shutting down a job scheduler also shuts down a new scheduler of the same job which is created while the old one is shutting down - [#2639](https://github.com/apache/shardingsphere-elasticjob/issues/2639)
1. Tracing: Fixes the issue that the status events of a job with many sharding items cannot be written, the sharding items in the task ID are written as ranges - [#2579](https://github.com/apache/shardingsphere-elasticjob/pull/2579)
1. Registry Center: Fixes the issue that EtcdRegistryCenter silently ignores requests which etcd rejects, such as for a missing permission - [#2888](https://github.com/apache/shardingsphere-elasticjob/pull/2888)
1. Kernel: Fixes the issue that a job with `shardingItemParameters` which cannot be parsed never executed and logged nothing. Such a value is now rejected before it is stored - [#2920](https://github.com/apache/shardingsphere-elasticjob/pull/2920)
1. Kernel: Fixes the issue that a CRON job fails with a misleading error when the default locale of the JVM has the Japanese imperial calendar - [#2969](https://github.com/apache/shardingsphere-elasticjob/pull/2969)
1. Kernel: Fixes the issue that a job instance fails with `ip is null` on a host which does not answer ping to its own addresses - [#2865](https://github.com/apache/shardingsphere-elasticjob/pull/2865)
1. Kernel: Fixes the issue that the distributed once listener loops forever when the registration is not confirmed by the registry center - [#2543](https://github.com/apache/shardingsphere-elasticjob/issues/2543)
1. Registry Center: Fixes the issue that EtcdRegistryCenter creates the same sequential key in different instances or after a restart and overwrites data - [#2889](https://github.com/apache/shardingsphere-elasticjob/pull/2889)
1. Kernel: Fixes the issue that the `running` nodes of sharding items which are still executing are removed when the registry center reconnects, and that they depend on the registry center when the job is shut down. They are kept until the sharding items return, and then removed. Sharding items which have not started when the job stops waiting for them never run, and a job without failover no longer keeps their `running` nodes, which would make the other instances skip them for good - [#2642](https://github.com/apache/shardingsphere-elasticjob/pull/2642)
1. Registry Center: Fixes the issue that closing a MemoryRegistryCenter removes ephemeral nodes which another instance has written again - [#2970](https://github.com/apache/shardingsphere-elasticjob/pull/2970)
1. Error Handler: Fixes the issue that the email error handler replaces the non-ASCII characters of the subject with question marks on a JVM whose default charset cannot represent them - [#2908](https://github.com/apache/shardingsphere-elasticjob/pull/2908)
1. Registry Center: Fixes the issue that the etcd registry center returns a revision as its time, so that `maxTimeDiffSeconds` always fails - [#2866](https://github.com/apache/shardingsphere-elasticjob/pull/2866)
1. Registry Center: Fixes the issue that the requests of EtcdRegistryCenter block for as long as etcd cannot be reached - [#2890](https://github.com/apache/shardingsphere-elasticjob/pull/2890)
1. Registry Center: Fixes the issue that EtcdRegistryCenter ignores the namespace, so that registry centers of different namespaces share all keys - [#2971](https://github.com/apache/shardingsphere-elasticjob/pull/2971)
1. Kernel: Fixes the issue that the distributed once listener waits without a bound, or misses the notification and waits for the whole timeout - [#2580](https://github.com/apache/shardingsphere-elasticjob/pull/2580)
1. Kernel: Fixes the issue that the distributed once listener times out although the once method ran, when a registration is cleared before it is read back - [#2624](https://github.com/apache/shardingsphere-elasticjob/pull/2624)
1. Error Handler: Fixes the issue that the email error handler sends the stack trace as unescaped HTML, which loses line breaks and characters such as `<init>` - [#2909](https://github.com/apache/shardingsphere-elasticjob/pull/2909)
1. Registry Center: Fixes the issue that EtcdRegistryCenter#executeInLeader never returns if the registry center is closed while it waits - [#2891](https://github.com/apache/shardingsphere-elasticjob/pull/2891)
1. Registry Center: Fixes the issue that EtcdRegistryCenter ignores `ssl` and connects to etcd in clear text - [#2972](https://github.com/apache/shardingsphere-elasticjob/pull/2972)
1. Registry Center: Fixes the issue that the ZooKeeper registry center fails to initialize against a healthy server when `maxRetries` is `0` - [#2867](https://github.com/apache/shardingsphere-elasticjob/pull/2867)
1. Kernel: Fixes the issue that the trigger flag is removed before the job is triggered - [#2543](https://github.com/apache/shardingsphere-elasticjob/issues/2543)
1. Registry Center: Fixes the issue that the data listeners of EtcdRegistryCenter get no events any more after etcd ends their watch, for example after a compaction - [#2892](https://github.com/apache/shardingsphere-elasticjob/pull/2892)
1. Error Handler: Fixes the issue that the email error handler does not check that the certificate of the SMTP server is issued for `email.host` - [#2910](https://github.com/apache/shardingsphere-elasticjob/pull/2910)
1. Registry Center: Fixes the issue that NacosRegistryCenter returns the local time as the registry center time, so that `maxTimeDiffSeconds` never fails - [#2973](https://github.com/apache/shardingsphere-elasticjob/pull/2973)
1. Kernel: Fixes the issue that the job instances of `127.0.0.10` are taken for the ones of `127.0.0.1`, the online job instances are matched by the exact server IP - [#2582](https://github.com/apache/shardingsphere-elasticjob/pull/2582)
1. Registry Center: Fixes the issue that the etcd and Nacos registry center creators drop the credentials if the password contains a colon - [#2868](https://github.com/apache/shardingsphere-elasticjob/pull/2868)
1. Doc: Fixes the Chinese Spring namespace error handler example, the English GPG verify command and the job class name in the Spring Boot Starter examples - [#2980](https://github.com/apache/shardingsphere-elasticjob/pull/2980)
1. Failover: Fixes the issue that the running sharding items of a crashed instance are not failed over when a failovering node names that instance - [#2893](https://github.com/apache/shardingsphere-elasticjob/pull/2893)
1. Kernel: Fixes the issues that a job keeps running or throws an exception after it is shut down or its configuration is removed - [#2549](https://github.com/apache/shardingsphere-elasticjob/issues/2549)
1. Executor: Fixes the issue that a SCRIPT job does not finish while a process started by the script keeps its standard output or standard error open - [#2911](https://github.com/apache/shardingsphere-elasticjob/pull/2911)
1. RESTful: Fixes the issue that a path variable name with `_` or `-` fails each request, and that characters such as `.` in a path pattern are treated as a regular expression - [#2962](https://github.com/apache/shardingsphere-elasticjob/pull/2962)
1. Doc: Fixes the format of the job instance ID in the descriptions of `task_id` and `staticSharding` - [#2981](https://github.com/apache/shardingsphere-elasticjob/pull/2981)
1. Doc: Documents that the `THROW` error handler strategy only interrupts the job for a failed or timed out sharding item if the job instance runs a single sharding item - [#2677](https://github.com/apache/shardingsphere-elasticjob/issues/2677)
1. Spring Boot Starter: Fixes the issue that RDB tracing only finds a DataSource bean named dataSource, and reports a misleading error otherwise - [#2929](https://github.com/apache/shardingsphere-elasticjob/pull/2929)
1. Spring Boot Starter: Fixes the issue that RDB tracing fails with a `NullPointerException` when `elasticjob.tracing.data-source.driver-class-name` is not set, so `driver-class-name` is now optional - [#2931](https://github.com/apache/shardingsphere-elasticjob/issues/2931) - [#2933](https://github.com/apache/shardingsphere-elasticjob/pull/2933)
1. Kernel: Fixes the issue that the instance that owns a sharding item is read from a stale cache of the registry center - [#2583](https://github.com/apache/shardingsphere-elasticjob/pull/2583)
1. Failover: Fixes the issue that a sharding item claimed for failover and not started stays claimed by the instance whose job is shut down - [#2894](https://github.com/apache/shardingsphere-elasticjob/pull/2894)
1. Doc: Corrects when enabling or disabling tracing of a job which is already in the registry center needs `overwrite` - [#2982](https://github.com/apache/shardingsphere-elasticjob/pull/2982)
1. RESTful: Fixes the issue that every unknown `Content-Type` stays in memory, and that `Content-Type` is matched case-sensitively for request bodies - [#2964](https://github.com/apache/shardingsphere-elasticjob/pull/2964)
1. Executor: Fixes the issue that a SCRIPT job passes the non-ASCII characters of the job name, job parameter and sharding parameter as `?` if the JVM cannot encode them, for example under a POSIX locale. In this case only, and not on Windows, the script now gets every non-ASCII character of the sharding context as a `\uXXXX` escape, so parse the argument as JSON. The escapes make the argument longer, and a long one may exceed the limit of the operating system, so that the script fails to start - [#2987](https://github.com/apache/shardingsphere-elasticjob/pull/2987)
1. Registry Center: Fixes the issue that the Nacos registry center reports a namespace which Nacos rejects as `Cannot connect` - [#2869](https://github.com/apache/shardingsphere-elasticjob/pull/2869)
1. Kernel: Fixes the issue that the sharding and leader election wait loops block indefinitely when the registry center never clears the awaited state - [#2546](https://github.com/apache/shardingsphere-elasticjob/pull/2546)
1. Spring Boot Starter: Fixes the issue that RDB tracing adds a second DataSource bean, so that the JdbcTemplate and transaction manager auto configurations of Spring Boot back off - [#2921](https://github.com/apache/shardingsphere-elasticjob/pull/2921)
1. Doc: Documents the Spring Boot Starter properties `elasticjob.enabled` and `elasticjob.tracing.data-source.*` - [#2983](https://github.com/apache/shardingsphere-elasticjob/pull/2983)
1. Registry Center: Fixes the issue that a job shut down while ZooKeeper is unreachable stays registered as long as the session of the registry center - [#2895](https://github.com/apache/shardingsphere-elasticjob/pull/2895)
1. Kernel: Fixes the issue that a job instance which is elected leader while it waits for the sharding skips the sharding and runs without sharding items, so a one-off job is not executed at all and a scheduled job loses one round - [#2792](https://github.com/apache/shardingsphere-elasticjob/issues/2792)
1. Lifecycle: Fixes the issue that the concurrent first use of `RegistryCenterFactory` fails - [#2870](https://github.com/apache/shardingsphere-elasticjob/pull/2870)
1. Kernel: Fixes the issue that the leader node can remain after a job is shut down, so that no other instance becomes leader - [#2896](https://github.com/apache/shardingsphere-elasticjob/pull/2896)
1. Kernel: Fixes the issue that a job which is shut down leaves the thread group of its Quartz scheduler behind on JDK 8 to 18, so that jobs which are created and shut down repeatedly leak memory - [#2822](https://github.com/apache/shardingsphere-elasticjob/issues/2822)
1. Tracing: Fixes the issue that the tracing events of a job which is still running when the JVM shuts down are dropped, including when the data source is closed by the Spring context - [#3006](https://github.com/apache/shardingsphere-elasticjob/pull/3006)
1. Kernel: Fixes the issue that the executions of failover items are recorded as normal executions in the task ID and the tracing - [#2584](https://github.com/apache/shardingsphere-elasticjob/pull/2584)
1. Kernel: Fixes the issue that a job whose sharding item leaves its thread interrupted keeps its `running` node and is never executed again - [#2590](https://github.com/apache/shardingsphere-elasticjob/pull/2590)
1. Kernel: Fixes the issue that a running node left behind under the ID of the local instance keeps its sharding item from being executed - [#2897](https://github.com/apache/shardingsphere-elasticjob/pull/2897)
1. Kernel: Fixes the issue that `SnapshotService` stops serving after a dump request fails - [#2871](https://github.com/apache/shardingsphere-elasticjob/pull/2871)
1. Tracing: Fixes the issue that RDB tracing on SQL Server stores characters which the code page of the collation does not have as `?` - [#3007](https://github.com/apache/shardingsphere-elasticjob/pull/3007)
1. Kernel: Fixes the issue that `SnapshotService` retries without a pause and logs every failure while no connection can be accepted - [#2763](https://github.com/apache/shardingsphere-elasticjob/issues/2763)
1. Spring Boot Starter: Fixes the issue that closing the context creates lazy job bootstraps, and that one bean which cannot be created keeps all jobs from being shut down - [#2922](https://github.com/apache/shardingsphere-elasticjob/pull/2922)
1. Registry Center: Fixes the issue that the etcd registry center returns incorrect child keys under a nested path - [#2538](https://github.com/apache/shardingsphere-elasticjob/issues/2538)
1. Kernel: Fixes the issue that a job paused by `ScheduleJobBootstrap#pause()` is resumed when the registry center reconnects - [#2899](https://github.com/apache/shardingsphere-elasticjob/pull/2899)
1. Kernel: Fixes the issue that the distributed once listener never calls its once methods, and failover never happens, on the etcd, Nacos and in-memory registry centers - [#2622](https://github.com/apache/shardingsphere-elasticjob/pull/2622)
1. RESTful: Fixes the issue that the buffers of requests which are answered with an error are not released - [#2872](https://github.com/apache/shardingsphere-elasticjob/pull/2872)
1. Tracing: Fixes the issue that RDB tracing creates no tables in its own schema if another schema of the database already has them - [#2923](https://github.com/apache/shardingsphere-elasticjob/pull/2923)
1. Tracing: Fixes the issue that RDB tracing on SQL Server with a SQL collation, such as the default `SQL_Latin1_General_CP1_CI_AS`, reads the whole `JOB_EXECUTION_LOG` to complete every execution - [#2988](https://github.com/apache/shardingsphere-elasticjob/pull/2988)
1. Kernel: Fixes the issue that a CRON change made between the `ScheduleJobBootstrap` constructor and `schedule()` is ignored - [#2900](https://github.com/apache/shardingsphere-elasticjob/pull/2900)
1. Kernel: Fixes the issue that a job instance shuts itself down when its instance node is removed by an expired session, the removal is confirmed before the job is shut down - [#2587](https://github.com/apache/shardingsphere-elasticjob/pull/2587)
1. Registry Center: Fixes the issue that the etcd registry center does not report the root path as existed - [#2538](https://github.com/apache/shardingsphere-elasticjob/issues/2538)
1. Kernel: Fixes the issue that a paused job ignores `JobOperateAPI#shutdown` and `removeJobConfiguration` - [#2901](https://github.com/apache/shardingsphere-elasticjob/pull/2901)
1. Tracing: Fixes the issue that RDB tracing stays off for a job instance which creates the tables at the same time as another instance - [#2924](https://github.com/apache/shardingsphere-elasticjob/pull/2924)
1. Tracing: Fixes the issue that the RDB tracing stores nothing when the data source has auto-commit turned off - [#2873](https://github.com/apache/shardingsphere-elasticjob/pull/2873)
1. Doc: Adds the missing job instance to the Java tracing example for `ScheduleJobBootstrap` - [#2709](https://github.com/apache/shardingsphere-elasticjob/issues/2709)
1. Doc: Aligns the archive name, port, login and Casdoor descriptions of the console with its 3.0.2 release - [#2806](https://github.com/apache/shardingsphere-elasticjob/issues/2806)
1. Doc: Fixes registry center initialization in the Java HTTP job and dump examples and calls `SnapshotService.listen()` separately - [#2708](https://github.com/apache/shardingsphere-elasticjob/issues/2708)
1. Tracing: Fixes the issue that the RDB tracing fails to find its existing tables and index on subsequent starts on databases that fold unquoted identifiers to lower case, such as PostgreSQL, when the default JVM locale is Turkish or Azerbaijani - [#2810](https://github.com/apache/shardingsphere-elasticjob/issues/2810)
1. Kernel: Fixes the issue that kernel messages and the snapshot service thread name format numbers with localized digits on JDK 9+ when the default JVM locale uses non-ASCII digits such as Arabic, Persian or Bengali - [#2812](https://github.com/apache/shardingsphere-elasticjob/issues/2812)
1. Registry Center: Fixes the issue that `persistSequential` and `persistEphemeralSequential` of the memory, etcd and Nacos registry centers format the 10-digit suffix with localized digits when the default JVM locale uses non-ASCII digits - [#2799](https://github.com/apache/shardingsphere-elasticjob/issues/2799)
1. Tracing: Fixes the issue that the start and the completion event of a job execution are written in the wrong order - [#2588](https://github.com/apache/shardingsphere-elasticjob/pull/2588)
1. Kernel: Fixes the issue that a job without a schedule loses a trigger which arrives right after its previous execution ended - [#2902](https://github.com/apache/shardingsphere-elasticjob/pull/2902)
1. Kernel: Fixes the issue that a job whose configuration was stored without its root node never runs on the memory, etcd and Nacos registry centers - [#2912](https://github.com/apache/shardingsphere-elasticjob/pull/2912)
1. Registry Center: Fixes the issue that the etcd registry center does not revoke the lease created by leader execution - [#2538](https://github.com/apache/shardingsphere-elasticjob/issues/2538)
1. Registry Center: Fixes the issue that EtcdRegistryCenter throws RegException for some requests which fail because the connection to etcd is lost - [#2905](https://github.com/apache/shardingsphere-elasticjob/pull/2905)
1. Kernel: Fixes the issue that the `ROUND_ROBIN` and `SINGLE_SHARDING_BALANCE` sharding strategies fail for job names with some hash codes - [#2874](https://github.com/apache/shardingsphere-elasticjob/pull/2874)
1. Kernel: Fixes the issue that a burst of manual triggers makes the scheduler thread loop on misfires - [#2589](https://github.com/apache/shardingsphere-elasticjob/pull/2589)
1. Registry Center: Fixes the issue that `ZookeeperRegistryCenter#executeInLeader` never returns once the registry center is closed - [#2913](https://github.com/apache/shardingsphere-elasticjob/pull/2913)
1. Kernel: Fixes the issue that a job without a configured thread pool size provider creates a new thread pool on every execution, each with a JVM shutdown hook which is never released - [#2633](https://github.com/apache/shardingsphere-elasticjob/pull/2633)
1. Kernel: Fixes the issue that the reconcile task stops for good after one failed read of the registry center - [#2875](https://github.com/apache/shardingsphere-elasticjob/pull/2875)
1. Registry Center: Fixes the issue that a closed `ZookeeperRegistryCenter` throws an exception instead of returning the not found value on read - [#2543](https://github.com/apache/shardingsphere-elasticjob/issues/2543)
1. Kernel: Fixes the issue that a job server whose server node is missing is written as disabled when the connection to the registry center is re-established - [#2592](https://github.com/apache/shardingsphere-elasticjob/pull/2592)
1. Kernel: Fixes the issue that a graceful shutdown never completes when ZooKeeper or etcd is lost while a job thread waits for the leader election or the failover - [#2914](https://github.com/apache/shardingsphere-elasticjob/pull/2914)
1. Kernel: Fixes the issue that the JVM shutdown hooks of the job executor thread pools are not removed after the jobs are shut down - [#2876](https://github.com/apache/shardingsphere-elasticjob/pull/2876)
1. Registry Center: Fixes the issue that `ZookeeperRegistryCenter` throws a null pointer exception when watching a path without cache - [#2543](https://github.com/apache/shardingsphere-elasticjob/issues/2543)
1. Registry Center: Fixes the issue that `EtcdRegistryCenter#remove` also removes the keys with the same prefix, such as `/job2` for `/job` - [#2593](https://github.com/apache/shardingsphere-elasticjob/pull/2593)
1. Spring: Fixes the issue that a job wrapped by a JDK dynamic proxy fails on JDK 17+ - [#2877](https://github.com/apache/shardingsphere-elasticjob/pull/2877)
1. Registry Center: Fixes the deadlock between resuming a job and renewing an expired Nacos session - [#2915](https://github.com/apache/shardingsphere-elasticjob/pull/2915)
1. Registry Center: Fixes the issue that `EtcdRegistryCenter` reports every write as an added node, so that a job on etcd does not apply a changed CRON expression, and does not clean up the failover and running information when `failover` or `monitorExecution` is turned off - [#2636](https://github.com/apache/shardingsphere-elasticjob/pull/2636)
1. Registry Center: Fixes registry center closed-client reads and nested interrupts - [#2551](https://github.com/apache/shardingsphere-elasticjob/pull/2551)
1. Spring Boot Starter: Fixes the issue that an application with several registry centers and no `elasticjob.jobs` fails to start - [#2878](https://github.com/apache/shardingsphere-elasticjob/pull/2878)
1. Spring: Fixes the issue that the jobs defined by `@ElasticJobConfiguration` do not get the global tracing configuration, and adds `JobConfigurationCustomizer` - [#2595](https://github.com/apache/shardingsphere-elasticjob/pull/2595)
1. Kernel: Fixes the issue that the `ReconcileService` of a job keeps running when the job is shut down while the service is starting - [#2916](https://github.com/apache/shardingsphere-elasticjob/pull/2916)
1. Registry Center: Fixes closed-client reads and listener removal on `NacosRegistryCenter` close - [#2553](https://github.com/apache/shardingsphere-elasticjob/pull/2553)
1. Spring: Fixes the issue that the job scanner silently skips job classes which its own class loader cannot load - [#2879](https://github.com/apache/shardingsphere-elasticjob/pull/2879)
1. Registry Center: Fixes the issue that the Nacos registry center skips sharding items and lists no children once more than 20 paths have been listed, the nodes of a job are stored in one config now - [#2626](https://github.com/apache/shardingsphere-elasticjob/pull/2626)
1. Registry Center: Fixes the issue that the Nacos registry center keeps the ephemeral nodes of instances which are gone, so that their sharding items are never taken over - [#2630](https://github.com/apache/shardingsphere-elasticjob/pull/2630)
1. Lifecycle: `JobOperateAPI#disable` and `#enable` reject a job which does not exist instead of creating its nodes - [#2880](https://github.com/apache/shardingsphere-elasticjob/pull/2880)
1. Doc: Documents `JobOperateAPI#disable` and `#enable` on the Operation API pages, covering `servers/<ip>` state storage, `null` parameter forms, running executions and resharding, and `JobConfiguration#disabled` on startup, restart and reconnect - [#2777](https://github.com/apache/shardingsphere-elasticjob/issues/2777)
1. Doc: Corrects the instance order for even and odd job name hash codes in the English `ODEVITY` guide and Javadoc - [#2667](https://github.com/apache/shardingsphere-elasticjob/issues/2667)
1. Registry Center: Fixes the issue that the Nacos registry center can list a job without nodes, or leave the nodes of a job unlisted, when a write and a removal run concurrently, and lists a removed job again after a failed comparison or existence check - [#2854](https://github.com/apache/shardingsphere-elasticjob/issues/2854)
1. Spring: Shuts down the jobs defined by the Spring namespace and the scanner, and the one-off jobs of the Spring Boot Starter, when the application context closes - [#2597](https://github.com/apache/shardingsphere-elasticjob/pull/2597)
1. Registry Center: Skips revoking already expired leases when closing `EtcdRegistryCenter` - [#2560](https://github.com/apache/shardingsphere-elasticjob/pull/2560)
1. Kernel: Fixes the issue that, when a job with failover is shut down, whether the running nodes of its queued sharding items are kept depends on the registry center: ZooKeeper kept them, and the other registry centers could remove them. Every registry center keeps them now, so that another instance can take the items over by failover - [#2657](https://github.com/apache/shardingsphere-elasticjob/pull/2657)
1. Tracing: Fixes the issue that the RDB tracing does not work on Oracle and DB2, and `original_task_id` holds the task ID instead of an empty string, so widen it as well in a table whose `task_id` has been widened. Long messages and failure causes are truncated by their UTF-8 bytes on Oracle, DB2, SQL Server and GaussDB, where the columns count bytes - [#2599](https://github.com/apache/shardingsphere-elasticjob/pull/2599)
1. Tracing: Fixes the issue that RDB tracing on PostgreSQL drops the events of a failure whose message has a NUL character, which is stored as `?` now - [#2802](https://github.com/apache/shardingsphere-elasticjob/issues/2802)
1. Doc: Fixes the Spring Boot Starter tracing pages to list the Micrometer tags of `elasticjob.job.executor.rejected` and `elasticjob.job.unexecuted` and the states counted by `elasticjob.job.unexecuted` - [#2769](https://github.com/apache/shardingsphere-elasticjob/issues/2769)
1. Doc: Fixes the data source reference in the Spring namespace example for RDB tracing - [#2689](https://github.com/apache/shardingsphere-elasticjob/issues/2689)
1. Doc: Aligns the Spring namespace reference for `<elasticjob:job>` and `<elasticjob:rdb-tracing>` with `elasticjob.xsd` - [#2684](https://github.com/apache/shardingsphere-elasticjob/issues/2684)
1. Spring: Shuts down scheduled job bootstraps gracefully when the Spring application context closes - [#2548](https://github.com/apache/shardingsphere-elasticjob/pull/2548)
1. Spring: Fixes the issue that the job listener types separated by a comma and a space, such as `job-listener-types="A, B"`, are not matched - [#2603](https://github.com/apache/shardingsphere-elasticjob/pull/2603)
1. Registry Center: Fixes the issue that the ephemeral nodes of the etcd registry center expire after 30 seconds, they live as long as the session now, whose timeout is the new option `sessionTimeoutMilliseconds` - [#2601](https://github.com/apache/shardingsphere-elasticjob/pull/2601)
1. Registry Center: Fixes the issue that a restarted job instance is not registered in the ZooKeeper registry center, so that the job stays offline, when the session of its previous instance expires, or another client writes the same node, while it registers - [#1913](https://github.com/apache/shardingsphere-elasticjob/issues/1913)
1. Kernel: Fixes the issue that the trigger, reschedule, sharding, dependency, shutdown, failover and connection state listeners of a job throw a `NullPointerException` when the job is shut down while they handle an event, for example the trigger of a one-off job which is shut down right after it - [#2834](https://github.com/apache/shardingsphere-elasticjob/issues/2834)
1. Kernel: Fixes the issue that a change of the configuration of a job which is shut down registers it as a downstream job again - [#2835](https://github.com/apache/shardingsphere-elasticjob/issues/2835)
1. Spring: Fixes the issue that `@ElasticJobScan` skips bootstrap registration when the job bean is already registered by component scanning - [#2559](https://github.com/apache/shardingsphere-elasticjob/pull/2559)
1. Kernel: Fixes the issue that the completed round of a sharding item which returns after its job was shut down is not counted, so the jobs which depend on it may miss the round - [#2831](https://github.com/apache/shardingsphere-elasticjob/issues/2831)
1. Kernel: Fixes the issue that the nodes of a job are removed from etcd when one of its sharding items returns after the job was shut down - [#2833](https://github.com/apache/shardingsphere-elasticjob/issues/2833)
1. Build: Fixes the issue that an HTTP job sends an empty sharding context under GraalVM Native Image when the script executor is not on the classpath, as the reachability metadata registered the fields of `ShardingContext` for the script executor only - [#2837](https://github.com/apache/shardingsphere-elasticjob/issues/2837)
1. Doc: Removes DINGTALK and WECHAT from the unavailable error handlers on the GraalVM Native Image pages, as both work - [#2814](https://github.com/apache/shardingsphere-elasticjob/issues/2814)
1. RESTful: Fixes the issue that an absent header or an empty query parameter fails the request with 500 even if the parameter is not required. An empty value is now an empty string for a `String` parameter and `null` for other object types; a primitive parameter still rejects it - [#2755](https://github.com/apache/shardingsphere-elasticjob/issues/2755)
1. RESTful: Preserve the full query string when adding a trailing slash and avoid a 404 for requests ending in `?` - [#2756](https://github.com/apache/shardingsphere-elasticjob/issues/2756)
1. RESTful: Fixes the issue that the event loop threads keep running if the port cannot be bound, and that `shutdown` fails if the service was not started - [#2761](https://github.com/apache/shardingsphere-elasticjob/issues/2761)
1. Kernel: The dump command now uses UTF-8 for the request and the output instead of the JVM default charset. Upgrade the dump client and all job instances together if job names or dump output contain non-ASCII characters - [#2748](https://github.com/apache/shardingsphere-elasticjob/issues/2748)
1. Kernel: Fixes the issue that a tracing configuration stored in the registry center by 3.0.4 and earlier cannot be read because `YamlTracingConfiguration` moved to a new package in 3.0.5. Newly stored configurations continue to use the 3.0.5 class name - [#2816](https://github.com/apache/shardingsphere-elasticjob/issues/2816)
1. Kernel: Fixes the issue that a job configuration stored in the registry center by 3.0.4 and earlier with `jobExecutorServiceHandlerType` cannot be read after it was renamed to `jobExecutorThreadPoolSizeProviderType` in 3.0.5. Newly stored configurations continue to use `jobExecutorThreadPoolSizeProviderType` - [#3000](https://github.com/apache/shardingsphere-elasticjob/issues/3000)

## 3.0.5

### CVE

1. Fix CVE-2025-25193, CVE-2024-47535 [#2498](https://github.com/apache/shardingsphere-elasticjob/pull/2498)
1. Fix CVE-2024-22259 [#2500](https://github.com/apache/shardingsphere-elasticjob/pull/2500)

### API Changes

1. Kernel: Refactor of the way Lambda job classes are identified - [#2370](https://github.com/apache/shardingsphere-elasticjob/issues/2370)

### New Features

1. Bootstrap: Provides built-in GraalVM Reachability Metadata and nativeTest on Elasticjob Bootstrap - [#2268](https://github.com/apache/shardingsphere-elasticjob/pull/2268)
1. Lifecycle: Support dynamic configuration of jobs through the Operation API in GraalVM Native Image - [#2426](https://github.com/apache/shardingsphere-elasticjob/pull/2426)
1. Registry Center: Allows to skip Ensemble Tracker for ZookeeperConfiguration to allow connecting to HA enabled Zookeeper clusters in Kubernetes - [#2072](https://github.com/apache/shardingsphere-elasticjob/issues/2072)

### Enhancements

1. Build: Support for building with OpenJDK 22 - [#2407](https://github.com/apache/shardingsphere-elasticjob/issues/2407)
1. Spring Boot Starter: Block `elasticjob-spring-boot-starter` from passing `spring-boot-starter` test scope dependencies - [#2418](https://github.com/apache/shardingsphere-elasticjob/issues/2418)
1. Doc: Adds documentation for connecting to Zookeeper Server with SASL enabled - [#2442](https://github.com/apache/shardingsphere-elasticjob/pull/2442)
1. Dependencies: Bump Quartz to 2.4.0 - [#2439](https://github.com/apache/shardingsphere-elasticjob/issues/2439)
1. Build: Support building and using ElasticJob with JDK23 - [#2453](https://github.com/apache/shardingsphere-elasticjob/issues/2453)
1. Build: Support building and using ElasticJob with JDK24 - [#2481](https://github.com/apache/shardingsphere-elasticjob/pull/2481)
1. Tracing: Support GaussDB as an RDB tracing storage database - [#2472](https://github.com/apache/shardingsphere-elasticjob/pull/2472)
1. Kernel: Add the `SINGLE_SHARDING_BALANCE` job sharding strategy - [#2462](https://github.com/apache/shardingsphere-elasticjob/pull/2462)
1. Spring Boot Starter: Improve tracing properties configuration - [#2438](https://github.com/apache/shardingsphere-elasticjob/pull/2438)
1. Kernel: Support graceful exit when business-code capture is interrupted during shutdown - [#2475](https://github.com/apache/shardingsphere-elasticjob/pull/2475)

### Bug Fixes

1. Build: Removes non-existent `elasticjob-tracing-api` and `elasticjob-error-handler-spi` module - [#2412](https://github.com/apache/shardingsphere-elasticjob/pull/2412)
1. Spring Boot Starter: Fixes the issue that OneOffJobBootstrap cannot be used under ElasticJob Spring Boot Starter - [#2014](https://github.com/apache/shardingsphere-elasticjob/issues/2014)
1. Spring: Fixes potential conflict in AOP proxy job class identification in Spring Framework - [#2012](https://github.com/apache/shardingsphere-elasticjob/issues/2012)
1. Kernel: Fixes failover behavior that could leave a job unexecuted - [#2432](https://github.com/apache/shardingsphere-elasticjob/pull/2432)
1. Kernel: Fixes removal of offline job servers - [#2445](https://github.com/apache/shardingsphere-elasticjob/pull/2445)
1. Spring Boot Starter: Closes the Zookeeper registry center bean on destruction - [#2441](https://github.com/apache/shardingsphere-elasticjob/pull/2441)
1. Spring Boot Starter: Fixes tracing compatibility with Spring Boot 3.2.x - [#2405](https://github.com/apache/shardingsphere-elasticjob/pull/2405)

### Change Logs

1. [MILESTONE](https://github.com/apache/shardingsphere-elasticjob/milestone/7)

## 3.0.4

### Dependencies Upgrade
1. Update dependencies to fix CVE

### Enhancements
1. Support for building with OpenJDK 21
2. Accelerate the startup speed of ElasticJob
3. Migrate from Junit Vintage to Junit Jupiter

### Change Logs

1. [MILESTONE 3.0.4](https://github.com/apache/shardingsphere-elasticjob/milestone/9)


## 3.0.3

### Bug Fixes

1. Job class conflict error caused by empty String
1. Possible NPE in LegacyCrashedRunningItemListener
1. Possible NPE in InstanceService.getAvailableJobInstances
1. Job listeners configured in local configuration were used even if overwrite=false

### Enhancements

1. Add new job dump method in JobOperateAPI
1. Avoid once listener invoke multi times

### Change Logs

1. [MILESTONE 3.0.3](https://github.com/apache/shardingsphere-elasticjob/milestone/8)


## 3.0.2

### Bug Fixes

1. Fix itemErrorMessages not cleared after job finished.
1. Fix Curator notify thread may be blocked and avoid probably endless loop in ServerService.
1. NPE occur when job instance could not be unmarshalled.
1. Fix failover too sensitive.

### Enhancements

1. Script Job exception's stack was ignored.
1. Support using different event trace data source when using Spring Boot.
1. Supports building project by Java 19.

### Change Logs

1. [MILESTONE 3.0.2](https://github.com/apache/shardingsphere-elasticjob/milestone/5)


## 3.0.1

### Enhancements

1. Avoids creating too many threads for JobTracingEventBus
1. Job listeners can be ordered
1. Supports setting timezone for job
1. Some enhancements in Spring Boot Starter
1. Supports configuring preferred ip by regex

### Bug Fixes

1. Lifecycle module: JobOperateAPIImpl#trigger does not work
1. Job conflict may occur when using Spring Boot Starter

### Change Logs

1. [MILESTONE 3.0.1](https://github.com/apache/shardingsphere-elasticjob/milestone/6)


## 3.0.0

### Enhancements

1. Support configuring Mail SMTP SSL trust in elasticjob-error-handler-email

### Bug Fixes

1. The failover may not work in distributed deployment
2. ReconcileService is still running after the job shutdown

### Dependencies

1. Make the spring-boot-starter-jdbc optional in ElasticJob Spring Boot Starter

### Change Logs

1. [MILESTONE 3.0.0](https://github.com/apache/shardingsphere-elasticjob/milestone/4)

## 3.0.0-RC1

### API Changes

1. Simplify usage of injecting OneOffJob when using Spring Boot Starter
1. Refactor job tracing configuration to support persistence

### New Features

1. Support reloading JobErrorHandler and ExecutorService when configuration changed
1. Add authentication support in Cloud Scheduler

### Bug Fixes

1. Fix TracingConfiguration doesn't work when the property overwrite is false
1. Fix SnapshotService may be unavailable in specific situation
1. Fix some minor problems in Restful module

### Build & Dependencies

1. Upgrade commons-dbcp to commons-dbcp2 in Cloud Scheduler

###  Change Logs

1. [MILESTONE 3.0.0-RC1](https://github.com/apache/shardingsphere-elasticjob/milestone/3)

## 3.0.0-beta

### API Changes

1. Refactor job listener configuration
1. Refactor job error handler configuration
1. Refactor job tracing configuration

### New Features

1. Support HTTP job
1. Remove spring boot dependencies from job kernel module
1. Support email notification when job execute error
1. Support wechat notification when job execute error
1. Support dingtalk notification when job execute error

### Bug Fixes

1. Fix bug of one-off job cannot work with sharding
1. Fix bug of table and index name case-insensitive for event trace using database
1. Fix bug of dead lock when resharding flag set incorrectly

###  Change Logs

1. [MILESTONE](https://github.com/apache/shardingsphere-elasticjob/milestone/2)

## 3.0.0-alpha

### Build & Dependencies

1. Upgrade the minimum supported version of JDK to Java8
1. Update Zookeeper to version 3.6.x and curator to version 5.1.0
1. Update Google Guava to version 29.0-jre

### API Changes

1. Change maven groupId to org.apache.shardingsphere.elasticjob
1. Change package name to org.apache.shardingsphere.elasticjob
1. Change spring namespace name to http://shardingsphere.apache.org/schema/elasticjob
1. New job API, use SPI to customize job type
1. Use SPI to introduce configuration strategies
1. Split console and UI from job core modules

### New Features

1. Add One-off job executor
1. Add Spring Boot Starter for ElasticJob-Lite
1. Add more databases support for event trace persist
1. User indicate IP address via system environment supported

### Bug Fixes

1. Fix bug for executor thread ContextClassLoader is empty with ElasticJob-Cloud
1. Fix bug for enable job from web console have no effect
1. Shutdown job when application exit
1. Fix NPE when failover out-of-order in Curator asynchronized persist
1. Get correct job class name when using CGLIB proxy

###  Change Logs

1. [MILESTONE](https://github.com/apache/shardingsphere-elasticjob/milestone/1)

## 2.1.5

### New Features

1. [ISSUE #373](https://github.com/elasticjob/elastic-job/issues/373) Cloud can distinguish processing TASK_UNREACHABLE,TASK_UNKNOWN,TASK_DROPPED,TASK_GONE,etc

### Bug Fixes

1. [ISSUE #367](https://github.com/elasticjob/elastic-job/issues/367) Massive stacked jobs performed after Cloud restart because disabled job does not stop Ready queue
1. [ISSUE #382](https://github.com/elasticjob/elastic-job/issues/382) UI verification error, maximum number of shards should not be verified
1. [ISSUE #383](https://github.com/elasticjob/elastic-job/issues/383) UI verification error, minimum number of listening port should not be verified

## 2.1.4

### Enhancement

1. [ISSUE #29](https://github.com/elasticjob/elastic-job/issues/29)   Console support english
1. [ISSUE #352](https://github.com/elasticjob/elastic-job/issues/352) Running elastic-job-cloud-executor locally without mesos environment

### Bug Fixes

1. [ISSUE #322](https://github.com/elasticjob/elastic-job/issues/322) Schedule tasks to evaluate resources when considering the use of resources for executor in elastic-job-cloud-scheduler module
1. [ISSUE #341](https://github.com/elasticjob/elastic-job/issues/341) Script task configuration in elastic-job-cloud-console is missing execution script
1. [ISSUE #343](https://github.com/elasticjob/elastic-job/issues/343) Script task execution script is incorrect in elastic-job-cloud-console module
1. [ISSUE #345](https://github.com/elasticjob/elastic-job/issues/345) The status is not displayed correctly when the task is all disabled in elastic-job-lite-console module
1. [ISSUE #351](https://github.com/elasticjob/elastic-job/issues/351) Manage background add registry, login credentials bar can not enter ':' in elastic-job-lite-console module

## 2.1.3

### Enhancement

1. [ISSUE #327](https://github.com/elasticjob/elastic-job/issues/327) spring namespace supports use xml to config beans
1. [ISSUE #336](https://github.com/elasticjob/elastic-job/issues/336) Cloud task submission failure returns error details to framework

### Bug Fixes

1. [ISSUE #321](https://github.com/elasticjob/elastic-job/issues/321) elastic-job-lite The namespace is not support / when UI adds the registry
1. [ISSUE #333](https://github.com/elasticjob/elastic-job/issues/333) elastic-job-lite Registration center configuration login credentials in the UI implicit display
1. [ISSUE #334](https://github.com/elasticjob/elastic-job/issues/334) elastic-job-lite UI can't find conf\auth.properties file on windows platform
1. [ISSUE #335](https://github.com/elasticjob/elastic-job/issues/335) elastic-job-lite UI guest account configuration does not work in conf\auth.properties file

## 2.1.2

### New Features

1. [ISSUE #301](https://github.com/elasticjob/elastic-job/issues/301) Console add guest permission configuration, guest only allows viewing, not allowed to change
1. [ISSUE #312](https://github.com/elasticjob/elastic-job/issues/312) Cloud support self-healing

### Enhancement

1. [ISSUE #293](https://github.com/elasticjob/elastic-job/issues/293) Lite Console datasource configuration adds connection testing capabilities
1. [ISSUE #296](https://github.com/elasticjob/elastic-job/issues/296) Cloud operational UI refactoring, consistent with lite style
1. [ISSUE #302](https://github.com/elasticjob/elastic-job/issues/302) Failure transfer and task run state monitoring separation
1. [ISSUE #304](https://github.com/elasticjob/elastic-job/issues/304) Cloud add associated features with Mesos roles
1. [ISSUE #316](https://github.com/elasticjob/elastic-job/issues/316) Lite running task association process ID

### Bug Fixes

1. [ISSUE #291](https://github.com/elasticjob/elastic-job/issues/291) elastic-job console failure reason display is not complete
1. [ISSUE #306](https://github.com/elasticjob/elastic-job/issues/306) Switch whether to monitor job execution status and task intervals are short may occur when the task cannot continue to run
1. [ISSUE #310](https://github.com/elasticjob/elastic-job/issues/310) Create to many sequential nodes after configuration check time error seconds for this machine and registry

## 2.1.1

### New Features

1. [ISSUE #242](https://github.com/elasticjob/elastic-job/issues/242) Elastic-Job-Cloud supports delete application and task
1. [ISSUE #243](https://github.com/elasticjob/elastic-job/issues/243) Elastic-Job-Cloud supports enable/disable application and task

### Enhancement

1. [ISSUE #268](https://github.com/elasticjob/elastic-job/issues/268) Simplify POM dependency

### Bug Fixes

1. [ISSUE #266](https://github.com/elasticjob/elastic-job/issues/266) Elastic-Job-Lite start script specifies that the port is invalid
1. [ISSUE #269](https://github.com/elasticjob/elastic-job/issues/269) EventTrace failure record is not affected by sample rate and the time of failure is recorded
1. [ISSUE #270](https://github.com/elasticjob/elastic-job/issues/270) Console send two requests after clicks the button
1. [ISSUE #272](https://github.com/elasticjob/elastic-job/issues/272) Elastic-Job-Lite UI job dimensions that should appear as disabled only if all servers are disabled
1. [ISSUE #275](https://github.com/elasticjob/elastic-job/issues/275) After stopping Zookeeper, restart Zookeeper and the task does not continue
1. [ISSUE #276](https://github.com/elasticjob/elastic-job/issues/276) When fail transfer is turned on and the shard task is performed, the task is repeated
1. [ISSUE #279](https://github.com/elasticjob/elastic-job/issues/279) Add event tracking data source, database connection address can not have parameters
1. [ISSUE #280](https://github.com/elasticjob/elastic-job/issues/280) The historical status of the task history page is not displayed correctly
1. [ISSUE #283](https://github.com/elasticjob/elastic-job/issues/283) Task is not set overwrite and local configuration is inconsistent with the registration center, the cron started by the task shall be based on the registry
1. [ISSUE #290](https://github.com/elasticjob/elastic-job/issues/290) Elastic-Job-Cloud when deleting a disabled APP or JOB, the corresponding disabled node data cannot be deleted

## 2.1.0

### New Features

1. [ISSUE #195](https://github.com/elasticjob/elastic-job/issues/195) Elastic-Job-Lite self-diagnose and fix problems caused by distributed instability
1. [ISSUE #248](https://github.com/elasticjob/elastic-job/issues/248) Elastic-Job-Lite the same job server can run multiple JVM instances with the same job name(Cloud Native)
1. [ISSUE #249](https://github.com/elasticjob/elastic-job/issues/249) Elastic-Job-Lite Operations UI supports incident tracking queries

### Enhancement

1. [ISSUE #240](https://github.com/elasticjob/elastic-job/issues/240) Elastic-Job-Lite operational UI refactoring.
1. [ISSUE #262](https://github.com/elasticjob/elastic-job/issues/262) Elastic-Job-Lite console delete job configuration.

### Bug Fixes

1. [ISSUE #237](https://github.com/elasticjob/elastic-job/issues/238) Add the REST API check on the total number of shards not less than 1
1. [ISSUE #238](https://github.com/elasticjob/elastic-job/issues/238) IP regular expression error
1. [ISSUE #246](https://github.com/elasticjob/elastic-job/issues/246) After using JobOperateAPI.remove()，JobScheduler.init() triggers execution multiple times after creating the same job
1. [ISSUE #250](https://github.com/elasticjob/elastic-job/issues/250) Misfire task triggers more than once

### Refactor

1. [ISSUE #263](https://github.com/elasticjob/elastic-job/issues/263) Elastic-Job-Lite Job OperationAPI Re-grooming
1. [ISSUE #264](https://github.com/elasticjob/elastic-job/issues/264) Elastic-Job-Lite Data storage restructuring, but forward compatibility

## 2.0.5

### New Features

1. [ISSUE #191](https://github.com/elasticjob/elastic-job/issues/191) Framework's HA feature
1. [ISSUE #217](https://github.com/elasticjob/elastic-job/issues/217) cloud add APP dimension configuration
1. [ISSUE #223](https://github.com/elasticjob/elastic-job/issues/223) cloud resident job event tracking sample rate

### Bug Fixes

1. [ISSUE 222](https://github.com/elasticjob/elastic-job/issues/222) elastic-job-lite-spring reg configuration parameter max-retries does not work
1. [ISSUE 231](https://github.com/elasticjob/elastic-job/issues/231) When a cloud job is deleted in bulk, mesos synchronizes TASK_LOST message to the framework in advance, causing the job to be re-arranged in the ready queue and executed

## 2.0.4

### New Features

1. [ISSUE #203](https://github.com/elasticjob/elastic-job/issues/203) Cloud task add run statistics and provide REST API queries
1. [ISSUE #215](https://github.com/elasticjob/elastic-job/issues/215) cloud operations management UI

### Enhancement

1. [ISSUE #187](https://github.com/elasticjob/elastic-job/issues/187) ShardingContext add task attribute to business side

### Bug Fixes

1. [ISSUE #189](https://github.com/elasticjob/elastic-job/issues/189) Manage background to perform a failure operation, but the task is still being executed
1. [ISSUE #204](https://github.com/elasticjob/elastic-job/issues/204) Async execution of messages in consistency results in inaccurate database data
1. [ISSUE #209](https://github.com/elasticjob/elastic-job/issues/209) cloud task resource allocation algorithm improvement

## 2.0.3

### Refactor

1. [ISSUE #184](https://github.com/elasticjob/elastic-job/issues/184) ExecutorServiceHandler interface method adjustment, add jobName used to distinguish between different job thread names
1. [ISSUE #186](https://github.com/elasticjob/elastic-job/issues/186) Simplify SpringJobScheduler use by removing Spring Namespace DTO-related code

### New Features

1. [ISSUE #178](https://github.com/elasticjob/elastic-job/issues/178) Event-driven trigger jobs

### Enhancement

1. [ISSUE #179](https://github.com/elasticjob/elastic-job/issues/179) Transient's Script-type task optimization, no Java Executor support required
1. [ISSUE #182](https://github.com/elasticjob/elastic-job/issues/182) add support for spring boot

### Bug Fixes

1. [ISSUE #177](https://github.com/elasticjob/elastic-job/issues/177) Spring Namespace Job: Script Null Pointer in version 2.0.2
1. [ISSUE #185](https://github.com/elasticjob/elastic-job/issues/185) Executor over-occupancy of sharding resources leads to waste of resources

## 2.0.2

### Refactor

1. [ISSUE #153](https://github.com/elasticjob/elastic-job/issues/153) Centralization of event tracking configuration
1. [ISSUE #160](https://github.com/elasticjob/elastic-job/issues/160) Adjust the maven module structure to provide elastic-job-common and its secondary modules, the original elastic-job-core module migration to elastic-job-common-core

### Enhancement

1. [ISSUE #159](https://github.com/elasticjob/elastic-job/issues/159) Available in any version from Spring 3.1.0.RELEASE to Spring 4
1. [ISSUE #164](https://github.com/elasticjob/elastic-job/issues/164) JobBeans that have been declared in the job Spring namespace no longer need to declare @Component or define in Spring xml

### Bug Fixes

1. [ISSUE #64](https://github.com/elasticjob/elastic-job/issues/64)   Spring namespace, if you register multiple job beans of the same class, will cause job beans to look up inaccurately
1. [ISSUE #115](https://github.com/elasticjob/elastic-job/issues/115) Console add new registry, no connection success, back stage has been repeatedly connected and reported errors
1. [ISSUE #151](https://github.com/elasticjob/elastic-job/issues/151) Lack of support for relational database-based event tracking for databases outside MySQL
1. [ISSUE #152](https://github.com/elasticjob/elastic-job/issues/152) Job custom exception processor is invalid and is always handled by Default JobExceptionHandler
1. [ISSUE #156](https://github.com/elasticjob/elastic-job/issues/156) Job event tracking overall call link data acquisition
1. [ISSUE #158](https://github.com/elasticjob/elastic-job/issues/158) Job misses sharding when it is paused and will no longer shard
1. [ISSUE #161](https://github.com/elasticjob/elastic-job/issues/161) Version of Lite deployed to some versions of Tomcat cannot be started
1. [ISSUE #163](https://github.com/elasticjob/elastic-job/issues/163) The project is started or the task is automatically performed after the task is set to disable true
1. [ISSUE #165](https://github.com/elasticjob/elastic-job/issues/165) Shard thread deadlock when all service nodes are disable
1. [ISSUE #167](https://github.com/elasticjob/elastic-job/issues/167) Failover job adds task ID record

## 2.0.1

### Bug Fixes

1. [ISSUE #141](https://github.com/elasticjob/elastic-job/issues/141) Remove the reg module to read information from zk, making the reg namespace's placeholder fully available
1. [ISSUE #143](https://github.com/elasticjob/elastic-job/issues/143) elastic-job-cloud-scheduler memory leak
1. [ISSUE #145](https://github.com/elasticjob/elastic-job/issues/145) After modifying the database connection of the task log, the log is still written to the old database
1. [ISSUE #146](https://github.com/elasticjob/elastic-job/issues/146) Thread pool reuse problem for a task
1. [ISSUE #147](https://github.com/elasticjob/elastic-job/issues/147) console task does not load, background there is an null pointer exception
1. [ISSUE #149](https://github.com/elasticjob/elastic-job/issues/149) Operations platform delete tasks, occasionally encounter deletion incomplete situation
1. [ISSUE #150](https://github.com/elasticjob/elastic-job/issues/150) Cloud's misfire feature will be performed as jobs pile up

## 2.0.0

### New Features

1. Elastic-Job-Cloud initial version
1. Reconstruct the original Elastic-Job to Elastic-Job-Lite

### Bug Fixes

1. [ISSUE #119](https://github.com/elasticjob/elastic-job/issues/119) Quartz does not close properly when spring container is closed 
1. [ISSUE #123](https://github.com/elasticjob/elastic-job/issues/123) Stand-alone running timing task, zk disconnect after reconnecting, did not trigger the leader election
1. [ISSUE #127](https://github.com/elasticjob/elastic-job/issues/127) Spring configuration task id cannot use placeholders

## 1.1.1

### Refactor

1. [ISSUE #116](https://github.com/elasticjob/elastic-job/issues/116) HandleJobExecutionException parameter changes for job interface

### Enhancement

1. [ISSUE #110](https://github.com/elasticjob/elastic-job/issues/110) Trigger the task manually

### Bug Fixes

1. [ISSUE #99](https://github.com/elasticjob/elastic-job/issues/99) After deleting a task asynchronously caused the job to be deleted, the task that has not yet ended continues to create zk data

## 1.1.0

### Refactor

1. [ISSUE #97](https://github.com/elasticjob/elastic-job/issues/97)   JobConfiguration Refactored to SimpleJobConfiguration，DataflowJobConfiguration，ScriptJobConfiguration
1. [ISSUE #102](https://github.com/elasticjob/elastic-job/issues/102) Redefine Java/Spring Config API，replace Constructor+Setter with Factory+Builder model
1. [ISSUE #104](https://github.com/elasticjob/elastic-job/issues/104) Remove @Deprecated code
1. [ISSUE #105](https://github.com/elasticjob/elastic-job/issues/105) Reconstructing the Spring Namespace Hump Definition
1. [ISSUE #106](https://github.com/elasticjob/elastic-job/issues/106) isStreaming Configuration
1. [ISSUE #107](https://github.com/elasticjob/elastic-job/issues/107) reg-center renamed registry-center-ref

## 1.0.8

### New Features

1. [ISSUE #95](https://github.com/elasticjob/elastic-job/issues/95) Add script type job support

## 1.0.7

### Refactor

1. [ISSUE #88](https://github.com/elasticjob/elastic-job/issues/88) Stop task renamed pause

### New Features

1. [ISSUE #91](https://github.com/elasticjob/elastic-job/issues/91) Job Lifecycle Action API

### Enhancement

1. [ISSUE #84](https://github.com/elasticjob/elastic-job/issues/84) The console provides job enable/disable button action
1. [ISSUE #87](https://github.com/elasticjob/elastic-job/issues/87) Adjusting the master node election process, job shutdown, disabling and pausing will trigger the master node election
1. [ISSUE #93](https://github.com/elasticjob/elastic-job/issues/93) The registry configuration provides default values for baseSleepTimeMilliseconds, maxSleepTimeMilliseconds, and maxRetries

### Bug Fixes

1. [ISSUE #92](https://github.com/elasticjob/elastic-job/issues/92) Modifying the total shard parameter results in a listening throw timeout exception performed by only a single node

## 1.0.6

### Enhancement

1. [ISSUE #71](https://github.com/elasticjob/elastic-job/issues/71) Task off function（shutdown）
1. [ISSUE #72](https://github.com/elasticjob/elastic-job/issues/72) Closed jobs can be deleted
1. [ISSUE #81](https://github.com/elasticjob/elastic-job/issues/81) Using the last end state of a centralized cleanup job instead of the respective cleanup, each cleaning may result in an uncleaned end state due to offline

### Bug Fixes

1. [ISSUE #74](https://github.com/elasticjob/elastic-job/issues/74) When streaming and fail transfer, the failover shard item cannot be executed once and stopped
1. [ISSUE #77](https://github.com/elasticjob/elastic-job/issues/77) Dataflow type task, fetchData if there is data, should be executed in pairs with processData
1. [ISSUE #78](https://github.com/elasticjob/elastic-job/issues/78) Spring configuration job monitoring enable AOP causes problems that do not work properly

## 1.0.5

### Refactor

1. [ISSUE #59](https://github.com/elasticjob/elastic-job/issues/59) elastic-job upgrade curator from 2.8.0 to 2.10.0

### Enhancement

1. [ISSUE #2](https://github.com/elasticjob/elastic-job/issues/2)   Add front and post tasks
1. [ISSUE #60](https://github.com/elasticjob/elastic-job/issues/60) Dataflow type task customized thread pool configuration
1. [ISSUE #62](https://github.com/elasticjob/elastic-job/issues/61) Job status cleanup speed-up
1. [ISSUE #65](https://github.com/elasticjob/elastic-job/issues/65) Add spring namespace support for front and post tasks

### Bug Fixes

1. [ISSUE #61](https://github.com/elasticjob/elastic-job/issues/61) Deadlock problem solved when sharding and primary node elections occur at the same time
1. [ISSUE #63](https://github.com/elasticjob/elastic-job/issues/63) You may get TreeCache for other jobs with the same prefix when you get the job TreeCache
1. [ISSUE #69](https://github.com/elasticjob/elastic-job/issues/69) If the job server sharding node in Zk does not exist when sharding, it will not be able to reshard

## 1.0.4

### Refactor

1. [ISSUE #57](https://github.com/elasticjob/elastic-job/issues/57) Thin module, remove elastic-job-test module
1. [ISSUE #58](https://github.com/elasticjob/elastic-job/issues/58) Add changes in job type interfaces due to bulk processing capabilities

### Enhancement

1. [ISSUE #16](https://github.com/elasticjob/elastic-job/issues/16) Provides embedded zookeeper to simplify the development environment
1. [ISSUE #28](https://github.com/elasticjob/elastic-job/issues/28) Dataflow type tasks to increase processData bulk processing of data
1. [ISSUE #56](https://github.com/elasticjob/elastic-job/issues/56) Job custom parameter settings

## 1.0.3

### Enhancement

1. [ISSUE #39](https://github.com/elasticjob/elastic-job/issues/39) Add job assisted listening and fetch job runtime information with dump command
1. [ISSUE #43](https://github.com/elasticjob/elastic-job/issues/43) Add job exception handling callback interface

### Bug Fixes

1. [ISSUE #30](https://github.com/elasticjob/elastic-job/issues/30) Registry is down for a long time and resumes, and the job cannot continue
1. [ISSUE #36](https://github.com/elasticjob/elastic-job/issues/36) Task cannot resume after console pause
1. [ISSUE #40](https://github.com/elasticjob/elastic-job/issues/40) TreeCache uses Coarse granularity cause memory overflow

## 1.0.2

### Refactor

1. [ISSUE #17](https://github.com/elasticjob/elastic-job/issues/17) Task type interface changes

### Enhancement

1. [ISSUE #6](https://github.com/elasticjob/elastic-job/issues/6)   Proofreading job server and registry time error
1. [ISSUE #8](https://github.com/elasticjob/elastic-job/issues/8)   Increase misfire switch, default enable missed task re-execution
1. [ISSUE #9](https://github.com/elasticjob/elastic-job/issues/9)   Sharding policy configurability
1. [ISSUE #10](https://github.com/elasticjob/elastic-job/issues/10) Provides a sorting strategy for odd even shards based on job name hash value
1. [ISSUE #14](https://github.com/elasticjob/elastic-job/issues/14) When the console modifies the cron expression, the task updates the cron in real time
1. [ISSUE #20](https://github.com/elasticjob/elastic-job/issues/20) Operations UI task list shows increased cron expression
1. [ISSUE #54](https://github.com/elasticjob/elastic-job/issues/54) Sequenceperpetual task performance improved, changing fetch data to multithreaded, previously processing data only as multithreaded
1. [ISSUE #55](https://github.com/elasticjob/elastic-job/issues/55) offset storage capabilities

### Bug Fixes

1. [ISSUE #1](https://github.com/elasticjob/elastic-job/issues/1)   Inaccurate access to IP addresses in complex network environments
1. [ISSUE #13](https://github.com/elasticjob/elastic-job/issues/13) After a job throws a run-time exception, it does not continue to be triggered later
1. [ISSUE #53](https://github.com/elasticjob/elastic-job/issues/53) Dataflow's Sequence type tasks use multithreaded fetch data

## 1.0.1

1. Initial version
