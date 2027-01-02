+++
title = "etcd Configuration"
since = "3.0.6"
weight = 2
+++

etcd is a distributed key-value store system. ElasticJob supports using etcd3 as a registry center.

## Maven Dependency

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-registry-center-etcd</artifactId>
    <version>${elasticjob.version}</version>
</dependency>
```

## Without ZooKeeper

Keep the registry center dependency above. To omit Curator and ZooKeeper, exclude the default provider on every dependency path to `elasticjob-bootstrap`, including through `elasticjob-lifecycle` if used.
Apply the matching example to each dependency you already use.

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-bootstrap</artifactId>
    <version>${elasticjob.version}</version>
    <exclusions>
        <exclusion>
            <groupId>org.apache.shardingsphere.elasticjob</groupId>
            <artifactId>elasticjob-registry-center-zookeeper-curator</artifactId>
        </exclusion>
    </exclusions>
</dependency>
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-spring-boot-starter</artifactId>
    <version>${elasticjob.version}</version>
    <exclusions>
        <exclusion>
            <groupId>org.apache.shardingsphere.elasticjob</groupId>
            <artifactId>elasticjob-registry-center-zookeeper-curator</artifactId>
        </exclusion>
    </exclusions>
</dependency>
```

Gradle (Groovy)

```groovy
implementation("org.apache.shardingsphere.elasticjob:elasticjob-bootstrap:${elasticjobVersion}") {
    exclude group: 'org.apache.shardingsphere.elasticjob', module: 'elasticjob-registry-center-zookeeper-curator'
}
implementation("org.apache.shardingsphere.elasticjob:elasticjob-spring-boot-starter:${elasticjobVersion}") {
    exclude group: 'org.apache.shardingsphere.elasticjob', module: 'elasticjob-registry-center-zookeeper-curator'
}
```

Spring Boot defaults to `zookeeper`. Set `elasticjob.reg-center.type=etcd` explicitly.
The lifecycle API selects the registry center by the prefix of the connect string. Use `http://` or `https://` for etcd, `nacos://` for Nacos and `memory://` for memory.
A bare address selects ZooKeeper and fails with `No registry center creator found for connect string` after the exclusion.

## Configuration

### Configuration Properties

| Name                          | Data Type | Default Value | Description                                              |
|-------------------------------|:----------|:--------------|:---------------------------------------------------------|
| serverLists                   | String    |               | etcd server IP list                                      |
| namespace                     | String    |               | etcd namespace                                           |
| connectionTimeoutMilliseconds | long      | 5000          | Connection and request timeout in milliseconds, see below |
| sessionTimeoutMilliseconds    | long      | 30000         | Session timeout in milliseconds, see below               |
| username                      | String    |               | Authentication username                                  |
| password                      | String    |               | Authentication password                                  |
| ssl                           | boolean   | false         | Whether to use TLS, see below                            |
| authority                     | String    |               | Authority header for HTTP/2                              |

### Core Configuration Description

**serverLists:**

Include IP and port, multiple addresses are separated by commas, protocol prefix is required, such as: `http://host1:2379,http://host2:2379`

**connectionTimeoutMilliseconds:**

The time to wait for a connection, and for the answer to a request.
A request which etcd does not answer in this time is cancelled and ignored, like a request of the ZooKeeper registry center which loses its connection:
a write may be lost, and a read returns no data.
The client retries a request which etcd answers as unavailable twice, so such a request can take about three times as long.
The wait for a leader latch is not limited.

**namespace:**

etcd namespace for isolating different job clusters. It is recommended to use meaningful names, such as: `elasticjob`

The keys are stored below `/` followed by the namespace, for example `/elasticjob/myJob/config`, so an etcd role needs the permission of this prefix.
Slashes at the start and the end of the namespace are ignored, and an empty namespace adds no prefix.
Earlier 3.0.6 snapshots ignored the namespace and stored the keys without a prefix. Keys stored that way are not read any more:
stop all instances of a job before upgrading, as old and new instances do not see each other, and move the data which has to be kept, such as a configuration changed at runtime, below the prefix.

**sessionTimeoutMilliseconds:**

The registry center holds a lease of this TTL, called the session lease, and keeps it alive until the registry center is closed.
Ephemeral nodes, such as the instance nodes and the leader node of a job, are attached to the session lease,
so they live as long as the session, like the ephemeral nodes of a ZooKeeper session.
A shorter timeout detects a crashed instance sooner, a longer timeout tolerates a longer network interruption.
The TTL of an etcd lease is in whole seconds, so the value is rounded up to seconds, and etcd raises a TTL shorter than its minimum, which is 2 seconds by default.
The Spring Boot Starter property `session-timeout-milliseconds` is shared with ZooKeeper, where `0` means the default of the registry center.

**username and password:**

etcd authentication information. If etcd has authentication enabled, you need to configure both username and password.
They can also be passed as the `digest` argument (`username:password`) of `RegistryCenterFactory`, where the user name ends at the first colon.
A digest without a password is ignored.
Earlier 3.0.6 snapshots ignored a password containing a colon, except trailing colons, which were silently dropped and are now part of the password.
`init()` fails if etcd does not accept the credentials which are sent now, which includes an etcd with authentication disabled.
Remove trailing colons which do not belong to the password, for example `user:pw:` authenticated with `pw` before and sends `pw:` now.

**ssl:**

The registry center connects with TLS if `ssl` is `true` or an address of `serverLists` starts with `https://`, and then it does so for all addresses.
The certificate of etcd is verified with the trust store of the JVM, and has to contain the host of the address, or `authority` if it is set.
To trust a private CA, import it into a trust store and start the JVM with `-Djavax.net.ssl.trustStore` and `-Djavax.net.ssl.trustStorePassword`.
Client certificates cannot be configured.
Earlier 3.0.6 snapshots ignored `ssl` and always connected in clear text, so set `ssl` to `false` and use `http://` addresses for an etcd which does not serve TLS.

**authority:**

HTTP/2 authority header, used for some special network environment configurations.

### Failed Requests

A request which etcd rejects, for example because of a missing permission, a request which is too large or a database which has exceeded its quota,
fails with a `RegException`.
A request which fails because of the connection to etcd is ignored, as by the ZooKeeper registry center: a write is lost, and a read returns no data.
So is a request with the session lease after the lease is lost.
Earlier 3.0.6 snapshots ignored every failed request, so grant the registry center the permissions of its whole namespace before upgrading.

### Session

- `init()` grants the session lease, and fails if etcd cannot be reached within `connectionTimeoutMilliseconds`.
- The session lease is renewed in the background. An interruption shorter than the session timeout does not affect the ephemeral nodes.
- The session also asks etcd about its lease every second, so a lease which is revoked while etcd is reachable is found within about a second, and handled like an expired one described below.
- A job does not notice an interruption which is shorter than the session timeout. A session timeout close to the minimum of etcd, about 2 seconds, makes the session sensitive to short hiccups.
- `close()` revokes the session lease, so the ephemeral nodes disappear immediately instead of after the session timeout.
- If the process dies, etcd removes the ephemeral nodes of the session after the session timeout.
- If the registry center cannot reach etcd for longer than the session timeout, the session lease expires and etcd removes the ephemeral nodes of the session.
  The registry center notifies its connection state listeners of `LOST` when etcd no longer knows the lease, and already once the lease has not been kept alive for three quarters of its TTL, which is before it can expire unless the responses of the renewals are delayed by more than a quarter of the TTL minus the interval of this check, which is at most a second.
  It notifies `RECONNECTED` once the lease is kept alive again, or, if the lease is lost, once it has granted a new session lease, retrying until etcd is reachable.
  ElasticJob pauses the jobs of the instance and interrupts their running sharding items on `LOST`, and registers the instance again and resumes the jobs on `RECONNECTED`.
- A job which shuts down after `LOST` and before `RECONNECTED` stops waiting to become the leader or to take over a failed sharding item, so that the shutdown can complete.
- A leader latch, which is used by the leader election, the failover and the distributed-once job listeners, is held by a lease of its own with the same TTL.
  The lease is renewed while the latch is held, so the latch is not released while a task takes longer than the session timeout.
  A thread which is waiting for a latch when the registry center is closed gets a `RegException`.

## Watches

etcd ends a watch for good, for example if it has compacted the history since the last event of the watched keys while the connection was interrupted.
The registry center then reads the keys again, reports the keys which have been added, changed and removed since the listener last heard of them,
and creates the watch again. Changes which have been reverted meanwhile are not reported.

## Registry Center Time

etcd has no API which returns its time, so the registry center time is the local time of the job server.
The `maxTimeDiffSeconds` check of a job therefore always passes with this registry center, and does not detect a wrong clock.
Synchronize the clocks of the job servers by other means, such as NTP.

## Sequential Keys

The number which `persistSequential` and `persistEphemeralSequential` append to a key is derived from the revision of etcd.
It is unique and increases across instances and restarts, but the numbers are not consecutive, and the first one below a key is not 1.

## Usage Examples

### Java API

```java
import org.apache.shardingsphere.elasticjob.reg.etcd.EtcdConfiguration;
import org.apache.shardingsphere.elasticjob.reg.etcd.EtcdRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class EtcdRegistryCenterExample {
    
    public static void main(String[] args) {
        EtcdConfiguration etcdConfig = new EtcdConfiguration("http://host1:2379,http://host2:2379", "elasticjob");
        etcdConfig.setConnectionTimeoutMilliseconds(5000);
        etcdConfig.setSessionTimeoutMilliseconds(30000);
        etcdConfig.setUsername("root");
        etcdConfig.setPassword("password");
        
        CoordinatorRegistryCenter registryCenter = new EtcdRegistryCenter(etcdConfig);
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
    type: etcd
    server-lists: https://host1:2379,https://host2:2379
    namespace: elasticjob
    connection-timeout-milliseconds: 5000
    session-timeout-milliseconds: 30000
    username: root
    password: password
    ssl: true
    authority: host1:2379
```

### Spring Namespace

```xml
<elasticjob:etcd id="regCenter" 
    server-lists="https://host1:2379,https://host2:2379" 
    namespace="elasticjob"
    connection-timeout-milliseconds="5000"
    session-timeout-milliseconds="30000"
    username="root"
    password="password"
    ssl="true"
    authority="host1:2379" />
```
