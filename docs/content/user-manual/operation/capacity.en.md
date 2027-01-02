+++
title = "Capacity and Tuning"
weight = 5
chapter = true
+++

ElasticJob has no official benchmark for how many jobs one instance or one registry center can carry.
Capacity in practice comes down to two resources: the threads each job keeps on the instance, and the registry center calls and watch events each fire produces.
The details below are verified against the current code and measured on a single machine with an embedded ZooKeeper (`TestingServer`), not a cluster benchmark.

## Cost on the Instance, Per Job

Every job creates its own Quartz scheduler (`org.quartz.threadPool.threadCount = 1`).
This applies to scheduled jobs (`cron` or `fixedRateMillis`), dependent jobs (`dependsOn`), and one-off jobs (`OneOffJobBootstrap`).
Because each job has its own scheduler, jobs do not queue behind each other on a shared Quartz thread.

### Persistent Threads Per Job

Each started job keeps **4 threads** alive on the instance (**5 threads** if `dependsOn` is configured):

| Thread name | Daemon | Purpose |
|:------------|:-------|:--------|
| `<jobName>_<uuid>_QuartzSchedulerThread` | Yes | Quartz scheduling loop of this job |
| `<jobName>_<uuid>_Worker-1` | No | Quartz worker thread (`threadCount = 1`). Runs coordination before and after the job, and runs the job code directly when the instance executes a single sharding item with `executionTimeoutMillis = 0` |
| `ListenerNotify-<jobName>-0` | Yes | Single-threaded executor (`ListenerNotifierManager`) that runs the job's registry center data-change listeners |
| `ReconcileService` | No | Periodic consistency check (`AbstractScheduledService`) that wakes up once a minute to see whether `reconcileIntervalMinutes` has elapsed and whether any sharding items still belong to offline instances. The thread is started even when `reconcileIntervalMinutes < 1` (it then skips reconciliation on each wake-up) |
| `ListenerNotifyScheduler-<jobName>-0` | Yes | Only kept alive when `dependsOn` is set: runs upstream dependency synchronization every minute. For jobs without `dependsOn`, this scheduler has no thread while idle (any thread created for a delayed task exits after 60 seconds idle) |

### Execution Thread Pool (`elasticjob-<jobName>-%s`)

In addition to the persistent threads above, each job has its own daemon execution thread pool (`ThreadPoolExecutor` with `allowCoreThreadTimeOut(true)` and a 5-minute idle timeout):

- **Pool size**: `2 * Runtime.getRuntime().availableProcessors()` with the default `CPU` strategy, or `1` with `SINGLE_THREAD` (see [Thread Pool Strategy](/en/user-manual/configuration/built-in-strategy/thread-pool)).
- **When it is used**:
  - When `executionTimeoutMillis` is `0` (default), the pool is used **only when this instance executes two or more sharding items in one run**. If the instance runs only one sharding item, the Quartz worker thread executes it directly and the pool creates no threads.
  - When `executionTimeoutMillis > 0`, **every** sharding item (including a single item) runs on this pool so the worker thread can enforce the timeout and interrupt it.
- **Growth on busy jobs**: because the pool sets `corePoolSize` equal to `maximumPoolSize` (`2 * cores` for `CPU`), each submitted task creates a new thread until the pool reaches its full size, even if an instance only runs two items per fire and earlier threads are idle. A job that fires more often than once every 5 minutes and submits tasks to the default `CPU` pool therefore ramps up to `2 * cores` live threads.

### Short-Lived and JVM-Shared Threads

When inspecting JVM thread dumps, two other thread groups appear alongside the per-job threads:

- **Per-item completion helper**: each successful sharding item briefly starts and joins an `elasticjob-<jobName>-dependency` thread to record the completed round without being affected by an interruption of the item thread.
- **Shared per JVM (not per job)**: the registry center client's own I/O, watch, and session-check threads, plus a single static event-tracing pool (`job-event-%s`, up to `2 * cores`, 5-minute idle timeout) that creates threads only when event tracing is configured.

## Cost on the Registry Center, Per Fire

On a steady-state fire (after initial sharding has settled, with no resharding, no misfire, and no crashed instance), each fire executes the following registry center work:

1. **Before the job code starts**:
   - Every online instance of the job fires on schedule, checks `leader/sharding/necessary`, lists `instances` children directly (while reading each instance node's data and server status from its local cache), checks server availability, reads `sharding/<i>/instance` directly from the registry center for **all `N` sharding items** to find the items assigned to it, and reads the job configuration directly once when building the sharding context.
   - If `failover` is enabled, every instance also lists `sharding`, checks `sharding/<i>/failover` for all `N` items, and calls `getLocalShardingItems()` a second time when checking taken-off items (scanning `sharding/<i>/instance` directly for all `N` items again and checking `sharding/<i>/failover` for each item assigned to this instance).
   - For each item assigned to the local instance, ElasticJob checks `disabled`, reads `fence` (to check take-back and record fencing tokens), and (when `monitorExecution` is `true`) checks `running` both when building the sharding context and when checking misfire, and checks whether a leftover `running` node from an earlier run still names this instance.
2. **During item start and completion**:
   - Before invoking the job code, each assigned item reads its `fence` node directly.
   - When `monitorExecution` is `true` (default), each assigned item reads `running` directly, writes `sharding/<i>/running` with compare-and-set (ephemeral when `failover` is `false`; persistent when `failover` is `true`, written once at run begin and updated again when the item starts), reads `fence` directly a second time, and removes `running` with `removeIfEquals` on completion.
   - When `failover` is `true`, completion also calls `removeIfEquals` on both the `failover` and `failovering` nodes for each assigned item and checks `leader/failover/items` at the end of the fire.
   - After each sharding item succeeds, ElasticJob increments `dependency/completed/<i>` (a direct read, configuration existence checks, compare-and-set, and listing `dependency/downstreams`), even when no downstream job depends on this job.
   - When `misfire` is `true` (default), ElasticJob checks `sharding/<i>/misfire` for each assigned item after the run.
3. **Watch events and listener callbacks**:
   - Every write under `/<jobName>` emits a watch event delivered to **every online instance of that job** (and any downstream job instance watching it as an upstream job).
   - On ZooKeeper (`CuratorCache`), one successful fire of a job with `N` sharding items emits:
     - `N` events (`UPDATED` on `dependency/completed/<i>`) when `monitorExecution` is `false`.
     - `3N` events (`ADDED` and `DELETED` on `running`, plus `UPDATED` on `dependency/completed/<i>`) when `monitorExecution` is `true` and `failover` is `false`.
     - `4N` events (`ADDED`, `UPDATED`, and `DELETED` on `running`, plus `UPDATED` on `dependency/completed/<i>`) when `monitorExecution` is `true` and `failover` is `true`.
   - On every `DELETED` event of a `running` node, `ReleasedRunningItemListener` runs on every instance of the job and calls a cached `get` on `instances/<owner>` (`N` cached reads per instance per fire). The other listeners test the event path before reading the registry center, so unrelated events do not add registry calls.

### Measured Calls Per Fire

The table below was measured on a single machine against an embedded ZooKeeper (`TestingServer`) on the fourth fire after three warm-up fires, using a `SimpleJob` with an empty body and default `misfire = true` (repeated runs produced the same numbers).
**Total calls** counts every invocation on `CoordinatorRegistryCenter`; **Direct reads & writes** excludes `get`, which `ZookeeperRegistryCenter` serves from its local `CuratorCache` when cached (all `getDirectly`, `isExisted`, `getChildrenKeys`, `compareAndSet`, and `removeIfEquals` calls hit ZooKeeper, and `compareAndSet` / `removeIfEquals` each perform a read plus a write or delete on ZooKeeper).

| Sharding items | Instances | `monitorExecution` | `failover` | Total calls (all instances) | Direct reads & writes (all instances) | Total calls per instance | Watch events per instance |
|:--------------:|:---------:|:------------------:|:----------:|:---------------------------:|:-------------------------------------:|:------------------------:|:-------------------------:|
| 1 | 1 | `true` | `false` | 42 | 24 | 42 | 3 |
| 1 | 1 | `false` | `false` | 33 | 17 | 33 | 1 |
| 1 | 1 | `true` | `true` | 59 | 36 | 59 | 4 |
| 1 | 4 | `true` | `false` | 132 | 45 | 28 (idle) / 48 (owner) | 3 |
| 20 | 1 | `true` | `false` | 422 | 366 | 422 | 60 |
| 20 | 1 | `false` | `false` | 242 | 226 | 242 | 20 |
| 20 | 1 | `true` | `true` | 610 | 530 | 610 | 80 |
| 20 | 2 | `true` | `false` | 488 | 392 | 244 | 60 |
| 20 | 2 | `false` | `false` | 288 | 252 | 144 | 20 |
| 20 | 2 | `true` | `true` | 724 | 600 | 362 | 80 |
| 20 | 4 | `true` | `false` | 632 | 444 | 158 | 60 |
| 20 | 4 | `false` | `false` | 392 | 304 | 98 | 20 |
| 20 | 4 | `true` | `true` | 964 | 740 | 241 | 80 |

Notes on additional combinations (20 sharding items, 1 instance):

- Turning `misfire` off in addition to `monitorExecution` (`monitorExecution = false`, `failover = false`, `misfire = false`) skips the per-item `misfire` existence checks and one resharding-flag check, reducing total calls from `242` to `221` (direct reads & writes from `226` to `205`).
- Leaving `failover = true` with `monitorExecution = false` disables failover (failover relies on `running` nodes) while still incurring `failover` reads and cleanup (`350` total calls, `330` direct reads & writes). Always turn `failover` off when `monitorExecution` is off.

### Repeating the Measurement

The counts above can change when a release changes the coordination protocol.
To re-measure on your version, compile and run the program below with `elasticjob-bootstrap` (which includes `elasticjob-registry-center-zookeeper-curator` and `elasticjob-simple-executor`) and `curator-test` on the classpath:

```java
import org.apache.curator.test.TestingServer;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public final class RegistryCallsPerRun {

    private static volatile boolean counting;

    public static void main(final String[] args) throws Exception {
        int items = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        boolean monitorExecution = args.length <= 1 || Boolean.parseBoolean(args[1]);
        boolean failover = args.length > 2 && Boolean.parseBoolean(args[2]);
        try (TestingServer server = new TestingServer(true)) {
            CoordinatorRegistryCenter real = new ZookeeperRegistryCenter(new ZookeeperConfiguration(server.getConnectString(), "registry_calls"));
            real.init();
            Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
            AtomicInteger cachedGets = new AtomicInteger();
            CoordinatorRegistryCenter regCenter = (CoordinatorRegistryCenter) Proxy.newProxyInstance(
                    RegistryCallsPerRun.class.getClassLoader(),
                    new Class<?>[]{CoordinatorRegistryCenter.class},
                    (proxy, method, params) -> {
                        if (counting) {
                            String callers = Arrays.stream(Thread.currentThread().getStackTrace())
                                    .filter(each -> each.getClassName().startsWith("org.apache.shardingsphere.elasticjob.kernel")
                                            && !each.getClassName().contains("JobNodeStorage"))
                                    .limit(2)
                                    .map(each -> each.getClassName().substring(each.getClassName().lastIndexOf('.') + 1) + "#" + each.getMethodName())
                                    .collect(Collectors.joining(" < "));
                            calls.computeIfAbsent(method.getName() + " from " + callers, key -> new AtomicInteger()).incrementAndGet();
                            if ("get".equals(method.getName())) {
                                cachedGets.incrementAndGet();
                            }
                        }
                        try {
                            return method.invoke(real, params);
                        } catch (final InvocationTargetException ex) {
                            throw ex.getCause();
                        }
                    });
            AtomicInteger bodies = new AtomicInteger();
            ScheduleJobBootstrap bootstrap = new ScheduleJobBootstrap(regCenter, (SimpleJob) context -> bodies.incrementAndGet(),
                    JobConfiguration.newBuilder("registryCalls", items)
                            .cron("0/10 * * * * ?")
                            .monitorExecution(monitorExecution)
                            .failover(failover)
                            .overwrite(true)
                            .build());
            bootstrap.schedule();
            while (bodies.get() < 3 * items) {
                Thread.sleep(100L);
            }
            Thread.sleep(500L);
            counting = true;
            while (bodies.get() < 4 * items) {
                Thread.sleep(50L);
            }
            Thread.sleep(500L);
            counting = false;
            int total = calls.values().stream().mapToInt(AtomicInteger::get).sum();
            new TreeMap<>(calls).forEach((key, value) -> System.out.printf("%4d  %s%n", value.get(), key));
            System.out.printf("total %d (direct/write %d, cached get %d)%n", total, total - cachedGets.get(), cachedGets.get());
            bootstrap.shutdown();
            real.close();
        }
        System.exit(0);
    }
}
```

Pass `<items> <monitorExecution> <failover>` as arguments (for example `20 true false`, `20 false false`, or `20 true true`).
Because `JobRegistry` tracks jobs by job name inside one JVM, measuring multiple instances of the same job requires one JVM process per instance connected to the same `TestingServer` address and namespace; wait for three warm-up fires across all instances, enable counting on every process for the fourth fire, and sum the per-instance counts.

## What Grows With What

Let `J` be the number of jobs on an instance, `N` be `shardingTotalCount` of one job, `I` be the number of online instances of that job, and `R` be the fire rate of that job:

| Scaling factor | What grows with it | What does not grow with it |
|:---------------|:-------------------|:---------------------------|
| Jobs on one instance (`J`) | Persistent threads (`4 * J`, or `5 * J` for dependent jobs), execution pool threads (up to `2 * cores` per job using the `CPU` pool, `1` with `SINGLE_THREAD`), local registry center caches/watches (one subtree per job), and per-minute reconcile wake-ups | Per-fire calls of an individual job; unrelated jobs do not receive each other's watch events |
| Sharding items (`N`) | Direct reads and writes per fire (`sharding/<i>/instance`, `disabled`, `misfire`, `fence`, `dependency/completed/<i>`, and `running` when `monitorExecution` is `true`), plus watch events per fire (`N` with `monitorExecution = false`, `3N` with `monitorExecution = true` and `failover = false`, `4N` with `failover = true`) | Persistent base threads per job (`4` or `5`) |
| Fire rate (`R`) | Total registry center calls per second (`calls_per_fire * R`) and watch event deliveries per second (`events_per_fire * I * R`). Frequent jobs (every second or sub-second via `fixedRateMillis`) dominate registry center load | Persistent threads per job (though firing faster than once every 5 minutes keeps `CPU` pool threads from timing out) |
| Instances of one job (`I`) | Cluster-wide coordination reads per fire: every instance fires (including instances with 0 assigned items), reads `sharding/<i>/instance` for all `N` items (`I * N` direct reads; `2 * I * N` plus `I * N` `failover` checks when `failover = true`), reads every online instance's node and server status from cache (`2 * I^2` cached `get` calls), and receives every watch event of the job (`I * events_per_fire` deliveries, plus `I * N` cached `get` calls in `ReleasedRunningItemListener` when `monitorExecution = true`). Simultaneous startups or restarts also cause repeated resharding across all `N` items | Threads per job on each instance stay fixed (and an instance that drops from `>= 2` items to `1` item with `executionTimeoutMillis = 0` stops using the execution pool). Per-instance item writes and business work shrink as `N / I` |

## What Helps

1. **Set `jobExecutorThreadPoolSizeProviderType` to `SINGLE_THREAD` when a job does not need parallel items** (see [Thread Pool Strategy](/en/user-manual/configuration/built-in-strategy/thread-pool)).
   - **Why**: caps the job's execution pool at 1 thread instead of `2 * cores`. Under the default `CPU` strategy, any job firing more often than every 5 minutes that submits tasks to the pool (2+ local items, or 1 item with `executionTimeoutMillis > 0`) keeps up to `2 * cores` threads alive.
   - **Trade-off**: sharding items assigned to the same instance run sequentially rather than in parallel. If `executionTimeoutMillis > 0` and an item ignores interruption, it blocks the single pool thread until it returns.
1. **Turn off `monitorExecution` (and `failover`, and consider `misfire`) for short, frequent jobs** (see [Configuration](/en/user-manual/configuration)).
   - **Why**: removes all `running` node reads, writes, deletes, the second `fence` read per item, `2N` watch events per fire, and `I * N` `ReleasedRunningItemListener` callbacks. In the 20-item table above, turning off `monitorExecution` cuts total calls by 38%-43% (`422` to `242` on 1 instance, `632` to `392` on 4 instances) and cuts watch events per instance by two thirds (`60` to `20`). Keeping `failover` off when not needed avoids a further large block of `failover` reads and deletes (`610` to `422` on 1 instance, `964` to `632` on 4 instances). Setting `misfire = false` removes one `misfire` existence check per assigned item.
   - **Trade-off**: disables failover, stops preventing the same sharding item from running on two instances concurrently during resharding, and (with `misfire = false`) skips making up missed triggers. Business code must be idempotent.
1. **Merge many small jobs into fewer jobs with sharding items.**
   - **Why**: every separate job brings 4 persistent threads (5 if dependent), its own Quartz scheduler, its own cache/watch subtree, and per-fire instance/server/configuration overhead. Merging jobs that share a schedule and lifecycle cuts per-job thread and watch overhead dramatically.
   - **Trade-off**: sharding items of one job share the same schedule, configuration, and pause/disable/resharding lifecycle. Do not set `shardingTotalCount` higher than the parallelism you actually need, because per-fire calls and events grow with `N`.
1. **Spread jobs across more instances.**
   - **Why**: placing different jobs on separate instance groups lowers thread count, CPU, and GC pressure per JVM without increasing `I` for any single job. Adding instances to one heavy job divides business execution and per-instance writes, though cluster-wide registry center reads (`I * N`) and watch fan-out (`I * events_per_fire`) increase with `I`. Avoid deploying far more instances of a job than its `shardingTotalCount`, since idle instances still fire and receive every event.
   - If you use `label` (see [Deploy Guide](/en/user-manual/operation/deploy-guide)) to restrict a job to a subset of instances, note that unlabelled instances that still instantiate the job remain online and watch the job's nodes; not instantiating unneeded jobs on an instance saves both threads and watch traffic.
1. **Review optional per-fire and periodic checks.**
   - Keep `maxTimeDiffSeconds` at `-1` (default) unless clock skew checks are required: enabling it writes and checks `systemTime/current` on every fire (on ZooKeeper).
   - Setting `reconcileIntervalMinutes` to `0` stops the periodic offline-server scan (which reads `sharding/<i>/instance` directly for all `N` items), though the `ReconcileService` thread itself still exists and wakes up once a minute.

## What Is Not Measured

This page intentionally does not give maximum job-count or fires-per-second numbers for production deployments. The following are not measured here:

- **Clustered registry centers**: multi-node ZooKeeper ensembles (quorum write latency and broadcast fan-out), etcd clusters, and Nacos clusters. Note that Nacos stores every node of a job in one config and rewrites the whole config on each change, so frequent writes also grow Nacos config history (see [Nacos Configuration](/en/user-manual/configuration/registry-center/nacos)).
- **Large namespaces and startup storms**: hundreds or thousands of jobs sharing one namespace, total watch limits and memory on the registry center, and many pods starting or restarting together (triggering bursts of leader elections and resharding).
- **Long runs and end-to-end latency**: sustained multi-hour runs, JVM GC pauses under mixed job workloads, event tracing storage (`RDB` or `Micrometer`) throughput, and business-code latency.

Measure with your own job mix, sharding counts, and registry center cluster before setting production capacity limits.
