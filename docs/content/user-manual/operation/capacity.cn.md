+++
title = "容量与调优"
weight = 5
chapter = true
+++

ElasticJob 没有关于单实例或单注册中心可承载作业数量的官方基准测试数据。
实际容量主要取决于两类开销：每个作业在实例上占用的线程数，以及每次触发产生的注册中心调用与监听事件数。
下文数据均对照当前源码核实，并在单机内嵌 ZooKeeper（`TestingServer`）上实测得到，不代表集群压测结论。

## 单实例上每个作业的开销

每个作业都会创建独立的 Quartz 调度器（`org.quartz.threadPool.threadCount = 1`）。
无论是定时作业（`cron` 或 `fixedRateMillis`）、依赖作业（`dependsOn`），还是一次性作业（`OneOffJobBootstrap`），都是如此。
作业之间不共用 Quartz 线程，也不会在同一个 Quartz 线程上互相排队。

### 每个作业的常驻线程

每个已启动的作业会在实例上保持 **4 个常驻线程**（配置了 `dependsOn` 时为 **5 个**）：

| 线程名 | 守护线程 | 用途 |
|:------|:--------|:----|
| `<jobName>_<uuid>_QuartzSchedulerThread` | 是 | 该作业的 Quartz 调度循环线程 |
| `<jobName>_<uuid>_Worker-1` | 否 | 该作业唯一的 Quartz 工作线程（`threadCount = 1`）。负责执行前后的协调逻辑；当本实例仅执行 1 个分片项且 `executionTimeoutMillis = 0` 时，直接在该线程上运行业务代码 |
| `ListenerNotify-<jobName>-0` | 是 | 单线程执行器（`ListenerNotifierManager`），负责串行投递该作业的注册中心数据变更监听事件 |
| `ReconcileService` | 否 | 周期性一致性校验线程（`AbstractScheduledService`），每分钟唤醒一次，检查是否达到 `reconcileIntervalMinutes` 以及是否存在归属已下线实例的分片项。即使将 `reconcileIntervalMinutes` 设为小于 `1`，该线程仍会启动（每次唤醒时跳过修复） |
| `ListenerNotifyScheduler-<jobName>-0` | 是 | 仅在配置了 `dependsOn` 时常驻：每分钟同步一次上游作业依赖。未配置 `dependsOn` 的作业在空闲时不保持该线程（仅在延时任务触发时短暂创建，空闲 60 秒后回收） |

### 作业执行线程池（`elasticjob-<jobName>-%s`）

除上述常驻线程外，每个作业还拥有独立的守护线程池（`ThreadPoolExecutor`，启用 `allowCoreThreadTimeOut(true)`，空闲 5 分钟后自动回收线程）：

- **线程池大小**：默认 `CPU` 策略为 `2 * Runtime.getRuntime().availableProcessors()`，`SINGLE_THREAD` 策略为 `1`（参见[线程池策略](/cn/user-manual/configuration/built-in-strategy/thread-pool)）。
- **何时启用**：
  - `executionTimeoutMillis` 为 `0`（默认）时，**仅当本实例在单次执行中运行 2 个及以上分片项时**才会使用该线程池。若本实例只运行 1 个分片项，则直接在 Quartz 工作线程上执行，线程池不会创建线程。
  - `executionTimeoutMillis > 0` 时，**所有**分片项（包括只有 1 个分片项的情况）都会提交到该线程池执行，以便工作线程计时并在超时后中断它。
- **高频作业下的线程增长**：由于该线程池将 `corePoolSize` 与 `maximumPoolSize` 设为相同值（`CPU` 策略下均为 `2 * 核数`），在池内线程数达到上限之前，每次提交任务都会新建线程，即使实例每次仅执行 2 个分片项且已有线程处于空闲状态。因此，触发间隔短于 5 分钟且使用默认 `CPU` 线程池的作业，其线程池会逐步增长到 `2 * 核数` 个存活线程。

### 短生命周期线程与 JVM 共享线程

查看 JVM 线程堆栈时，除上述每作业常驻线程和执行线程池外，还会看到两类线程：

- **分片完成辅助线程**：每个分片项执行成功后，会短暂启动并等待一个 `elasticjob-<jobName>-dependency` 线程，用于在不受业务线程中断影响的情况下记录本轮完成计数。
- **JVM 级共享线程（不随作业数线性增长）**：注册中心客户端自身的 I/O、Watch 与会话检查线程，以及全局静态事件追踪线程池（`job-event-%s`，上限 `2 * 核数`，空闲 5 分钟回收，仅在配置了事件追踪时创建线程）。

## 注册中心上每次触发的开销

在稳态触发下（首次分片已完成，且本次触发无重新分片、无错过执行、无实例崩溃），每次触发会在注册中心上执行如下交互：

1. **业务代码执行前**：
   - 作业的每个在线实例都会按计划触发，检查 `leader/sharding/necessary`，直接列举 `instances` 子节点（同时从本地缓存读取各在线实例节点数据与服务器状态），校验本机服务器可用性，直接向注册中心读取**全部 `N` 个分片项**的 `sharding/<i>/instance` 节点以确定分配给本实例的分片项，并在构建分片上下文时直接读取一次作业配置。
   - 若开启了 `failover`，每个实例还会列举 `sharding` 子节点，检查全部 `N` 个分片项的 `sharding/<i>/failover`，并在排查被接管分片时再次调用 `getLocalShardingItems()`（再次直接读取全部 `N` 个分片项的 `sharding/<i>/instance`，并检查分配给本实例的每个分片项的 `sharding/<i>/failover`）。
   - 对于分配给本实例的每个分片项，ElasticJob 会检查 `disabled`、读取 `fence`（用于收回检查与记录防护令牌）；开启 `monitorExecution` 时，还会检查 `running`（构建分片上下文与错过执行判断各一次）并检查是否存在先前执行遗留的 `running` 节点。
2. **分片开始与完成阶段**：
   - 进入业务代码前，每个本地分片项都会直接读取一次 `fence` 节点。
   - 开启 `monitorExecution`（默认）时，每个本地分片项会直接读取 `running`、通过 compare-and-set 写入 `sharding/<i>/running`（关闭 `failover` 时为临时节点；开启 `failover` 时为持久节点，在本次运行开始时写入一次、分片开始执行时再更新一次）、再次直接校验 `fence`，并在完成后通过 `removeIfEquals` 删除 `running`。
   - 开启 `failover` 时，完成阶段还会对每个本地分片项的 `failover` 和 `failovering` 节点执行 `removeIfEquals`，并在运行结束后检查 `leader/failover/items`。
   - 每个分片项成功执行后，ElasticJob 会递增 `dependency/completed/<i>`（直接读取、检查配置节点存在性、compare-and-set 以及列举 `dependency/downstreams`），即使当前没有任何下游作业依赖它。
   - 开启 `misfire`（默认）时，执行结束后还会为每个本地分片项检查 `sharding/<i>/misfire`。
3. **监听事件与回调**：
   - `/<jobName>` 下的每次写入都会产生数据变更事件，并推送给**该作业的每一个在线实例**（以及通过 `dependsOn` 监听该作业的下游作业实例）。
   - 在 ZooKeeper（`CuratorCache`）上，包含 `N` 个分片项的作业每次成功触发会产生：
     - 关闭 `monitorExecution` 时：`N` 条事件（`dependency/completed/<i>` 的 `UPDATED`）。
     - 开启 `monitorExecution` 且关闭 `failover` 时：`3N` 条事件（`running` 的 `ADDED` 与 `DELETED`，加上 `dependency/completed/<i>` 的 `UPDATED`）。
     - 同时开启 `monitorExecution` 与 `failover` 时：`4N` 条事件（`running` 的 `ADDED`、`UPDATED` 与 `DELETED`，加上 `dependency/completed/<i>` 的 `UPDATED`）。
   - 每收到一条 `running` 节点的 `DELETED` 事件，每个实例上的 `ReleasedRunningItemListener` 都会执行一次缓存读取 `get` 检查该 `running` 节点的所属实例是否在线（每实例每次触发 `N` 次缓存读取）。其余监听器会先判断事件路径再决定是否访问注册中心，因此无关事件不会引发额外的注册中心读取。

### 实测单次触发调用次数

下表在单机内嵌 ZooKeeper（`TestingServer`）上测得：使用空函数体的 `SimpleJob`、默认 `misfire = true`，在 3 次预热触发后统计第 4 次触发（多次复测结果一致）。
**总调用数**统计 `CoordinatorRegistryCenter` 接口的全部调用；**直接读写数**排除了 `get` 方法（`ZookeeperRegistryCenter` 在命中本地 `CuratorCache` 时直接从内存返回；`getDirectly`、`isExisted`、`getChildrenKeys`、`compareAndSet` 与 `removeIfEquals` 都会向 ZooKeeper 发起网络请求，其中 `compareAndSet` 和 `removeIfEquals` 在 ZooKeeper 上各包含一次读和一次写/删）。

| 分片数 | 实例数 | `monitorExecution` | `failover` | 总调用数（全部实例） | 直接读写数（全部实例） | 单实例调用数 | 单实例监听事件数 |
|:-----:|:-----:|:------------------:|:----------:|:-------------------:|:---------------------:|:-----------:|:---------------:|
| 1 | 1 | `true` | `false` | 42 | 24 | 42 | 3 |
| 1 | 1 | `false` | `false` | 33 | 17 | 33 | 1 |
| 1 | 1 | `true` | `true` | 59 | 36 | 59 | 4 |
| 1 | 4 | `true` | `false` | 132 | 45 | 28（空闲）/ 48（持片） | 3 |
| 20 | 1 | `true` | `false` | 422 | 366 | 422 | 60 |
| 20 | 1 | `false` | `false` | 242 | 226 | 242 | 20 |
| 20 | 1 | `true` | `true` | 610 | 530 | 610 | 80 |
| 20 | 2 | `true` | `false` | 488 | 392 | 244 | 60 |
| 20 | 2 | `false` | `false` | 288 | 252 | 144 | 20 |
| 20 | 2 | `true` | `true` | 724 | 600 | 362 | 80 |
| 20 | 4 | `true` | `false` | 632 | 444 | 158 | 60 |
| 20 | 4 | `false` | `false` | 392 | 304 | 98 | 20 |
| 20 | 4 | `true` | `true` | 964 | 740 | 241 | 80 |

其他组合补充说明（20 个分片项，1 个实例）：

- 在关闭 `monitorExecution` 的基础上进一步关闭 `misfire`（`monitorExecution = false`、`failover = false`、`misfire = false`），可省去每个本地分片项的 `misfire` 存在性检查与一次重分片标记检查，总调用数从 `242` 降至 `221`（直接读写数从 `226` 降至 `205`）。
- 关闭 `monitorExecution` 但保留 `failover = true` 时，失效转移不会生效（失效转移依赖 `running` 节点），但仍会付出 `failover` 相关的读取与清理开销（总调用数 `350`，直接读写数 `330`）。关闭 `monitorExecution` 时应同时关闭 `failover`。

### 复现测量方法

当版本演进调整协调步骤时，上述调用次数可能随之变化。
将 `elasticjob-bootstrap`（已包含 `elasticjob-registry-center-zookeeper-curator` 与 `elasticjob-simple-executor`）和 `curator-test` 放入 classpath，编译并运行以下程序即可在当前版本上复测：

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

运行时按顺序传入 `<分片数> <monitorExecution> <failover>`（例如 `20 true false`、`20 false false` 或 `20 true true`）。
由于 `JobRegistry` 在单个 JVM 内按作业名登记作业，测量同一作业的多实例场景时，需要为每个实例启动独立的 JVM 进程并连接到同一个 `TestingServer` 地址与命名空间；等待所有实例完成 3 次预热触发后，同时开启第 4 次触发的计数并将各实例统计结果相加。

## 各项开销随什么增长

设 `J` 为单实例上的作业数，`N` 为单个作业的 `shardingTotalCount`，`I` 为该作业的在线实例数，`R` 为该作业的触发频率：

| 增长维度 | 随之增长的开销 | 不随之增长的开销 |
|:--------|:-------------|:---------------|
| 单实例作业数（`J`） | 常驻线程数（`4 * J`，依赖作业为 `5 * J`）、执行线程池线程数（使用 `CPU` 策略时每作业最高 `2 * 核数`，`SINGLE_THREAD` 为 `1`）、本地注册中心缓存与 Watch（每作业一棵子树）以及每分钟一次的 reconcile 唤醒 | 单个作业单次触发的调用数；互不相关的作业不会收到彼此的监听事件 |
| 分片数（`N`） | 单次触发的直接读写（`sharding/<i>/instance`、`disabled`、`misfire`、`fence`、`dependency/completed/<i>`，以及开启 `monitorExecution` 时的 `running` 读写删）与单次触发事件数（关闭 `monitorExecution` 为 `N`，开启且无 `failover` 为 `3N`，同时开启 `failover` 为 `4N`） | 每个作业的基础常驻线程数（仍为 `4` 或 `5`） |
| 触发频率（`R`） | 每秒注册中心调用量（`单次调用数 * R`）与每秒事件投递量（`单次事件数 * I * R`）。高频作业（例如每秒或通过 `fixedRateMillis` 亚秒级触发）会迅速成为注册中心主要负载 | 每个作业的常驻线程数（但触发间隔短于 5 分钟会使 `CPU` 线程池的线程持续存活而不被空闲回收） |
| 同一作业的实例数（`I`） | 集群级单次触发协调读取：每个实例都会按期触发（包括未分到分片项的空闲实例），每个实例都直接扫描全部 `N` 个分片项的 `sharding/<i>/instance`（共 `I * N` 次直接读；开启 `failover` 时为 `2 * I * N` 次直接读加 `I * N` 次 `failover` 检查），从缓存读取每个在线实例及服务器状态（共 `2 * I^2` 次缓存 `get`），并接收该作业的全部事件（`I * 单次事件数` 次投递；开启 `monitorExecution` 时 `ReleasedRunningItemListener` 共执行 `I * N` 次缓存 `get`）。大量实例同时启停还会引发连续重分片 | 单实例上每个作业的线程数固定不变（且单实例分配到的分片项从 `>= 2` 降为 `1` 且 `executionTimeoutMillis = 0` 时，不再使用执行线程池）。单实例上的分片写入与业务执行量按 `N / I` 下降 |

## 有效调优手段

1. **不需要单实例内并行执行分片时，将 `jobExecutorThreadPoolSizeProviderType` 设为 `SINGLE_THREAD`**（参见[线程池策略](/cn/user-manual/configuration/built-in-strategy/thread-pool)）。
   - **原因**：将作业执行线程池上限从 `2 * 核数` 降为 `1`。默认 `CPU` 策略下，只要作业触发间隔短于 5 分钟且会向线程池提交任务（单实例运行 2 个及以上分片，或配置了 `executionTimeoutMillis > 0`），线程池就会增长到 `2 * 核数` 个存活线程。
   - **代价**：分配到同一实例的多个分片项改为串行执行。如果配置了 `executionTimeoutMillis > 0` 且业务代码忽略中断，会占住这唯一一个线程直到方法自行返回。
1. **短耗时、高频触发的作业关闭 `monitorExecution`（同时关闭 `failover`，按需关闭 `misfire`）**（参见[配置手册](/cn/user-manual/configuration)）。
   - **原因**：省去全部 `running` 节点的读写删、每分片项第二次 `fence` 校验、每次触发 `2N` 条事件以及 `I * N` 次 `ReleasedRunningItemListener` 回调。以上文 20 分片实测为例，关闭 `monitorExecution` 使总调用数下降 38%-43%（1 实例从 `422` 降至 `242`，4 实例从 `632` 降至 `392`），单实例事件数减少三分之二（`60` 降至 `20`）。不需要失效转移时保持 `failover` 关闭还能再省去大量 `failover` 读写（1 实例从 `610` 降至 `422`，4 实例从 `964` 降至 `632`）；关闭 `misfire` 可再省去每个本地分片项的 `misfire` 检查。
   - **代价**：失效转移不再生效，重分片期间不再阻止同一分片项在两个实例上同时运行，关闭 `misfire` 后不再补跑错过的触发；业务代码必须保证幂等。
1. **将大量细碎作业合并为少量带分片的作业。**
   - **原因**：每增加一个独立作业都会增加 4 个常驻线程（依赖作业为 5 个）、一套 Quartz 调度器、一棵本地缓存与 Watch 子树以及每次触发的实例/服务器/配置检查。将调度周期与生命周期一致的小作业合并，能显著减少每作业的线程和监听开销。
   - **代价**：同一作业下的分片项共享调度周期、配置项以及暂停、禁用和重分片生命周期。分片总数 `shardingTotalCount` 也不宜远超实际并发需求，因为单次触发的调用数和事件数随 `N` 增长。
1. **将作业分散部署到更多实例上。**
   - **原因**：将不同作业拆分到不同的实例组，可以在不增加单个作业实例数 `I` 的前提下，直接降低单个 JVM 的线程数、CPU 与 GC 压力。为单个重型作业增加实例能分摊业务执行和单实例写入，但同一作业的集群总读取（`I * N`）和事件扇出（`I * 单次事件数`）会随 `I` 上升。应避免让单个作业的实例数远大于其 `shardingTotalCount`，因为未分到分片的空闲实例每次触发仍会参与协调并接收全部事件。
   - 如果使用 `label`（参见[部署指南](/cn/user-manual/operation/deploy-guide)）将作业限定在部分实例上运行，注意未带该标签但仍初始化了该作业的实例依旧保持在线并监听作业节点；不相关实例直接不实例化该作业最节省线程和监听流量。
1. **审视可选的每次触发检查与周期检查。**
   - 除非必须校验时钟偏差，否则保持 `maxTimeDiffSeconds` 为默认值 `-1`：开启后（在 ZooKeeper 上）每次触发都会写入并检查 `systemTime/current`。
   - 将 `reconcileIntervalMinutes` 设为 `0` 可以停止周期性的离线服务器扫描（该扫描会直接读取全部 `N` 个分片项的 `sharding/<i>/instance`），但 `ReconcileService` 线程本身仍会存在并每分钟唤醒一次。

## 未测量范围

本页刻意不给出生产环境的最大作业数或每秒触发上限。以下场景未在本页实测：

- **集群化注册中心**：多节点 ZooKeeper 集群（多数派写入延迟与广播扇出）、etcd 集群以及 Nacos 集群。需注意 Nacos 将单个作业的所有节点存放在同一条配置中，每次变更都会重写整条配置，高频写入还会导致 Nacos 配置历史持续增长（参见[Nacos 配置](/cn/user-manual/configuration/registry-center/nacos)）。
- **大命名空间与启停风暴**：数百或数千个作业共享同一命名空间、注册中心服务端的 Watch 数量与内存上限，以及大量实例同时启动或重启引发的连续选主与重分片高峰。
- **长稳运行与端到端延迟**：数小时或数天持续运行、混合负载下的 JVM GC 停顿、事件追踪存储（`RDB` 或 `Micrometer`）写入吞吐以及业务代码本身的执行耗时。

在确定生产容量上限前，请基于自身的目标硬件、注册中心集群与实际作业组合进行实测。
