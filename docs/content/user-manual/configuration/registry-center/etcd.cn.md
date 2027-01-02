+++
title = "etcd 配置"
since = "3.0.6"
weight = 2
+++

etcd 是一个分布式键值存储系统，ElasticJob 支持使用 etcd3 作为注册中心。

## Maven 依赖

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-registry-center-etcd</artifactId>
    <version>${elasticjob.version}</version>
</dependency>
```

## 不使用 ZooKeeper

保留上面的注册中心依赖。若要移除 Curator 和 ZooKeeper，需在每条引入 `elasticjob-bootstrap` 的依赖路径上排除默认实现，包括通过 `elasticjob-lifecycle` 引入的路径。
请按项目已有的依赖选用下面的示例。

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

Spring Boot 默认使用 `zookeeper`，请显式设置 `elasticjob.reg-center.type=etcd`。
生命周期 API 根据连接字符串的前缀选择注册中心。etcd 使用 `http://` 或 `https://`，Nacos 使用 `nacos://`，内存注册中心使用 `memory://`。
不带协议前缀的地址会选择 ZooKeeper，排除该依赖后会报错 `No registry center creator found for connect string`。

## 配置项

### 可配置属性

| 属性名                           | 类型     | 缺省值   | 描述                  |
|-------------------------------|:-------|:------|:--------------------|
| serverLists                   | String |       | 连接 etcd 服务器的列表 |
| namespace                     | String |       | etcd 的命名空间     |
| connectionTimeoutMilliseconds | long   | 5000  | 连接超时毫秒数             |
| sessionTimeoutMilliseconds    | long   | 30000 | 会话超时毫秒数，详见下文         |
| username                      | String |       | 认证用户名  |
| password                      | String |       | 认证密码  |
| ssl                           | boolean | false | 是否使用 TLS，详见下文 |
| authority                     | String |       | HTTP/2 的 authority 头  |

### 核心配置项说明

**serverLists:**

包括 IP 地址和端口号，多个地址用逗号分隔，需要包含协议前缀，如: `http://host1:2379,http://host2:2379`

**connectionTimeoutMilliseconds：**

等待连接以及等待请求响应的时间。
etcd 在该时间内没有响应的请求会被取消并忽略，与 ZooKeeper 注册中心丢失连接时的请求一致：写入可能丢失，读取不返回数据。
客户端会对 etcd 返回不可用的请求重试两次，因此这类请求可能耗时约三倍。
等待 leader 闩的时间不受限制。

**namespace:**

etcd 的命名空间，用于隔离不同的作业集群。建议使用有意义的名称，如: `elasticjob`

键存储在 `/` 加命名空间的前缀之下，例如 `/elasticjob/myJob/config`，因此 etcd 角色需要拥有该前缀的权限。
命名空间首尾的斜杠会被忽略，命名空间为空时不添加前缀。
此前的 3.0.6 快照版本忽略命名空间，存储键时不带前缀。以这种方式存储的键不会再被读取：
由于新旧实例看不到彼此，升级前请停止作业的所有实例，并将需要保留的数据（例如运行时修改过的配置）移动到该前缀之下。

**sessionTimeoutMilliseconds:**

注册中心持有一个 TTL 为该值的租约，称为会话租约，并在注册中心关闭之前持续为它续约。
作业的实例节点、主节点等临时节点都挂在会话租约上，因此和 ZooKeeper 的会话一样，临时节点的生命周期与会话相同。
超时时间越短，越早发现崩溃的实例；超时时间越长，越能容忍更长时间的网络中断。
etcd 租约的 TTL 以秒为单位，因此该值会向上取整到秒；短于 etcd 最小值（缺省为 2 秒）的 TTL 会被 etcd 提升到最小值。
Spring Boot Starter 的 `session-timeout-milliseconds` 属性与 ZooKeeper 共用，其中 `0` 表示使用注册中心的缺省值。

**username 和 password:**

etcd 的认证信息。如果 etcd 启用了认证，需要配置用户名和密码。
也可以作为 `RegistryCenterFactory` 的 `digest` 参数（`username:password`）传入，用户名在第一个冒号处结束。
没有密码的 digest 会被忽略。
此前的 3.0.6 快照版本会忽略包含冒号的密码，但末尾的冒号除外：它们曾被静默丢弃，现在是密码的一部分。
当 etcd 不接受现在发送的凭据时 `init()` 会失败，未启用认证的 etcd 也是如此。
请删除不属于密码的末尾冒号，例如 `user:pw:` 此前用 `pw` 认证，现在发送 `pw:`。

**ssl:**

当 `ssl` 为 `true` 或 `serverLists` 中有地址以 `https://` 开头时，注册中心使用 TLS 连接，且对所有地址生效。
etcd 的证书使用 JVM 的信任库校验，证书中需要包含所连接地址的主机名，设置了 `authority` 时则需要包含 `authority`。
如需信任私有 CA，请将其导入信任库，并使用 `-Djavax.net.ssl.trustStore` 和 `-Djavax.net.ssl.trustStorePassword` 启动 JVM。
不支持配置客户端证书。
此前的 3.0.6 快照版本忽略 `ssl`，总是使用明文连接，因此对不提供 TLS 服务的 etcd，请将 `ssl` 设为 `false` 并使用 `http://` 地址。

**authority:**

HTTP/2 的 authority 头，用于某些特殊的网络环境配置。

### 请求失败

被 etcd 拒绝的请求会抛出 `RegException`，例如缺少权限、请求过大或数据库超出配额。
因与 etcd 的连接问题而失败的请求会被忽略，与 ZooKeeper 注册中心一致：写入丢失，读取不返回数据。
租约丢失后使用会话租约的请求同样会被忽略。
早期的 3.0.6 快照版本忽略所有失败的请求，因此升级前请为注册中心授予整个命名空间的权限。

### 会话

- `init()` 会申请会话租约；如果在 `connectionTimeoutMilliseconds` 内无法连接 etcd，则初始化失败。
- 会话租约在后台持续续约。短于会话超时时间的中断不会影响临时节点。
- 会话还会每秒向 etcd 查询一次自己的租约，因此在 etcd 可连接时被撤销的租约，大约一秒内就会被发现，处理方式与下文的租约过期相同。
- 短于会话超时时间的中断，作业不会感知到。会话超时时间接近 etcd 的最小值（约 2 秒）时，会话容易受到短暂抖动的影响。
- `close()` 会撤销会话租约，临时节点会立即消失，而不是等到会话超时。
- 如果进程崩溃，etcd 会在会话超时时间之后删除该会话的临时节点。
- 如果注册中心与 etcd 的连接中断超过会话超时时间，会话租约会过期，etcd 会删除该会话的临时节点。
  当 etcd 已不认识该租约时，注册中心会通知连接状态监听器 `LOST`；租约超过其 TTL 的四分之三没有续约成功时（只要续约响应的延迟不超过 TTL 的四分之一减去检查间隔（最长 1 秒），就早于租约过期），就会提前通知 `LOST`。
  租约重新续约成功后，或租约已丢失、重新申请到会话租约后（直到 etcd 可连接为止），再通知 `RECONNECTED`。
  ElasticJob 在 `LOST` 时暂停该实例的作业并中断正在运行的分片项，在 `RECONNECTED` 时重新注册实例并恢复作业。
- 在 `LOST` 之后、`RECONNECTED` 之前关闭的作业不再等待成为主节点，也不再等待接管失效的分片项，使关闭过程能够完成。
- 主节点选举、失效转移和分布式单次执行监听器所使用的 Leader 锁，由独立的、TTL 相同的租约持有。
  该租约在持有锁期间持续续约，因此任务执行时间超过会话超时时间时，锁也不会被释放。
  注册中心关闭时仍在等待闩的线程会收到 `RegException`。

## 监听

etcd 可能彻底结束一个监听，例如在连接中断期间，被监听键最后一次事件之后的历史已被压缩。
此时注册中心会重新读取这些键，向监听器报告自其上次获知以来新增、修改和删除的键，然后重新创建监听。期间已被还原的变更不会被报告。

## 注册中心时间

etcd 没有返回其时间的 API，因此注册中心时间即作业服务器的本机时间。
所以使用该注册中心时，作业的 `maxTimeDiffSeconds` 检查总是通过，无法发现错误的时钟。
请通过 NTP 等其他方式同步各作业服务器的时钟。

## 顺序节点

`persistSequential` 和 `persistEphemeralSequential` 追加到键后的序号由 etcd 的 revision 推导。
该序号在不同实例之间以及重启前后唯一且递增，但并不连续，某个键下的第一个序号也不是 1。

## 使用示例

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
        
        // 使用注册中心...
        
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
