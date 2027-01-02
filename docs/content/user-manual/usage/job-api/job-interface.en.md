+++
title = "Job Development"
weight = 1
chapter = true
+++

ElasticJob has two kinds of job types: Class-based job and Type-based job.
Class-based jobs require developers to weave business logic by implementing interfaces;
Type-based jobs don't need coding, just need to provide the corresponding configuration.

The method parameter `shardingContext` of the class-based job interface contains job configuration, slice and runtime information.
Through methods such as `getShardingTotalCount()`, `getShardingItem()`, user can obtain the total number of shards, the serial number of the shards running on the job server, etc.

ElasticJob provides two class-based job types which are `Simple` and `Dataflow`; and also provides a type-based job which is `Script`. Users can extend job types by implementing the SPI interface.

## Simple Job

It means simple implementation, without any encapsulation type. Need to implement `SimpleJob` interface.
This interface only provides a single method for coverage, and this method will be executed periodically.
It is similar to Quartz's native interface, but provides functions such as elastic scaling and slice.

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

## Dataflow Job

For processing data flow, need to implement `DataflowJob` interface.
This interface provides two methods for coverage, which are used to fetch (fetchData) and process (processData) data.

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

**Streaming**

Streaming can be enabled or disabled through the property `streaming.process`.

If streaming is enabled, the job will stop fetching data only when the return value of the `fetchData` method is null or the collection is empty, otherwise the job will continue to run;
If streaming is disabled, the job will execute the `fetchData` and `processData` methods only once during each job execution, and then the job will be completed immediately.

If use the streaming job to process data, it is recommended to update its status after the `processData` method being executed, to avoid being fetched again by the method `fetchData`, so that the job never stops.

## Script job

Support all types of scripts such as `shell`, `python`, `perl`.
The script to be executed can be configured through the property `script.command.line`, without coding.
The script path can contain parameters, after the parameters are passed, the job framework will automatically append the last parameter as the job runtime information.

The value of `script.command.line` is split into words by blanks, tabs and line breaks. The first word is the program to execute, and the other words are its parameters.
Single or double quotes group characters into one word and are not part of it, for example, `sh -c "echo hello world"` or `sh run.sh 'a b' '"c"'`.
A backslash is an ordinary character, so it cannot escape a quote. No shell is involved, so variables, wildcards, pipes and redirections are not interpreted. Use `sh -c "..."` or a script file for them.

On Windows, `python job.py` and `pwsh -File job.ps1` receive the sharding context as a single JSON argument, even when a value contains spaces.
For PowerShell scripts, use `-File`. The `-Command` mode (the default in Windows PowerShell) parses the JSON as code and is unsupported.
In Python, read it with `json.loads(sys.argv[-1])`. This quoting applies only to the appended JSON. Double quotes in parameters configured in `script.command.line` may still be lost.
Git Bash's `sh`, `bash` and bundled `perl`, as well as Windows `cscript`, use different argument parsing rules and are unsupported for passing the JSON intact.
Batch files (`.bat` and `.cmd`) and `cmd.exe` use different quoting rules. They still receive the original command text. In a batch file, `%*` includes all arguments, and `%1` can stop at the first comma in the JSON.

A sharding item is done when the script process has exited, even if a process which the script started in the background is still running.
The standard output and standard error of the script are copied to those of the job instance, and after the script has exited, the job waits at most one second for each of them to end.
Redirect the output of a background process, for example `daemon > daemon.log 2>&1 &`. Otherwise its output may be lost, and the process may be terminated when it writes after the script has exited, as the pipe is closed by then.

Apart from the Windows quoting described above, the sharding context is appended as it is, with one exception: on an operating system other than Windows, if the default charset (`file.encoding`) or the native encoding (`sun.jnu.encoding`) of the JVM cannot represent a character of the job name, the job parameter or the sharding parameter, for example under the `POSIX` or `C` locale, every non-ASCII character is written as a JSON escape `\uXXXX`. Parse the argument as JSON to get the original values. An escaped character takes 6 bytes (12 for a character outside the Basic Multilingual Plane, such as an emoji), and the operating system limits the length of an argument (131072 bytes on Linux), so a long parameter may make the script fail to start. A UTF-8 locale avoids the escapes, unless `-Dfile.encoding` sets a charset which lacks some of the characters.

The script example is as follows:

```bash
#!/bin/bash
echo sharding execution context is $*
```

When the job runs, it will output:

```
sharding execution context is {"jobName":"scriptElasticDemoJob","shardingTotalCount":10,"jobParameter":"","shardingItem":0,"shardingParameter":"A","fencingToken":1}
```

## HTTP job (Since 3.0.0-beta)

The http information to be requested can be configured through the properties of `http.uri`, `http.method`, `http.data`, etc.
The `shardingContext` request header contains ASCII-only JSON. Non-ASCII characters are escaped as `\uXXXX`. Parse the JSON to recover the original values.

The response body is only used for logging. At most its first 4096 characters are read, for the `DEBUG` log of a successful response or for the message of the exception of a failed one. The rest of the body is not read, and the connection is closed.
A successful response body is not read at all unless `DEBUG` is enabled, so the job does not wait for the endpoint to finish sending it. An endpoint should finish its work before it sends the response.

A response with a `2xx` status code is a success. Any other status code fails the job: a `JobExecutionException` with the status code and the response body is thrown,
so that the [error handler](/en/user-manual/configuration/built-in-strategy/error-handler) of the job handles it.
`GET` and `HEAD` requests follow redirects as `HttpURLConnection` does, and the status code of the final response counts. A redirect to another protocol, such as from `http` to `https`, is not followed.
Requests of other methods do not follow redirects, because a followed redirect may turn them into a `GET` without the request data. A `3xx` status code which is not followed fails the job too, configure the final URI in this case.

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

When the job runs, it will output:
```
execute from source : ejob, shardingContext : {"jobName":"scriptElasticDemoJob","shardingTotalCount":3,"jobParameter":"","shardingItem":0,"shardingParameter":"Beijing","fencingToken":1}
```

## Execution Timeout

If the property `executionTimeoutMillis` is configured, the thread executing a sharding item is interrupted when the sharding item is still running after the timeout.
Java cannot stop a thread forcibly, so the job has to respond to the interruption, otherwise it keeps running and occupying its thread.
Until its thread returns, every trigger of the job on this instance is missed. So a job which ignores the interruption does not run again on this instance until then.
For details, see [Configuration](/en/user-manual/configuration).

Blocking operations such as `Thread.sleep()`, `Object.wait()` and `BlockingQueue.take()` throw `InterruptedException` when the thread is interrupted. Let it propagate out of the job.
Loops that do not block should check the interrupted flag.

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

## Job Dependency

A job with `dependsOn` does not run on a schedule. It runs for the rounds of its upstream jobs. See [Configuration](/en/user-manual/configuration) for the rules.

So `execute` can be called long after the upstream jobs started. One call can also cover several rounds that the upstream jobs completed while your job waited.

If a sharding item fails, its round is not used up. The same round runs again at the next trigger. So `execute` must be safe to run again for the same data.

## Fencing Token

`ShardingContext#getFencingToken()` returns the fencing token of a sharding item. The token is a number which grows each time the sharding item is assigned to a job instance again. Resharding assigns all the sharding items of the job again, also the ones which stay on the same job instance. It leaves out a sharding item which an instance is failing over, so that the failover goes on with its token. Failover assigns the sharding item which fails over to the job instance which takes it over. For a job with a single sharding item and the `SINGLE_SHARDING_BALANCE` sharding strategy, the item is assigned again when it moves on to the next job instance after a run. A job instance also takes back a sharding item which the sharding has assigned to it at its next fire, if another job instance holds the item and none is failing it over or running it, which assigns the item again. Whether one is running it is only known with `monitorExecution`. This happens, for example, once a failover has completed on a job with static sharding and the instance which was away is back. A job with a single sharding item and the `SINGLE_SHARDING_BALANCE` sharding strategy does so only when its rotation names no server which can run the item, for example after the instance which recorded the next one has left. An execution carries the token of the latest assignment of its sharding item. A run reads the token when it gets its sharding items, and a misfired execution reads it again when it starts. A token read after the sharding item was assigned again is larger than one read before that, and executions under the same assignment carry the same token. The tokens of different sharding items are not comparable, as an assignment may concern some of the sharding items only, as a failover does. The token is 0 for a sharding item which no version of ElasticJob with fencing tokens has assigned yet. A script job gets the token as the field `fencingToken` of the JSON in its last argument, and an HTTP job sends the same field in the JSON of its `shardingContext` header.

The tokens protect a sharding item only once all the instances of the job run a version which has them. An instance of an older version neither passes nor checks tokens, and an assignment which it makes, such as the resharding of an older leader during a rolling upgrade, does not increase the token. ElasticJob then runs the sharding item on the instance which the older version has assigned it to.

ElasticJob keeps the tokens with the data of the job in the registry center. After that data is removed, for example by `remove()` of a job bootstrap or by `removeJobConfiguration`, the tokens of a job which is set up with the same name start from 1 again. Make the downstream system forget the tokens which it has kept for the job then, or it rejects the writes of the new job.

ElasticJob checks the token before it starts an execution. It cannot stop an execution which is already running. Such an execution can still write after another instance has taken over its sharding item.

While an instance has lost its connection to the registry center, ElasticJob pauses the job. With etcd, ElasticJob pauses the job only once it treats the session as lost, as described below. The sharding items which are running on that instance keep running. The ones which have not started wait for the connection, and then run only if they are still assigned to the instance. They are not run if the job is shut down while they wait. A job which the application has paused with `ScheduleJobBootstrap#pause()` is not resumed when the connection is restored, it stays paused until `resume()` is called. When `resume()` is called while the connection is lost, the job is resumed once the connection is restored.

If the connection stays interrupted for so long that the session may expire, ElasticJob treats the session as lost: with ZooKeeper after a quarter of the session timeout, which is before the server can expire the session unless its responses arrive more than a twelfth of the session timeout late, with Nacos after three quarters of it, and with etcd once the session lease has not been renewed for three quarters of it. Another instance may take the sharding items over then, so ElasticJob interrupts the running ones and does not start the waiting ones. An instance which is paused, for example by a long garbage collection, learns of the loss only once it runs again. A job which ignores the interruption keeps running, see [Execution Timeout](#execution-timeout).

So the downstream system must do the check itself. ElasticJob cannot do it for you.

- Keep the largest token the downstream system has accepted for each sharding item, not for the job.
- Reject any write whose token is smaller than that. Accept a write whose token is equal, because executions under the same assignment carry the same token.

For example, a table keeps the largest token it has accepted for each sharding item:

1. A write for item 2 carries token 7. The table accepts it and keeps 7.
2. A slow execution of item 2 started before the item was taken over. It writes with token 6. The table rejects it, because 6 is smaller than 7.
3. Another execution of the assignment of step 1 writes for item 2 with token 7. The table accepts it, because 7 is equal to 7.
