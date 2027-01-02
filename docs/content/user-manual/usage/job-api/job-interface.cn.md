+++
title = "作业开发"
weight = 1
chapter = true
+++

ElasticJob 的作业分类基于 class 和 type 两种类型。
基于 class 的作业需要开发者自行通过实现接口的方式织入业务逻辑；
基于 type 的作业则无需编码，只需要提供相应配置即可。

基于 class 的作业接口的方法参数 `shardingContext` 包含作业配置、片和运行时信息。
可通过 `getShardingTotalCount()`, `getShardingItem()` 等方法分别获取分片总数，运行在本作业服务器的分片序列号等。

ElasticJob 目前提供 Simple、Dataflow 这两种基于 class 的作业类型，并提供 Script、HTTP 这两种基于 type 的作业类型，用户可通过实现 SPI 接口自行扩展作业类型。

## 简单作业

意为简单实现，未经任何封装的类型。需实现 SimpleJob 接口。
该接口仅提供单一方法用于覆盖，此方法将定时执行。
与Quartz原生接口相似，但提供了弹性扩缩容和分片等功能。

```java
public class MyElasticJob implements SimpleJob {
    
    @Override
    public void execute(ShardingContext context) {
        switch (context.getShardingItem()) {
            case 0: 
                // do something by sharding item 0
                break;
            case 1: 
                // do something by sharding item 1
                break;
            case 2: 
                // do something by sharding item 2
                break;
            // case n: ...
        }
    }
}
```

## 数据流作业

用于处理数据流，需实现 DataflowJob 接口。
该接口提供2个方法可供覆盖，分别用于抓取 (fetchData) 和处理 (processData) 数据。

```java
public class MyElasticJob implements DataflowJob<Foo> {
    
    @Override
    public List<Foo> fetchData(ShardingContext context) {
        switch (context.getShardingItem()) {
            case 0: 
                List<Foo> data = // get data from database by sharding item 0
                return data;
            case 1: 
                List<Foo> data = // get data from database by sharding item 1
                return data;
            case 2: 
                List<Foo> data = // get data from database by sharding item 2
                return data;
            // case n: ...
        }
    }
    
    @Override
    public void processData(ShardingContext shardingContext, List<Foo> data) {
        // process data
        // ...
    }
}
```

***

**流式处理**

可通过属性配置 `streaming.process` 开启或关闭流式处理。

如果开启流式处理，则作业只有在 fetchData 方法的返回值为 null 或集合容量为空时，才停止抓取，否则作业将一直运行下去；
如果关闭流式处理，则作业只会在每次作业执行过程中执行一次 fetchData 和 processData 方法，随即完成本次作业。

如果采用流式作业处理方式，建议 processData 在处理数据后更新其状态，避免 fetchData 再次抓取到，从而使得作业永不停止。

## 脚本作业

支持 shell，python，perl 等所有类型脚本。
可通过属性配置 `script.command.line` 配置待执行脚本，无需编码。
执行脚本路径可包含参数，参数传递完毕后，作业框架会自动追加最后一个参数为作业运行时信息。

`script.command.line` 的值按空格、制表符和换行符分割为多个单词。第一个单词是要执行的程序，其余单词是它的参数。
单引号或双引号将字符组合为一个单词，引号本身不属于该单词，例如 `sh -c "echo hello world"` 或 `sh run.sh 'a b' '"c"'`。
反斜杠是普通字符，因此不能用于转义引号。执行时不经过 shell，因此变量、通配符、管道和重定向不会被解释。如需使用，请通过 `sh -c "..."` 或脚本文件实现。

在 Windows 上，使用 `python job.py` 或 `pwsh -File job.ps1` 时，即使参数值中包含空格，脚本也能收到一个完整的分片上下文 JSON 参数。
运行 PowerShell 脚本时，请使用 `-File`。不支持 `-Command` 模式（Windows PowerShell 的默认模式），因为它会将 JSON 解析为代码。
在 Python 中可用 `json.loads(sys.argv[-1])` 读取分片上下文。引号转义仅适用于框架追加的 JSON，`script.command.line` 中配置的参数仍可能丢失内部的双引号。
Git Bash 自带的 `sh`、`bash` 和 `perl` 以及 Windows 的 `cscript` 使用不同的参数解析规则，暂不支持原样传递该 JSON。
批处理文件（`.bat` 和 `.cmd`）及 `cmd.exe` 使用不同的引号规则，仍接收原始命令文本。在批处理文件中，`%*` 包含所有参数，而 `%1` 可能只包含 JSON 中第一个逗号之前的内容。

脚本进程退出后分片项即执行完毕，即使脚本在后台启动的进程仍在运行。
脚本的标准输出和标准错误会被复制到作业实例的标准输出和标准错误；脚本退出后，作业对每个输出流最多再等待一秒。
请重定向后台进程的输出，例如 `daemon > daemon.log 2>&1 &`。否则其输出可能丢失，并且脚本退出后该进程写输出时可能因管道已关闭而被终止。

除上述 Windows 引号转义外，分片上下文按原样追加，只有一种例外：在 Windows 以外的操作系统上，如果 JVM 的默认字符集（`file.encoding`）或本地编码（`sun.jnu.encoding`）无法表示作业名称、作业参数或分片参数中的某个字符（例如语言环境（locale）为 `POSIX` 或 `C` 时），所有非 ASCII 字符都会写成 JSON 转义 `\uXXXX`。将该参数按 JSON 解析即可得到原始值。一个被转义的字符占 6 字节（表情符号等基本多文种平面以外的字符占 12 字节），而操作系统限制单个参数的长度（Linux 上为 131072 字节），因此过长的参数可能导致脚本无法启动。使用 UTF-8 语言环境可以避免转义，除非 `-Dfile.encoding` 指定的字符集缺少其中某些字符。

例如如下脚本：

```bash
#!/bin/bash
echo sharding execution context is $*
```

作业运行时将输出：

```
sharding execution context is {"jobName":"scriptElasticDemoJob","shardingTotalCount":10,"jobParameter":"","shardingItem":0,"shardingParameter":"A","fencingToken":1}
```

## HTTP作业（3.0.0-beta 提供）

可通过属性配置`http.uri`,`http.method`,`http.data`等配置待请求的http信息。
分片信息通过 `shardingContext` 请求头传递，值为仅包含 ASCII 字符的 JSON。非 ASCII 字符会转义为 `\uXXXX`，解析 JSON 即可还原原始值。

响应体仅用于日志。成功响应的 `DEBUG` 日志和失败响应的异常信息最多读取响应体的前 4096 个字符，其余部分不再读取，连接随即关闭。
未开启 `DEBUG` 时完全不读取成功响应的响应体，因此作业不会等待接口发送完响应体。接口应在发送响应前完成处理。

状态码为 `2xx` 的响应表示执行成功，其他状态码都会使作业执行失败：抛出包含状态码和响应内容的 `JobExecutionException`，
由作业的[错误处理器](/cn/user-manual/configuration/built-in-strategy/error-handler)处理。
`GET` 和 `HEAD` 请求按 `HttpURLConnection` 的行为跟随重定向，以最终响应的状态码为准。跳转到其他协议的重定向（例如从 `http` 到 `https`）不会被跟随。
其他请求方法不跟随重定向，因为跟随重定向可能把请求变为不带请求数据的 `GET`。未被跟随的 `3xx` 状态码同样会使作业执行失败，此时请直接配置最终的 URI。

```java
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.http.props.HttpJobProperties;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;

public class HttpJobMain {

    public static void main(final String[] args) {
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(new ZookeeperConfiguration("localhost:2181", "elastic-job-demo"));
        regCenter.init();
        new ScheduleJobBootstrap(regCenter, "HTTP", JobConfiguration.newBuilder("javaHttpJob", 1)
                .setProperty(HttpJobProperties.URI_KEY, "http://localhost:8080/execute")
                .setProperty(HttpJobProperties.METHOD_KEY, "POST")
                .setProperty(HttpJobProperties.DATA_KEY, "source=ejob")
                .cron("0/5 * * * * ?").shardingItemParameters("0=Beijing").build()).schedule();
    }
}
```
```java
@Controller
@Slf4j
public class HttpJobController {
    
    @RequestMapping(path = "/execute", method = RequestMethod.POST)
    public void execute(String source, @RequestHeader String shardingContext) {
        log.info("execute from source : {}, shardingContext : {}", source, shardingContext);
    }
}
```

execute接口将输出：
```
execute from source : ejob, shardingContext : {"jobName":"scriptElasticDemoJob","shardingTotalCount":3,"jobParameter":"","shardingItem":0,"shardingParameter":"Beijing","fencingToken":1}
```

## 执行超时

配置了属性 `executionTimeoutMillis` 后，分片项超过超时时间仍在执行时，执行该分片项的线程会被中断。
Java 无法强制停止线程，因此作业需要响应中断，否则作业会继续运行并占用其线程。
忽略中断的作业会继续运行。在线程返回之前，本实例上该作业的每次触发都会被错过，因此该作业在此之前不会再在本实例上运行。
详情请参见[配置手册](/cn/user-manual/configuration)。

`Thread.sleep()`、`Object.wait()`、`BlockingQueue.take()` 等阻塞操作会在线程被中断时抛出 `InterruptedException`，应让它向上抛出作业。
不会阻塞的循环应检查线程的中断标志。

```java
public class MyElasticJob implements SimpleJob {
    
    @Override
    public void execute(ShardingContext context) {
        for (Foo each : loadData(context)) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            process(each);
        }
    }
}
```

## 作业依赖

配置了 `dependsOn` 的作业不按调度运行，而是为上游作业的轮次运行。规则详见[配置](/cn/user-manual/configuration)。

因此，`execute` 可能在上游作业开始很久之后才被调用。一次调用也可能覆盖作业等待期间上游完成的多个轮次。

分片项运行失败时，这一轮不算已用过。下一次触发时，同一轮会再次运行。因此 `execute` 必须能针对同一批数据安全地再次运行。

## 防护令牌（Fencing Token）

`ShardingContext#getFencingToken()` 返回分片项的防护令牌。防护令牌是一个数字，分片项每次被重新分配给作业实例时都会增加。重新分片会重新分配作业的全部分片项，包括仍留在同一个作业实例上的分片项，但某个实例正在对它做失效转移的分片项除外：它保留原令牌，让失效转移继续进行；失效转移会把发生失效转移的分片项分配给接管它的作业实例；只有一个分片项且使用 `SINGLE_SHARDING_BALANCE` 分片策略的作业，则在一次运行结束后该分片项轮到下一个作业实例时被重新分配。分片时分配给某个作业实例的分片项，如果当前由别的作业实例持有，且没有实例正在对它做失效转移或运行它，该实例会在下一次触发时把它拿回来，这会重新分配该分片项；只有开启 `monitorExecution` 时才能知道是否有实例在运行它。例如静态分片的作业在失效转移完成、离开过的实例重新上线之后会这样。只有一个分片项且使用 `SINGLE_SHARDING_BALANCE` 分片策略的作业，只在轮转没有指向任何能运行该分片项的服务器时才这样做，例如记录下一个实例的实例离开之后。执行携带其分片项最近一次分配的令牌：运行在获得分片项时读取令牌，因错过而重新执行的执行则在开始时再次读取。分片项被重新分配之后读取到的令牌，大于重新分配之前读取到的令牌；同一次分配下的执行携带相同的令牌。不同分片项的令牌之间不可比较，因为一次分配可能只涉及部分分片项，例如失效转移。还没有被带防护令牌的 ElasticJob 版本分配过的分片项，其令牌为 `0`。脚本作业在最后一个参数的 JSON 中通过 `fencingToken` 字段获取该令牌，HTTP 作业则在 `shardingContext` 请求头的 JSON 中携带同名字段。

只有当作业的全部实例都运行带防护令牌的版本后，令牌才能保护分片项。旧版本的实例既不传递也不检查令牌，它做出的分配（例如滚动升级期间旧版本主节点的重分片）也不会增加令牌。此时 ElasticJob 在旧版本分配到的实例上运行分片项。

ElasticJob 把令牌和作业的其他数据一起保存在注册中心。这些数据被删除后（例如调用作业启动器的 `remove()` 或 `removeJobConfiguration`），同名的新作业会从 `1` 重新计数。这时需要让下游系统丢弃它为该作业保存的令牌，否则新作业的写入会被拒绝。

ElasticJob 会在启动执行前检查令牌，但无法停止已经在运行的执行。这样的执行可能在其他实例接管分片项之后仍然写入下游系统。

实例与注册中心的连接中断期间，ElasticJob 会暂停该作业。使用 etcd 时，ElasticJob 在按下文所述认定会话已丢失时才暂停该作业。该实例上正在运行的分片项继续运行。尚未开始的分片项等待连接恢复，恢复后仅当分片项仍分配给本实例时才运行；如果在等待期间关闭作业，这些分片项不会运行。应用通过 `ScheduleJobBootstrap#pause()` 暂停的作业不会在连接恢复时被恢复，它保持暂停，直到调用 `resume()`。如果在连接中断期间调用 `resume()`，作业在连接恢复后才被恢复。

如果连接中断得太久、会话可能过期，ElasticJob 会把会话视为已丢失：使用 ZooKeeper 时是在中断达到会话超时时间的四分之一时（只要服务端响应的延迟不超过会话超时时间的十二分之一，就早于服务端让会话过期），使用 Nacos 时是在达到四分之三时，使用 etcd 时是在会话租约超过该时间的四分之三没有续约成功时。此后其他实例可能接管这些分片项，因此 ElasticJob 会中断正在运行的分片项，并且不再启动等待中的分片项。进程被暂停（例如长时间 GC）的实例，要等恢复运行后才知道会话已丢失。忽略中断的作业会继续运行，见[执行超时](#执行超时)。

因此，下游系统必须自行检查，ElasticJob 无法代为完成。

- 为每个分片项（而不是整个作业）记录已接受的最大令牌；
- 拒绝令牌小于该值的写入。接受令牌相等的写入，因为同一次分配下的执行携带相同的令牌。

例如，下游系统中的表为每个分片项保存已接受的最大令牌：

1. 分片项 2 的写入携带令牌 `7`，表接受该写入，并保存 `7`。
2. 分片项 2 的一次慢执行在该分片项被接管之前启动，它携带令牌 `6` 写入。表拒绝该写入，因为 `6` 小于 `7`。
3. 步骤 1 所属分配下的另一次执行为分片项 2 写入，携带令牌 `7`。表接受该写入，因为 `7` 等于 `7`。
