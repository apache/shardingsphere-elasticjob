+++
title = "ZooKeeper Configuration"
weight = 1
+++

Apache ZooKeeper is the default and most mature registry center implementation for ElasticJob.

## Maven Dependency

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-registry-center-zookeeper-curator</artifactId>
    <version>${elasticjob.version}</version>
</dependency>
```

## Configuration

### Configuration Properties

| Name                          | Data Type | Default Value | Description                                              |
|-------------------------------|:----------|:--------------|:---------------------------------------------------------|
| serverLists                   | String    |               | ZooKeeper server IP list                                 |
| namespace                     | String    |               | ZooKeeper namespace                                      |
| baseSleepTimeMilliseconds     | int       | 1000          | The initial value of milliseconds for the retry interval |
| maxSleepTimeMilliseconds      | int       | 3000          | The maximum value of milliseconds for the retry interval |
| maxRetries                    | int       | 3             | Maximum number of retries                                |
| sessionTimeoutMilliseconds    | int       | 0           | Session timeout in milliseconds, `0` means the Curator default |
| connectionTimeoutMilliseconds | int       | 0           | Connection timeout in milliseconds, `0` means the Curator default |
| digest                        | String    | no need       | Permission token to connect to ZooKeeper                 |
| ensembleTracker               | boolean   | true          | Whether to watch ensemble configuration changes          |

### Core Configuration Description

**serverLists:**

Include IP and port, multiple addresses are separated by commas, such as: `host1:2181,host2:2181`

**namespace:**

ZooKeeper namespace for isolating different job clusters. It is recommended to use meaningful names, such as: `elasticjob`

**maxSleepTimeMilliseconds, maxRetries and connectionTimeoutMilliseconds:**

`init()` waits for the connection for `maxSleepTimeMilliseconds` multiplied by `maxRetries`, but at least for the connection timeout,
which is 15 seconds by default. So `init()` also connects with `maxRetries` set to `0`, which means that Curator does not retry.

**digest:**

ZooKeeper authentication information, format is `username:password`. If ZooKeeper has SASL authentication enabled, you can use this configuration.

**ensembleTracker:**

Allows configuring whether to watch ensemble configuration changes. This configuration is used to solve the problem when connecting to ZooKeeper clusters via Virtual IPs or load balancers.

In environments like Kubernetes, Pods may restart at any time and Pod IPs will change. If using HA enabled Zookeeper clusters, the Zookeeper Client may return unresolvable URLs during Ensemble Tracking, causing connection failures.
Setting this configuration to `false` allows Curator to always connect to ZooKeeper via the service cluster IP.

> Reference: [Issue #2072](https://github.com/apache/shardingsphere-elasticjob/issues/2072) - Build CuratorFrameworkFactory supports an option to skip Ensemble tracking

### Session

- While the connection to ZooKeeper is interrupted, ElasticJob pauses the jobs of the instance, and their running sharding items keep running.
- A job which shuts down while the connection is interrupted stops waiting to become the leader or to take over a failed sharding item, so that the shutdown can complete.
- A job which shuts down while the connection is interrupted stops waiting for a leader latch, so that the shutdown can complete. What it would have done while holding the latch is skipped.
- The session counts as lost once the connection has been interrupted for a quarter of the session timeout, which is before the server can expire it unless its responses arrive more than a twelfth of the session timeout late, or when ZooKeeper reports that it has expired.
  The registry center then notifies its connection state listeners of `LOST`, and ElasticJob interrupts the running sharding items.
- Once the connection is re-established, the registry center notifies `RECONNECTED`, and ElasticJob registers the instance again and resumes the jobs.

A thread which is waiting for a leader latch when the registry center is closed gets a `RegException`, as does `executeInLeader` on a closed registry center.

## Usage Examples

### Java API

```java
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class ZookeeperRegistryCenterExample {
    
    public static void main(String[] args) {
        ZookeeperConfiguration zkConfig = new ZookeeperConfiguration("host1:2181,host2:2181", "elasticjob");
        zkConfig.setBaseSleepTimeMilliseconds(1000);
        zkConfig.setMaxSleepTimeMilliseconds(3000);
        zkConfig.setMaxRetries(3);
        zkConfig.setSessionTimeoutMilliseconds(60000);
        zkConfig.setConnectionTimeoutMilliseconds(15000);
        zkConfig.setDigest("username:password");
        zkConfig.setEnsembleTracker(true);
        
        CoordinatorRegistryCenter registryCenter = new ZookeeperRegistryCenter(zkConfig);
        registryCenter.init();
        
        // Use registry center...
        
        registryCenter.close();
    }
}
```

### Spring Boot Starter

```yaml
elasticjob:
  reg-center:
    type: zookeeper
    server-lists: host1:2181,host2:2181
    namespace: elasticjob
    base-sleep-time-milliseconds: 1000
    max-sleep-time-milliseconds: 3000
    max-retries: 3
    session-timeout-milliseconds: 60000
    connection-timeout-milliseconds: 15000
    digest: username:password
    ensemble-tracker: true
```

### Spring Namespace

```xml
<elasticjob:zookeeper id="regCenter" 
    server-lists="host1:2181,host2:2181" 
    namespace="elasticjob"
    base-sleep-time-milliseconds="1000"
    max-sleep-time-milliseconds="3000"
    max-retries="3"
    session-timeout-milliseconds="60000"
    connection-timeout-milliseconds="15000"
    digest="username:password"
    ensemble-tracker="true" />
```
