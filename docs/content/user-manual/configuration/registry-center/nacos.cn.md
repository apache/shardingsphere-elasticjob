+++
title = "Nacos 配置"
since = "3.0.6"
weight = 3
+++

Nacos 是一个动态服务发现、配置和服务管理平台，ElasticJob 支持使用 Nacos 3.x 作为注册中心。

每个作业的所有节点保存在一条 Nacos 配置中，`dataId` 为 `elasticjob.job.` 加上 Base64URL 编码的作业名，另有一条 `elasticjob.jobs` 记录作业名。 Nacos 限制单条配置的大小（`maxContent`），因此一个作业的所有节点总大小受此限制。
ElasticJob 的 namespace 映射为 Nacos 配置的 group。
节点变化以 CAS 方式发布整条配置，同一作业的多个操作可以一次完成。
每次变化都会重写这条配置，因此 Nacos 的配置历史会随作业执行增长，执行间隔很短的作业建议关闭 `monitorExecution`。

> 需要 `com.alibaba.nacos:nacos-client:3.2.4`（下面的构件会自动引入）。

## Maven 依赖

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-registry-center-nacos</artifactId>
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

Spring Boot 默认使用 `zookeeper`，请显式设置 `elasticjob.reg-center.type=nacos`。
生命周期 API 根据连接字符串的前缀选择注册中心。etcd 使用 `http://` 或 `https://`，Nacos 使用 `nacos://`，内存注册中心使用 `memory://`。
不带协议前缀的地址会选择 ZooKeeper，排除该依赖后会报错 `No registry center creator found for connect string`。

## 配置项

### 可配置属性

| 属性名            | 类型     | 缺省值   | 描述                                  |
|----------------|:-------|:------|:------------------------------------|
| serverLists    | String |       | Nacos 服务器地址列表                     |
| namespace      | String |       | ElasticJob 命名空间，映射为 Nacos 配置 group |
| tenant         | String |       | Nacos 租户（命名空间 ID），为空表示 `public`    |
| username       | String |       | 认证用户名                               |
| password       | String |       | 认证密码                                |
| timeoutMs      | long   | 3000  | 配置操作超时毫秒数                          |
| sessionTimeoutMilliseconds | long | 30000 | 会话超时毫秒数，会话消失超过该时间后其临时节点被删除 |

### 核心配置项说明

**serverLists:**

包括 IP 地址和端口号，多个地址用逗号分隔，如：`127.0.0.1:8848,127.0.0.2:8848`。
`nacos://` 前缀可选，会被自动去除，因此 `nacos://127.0.0.1:8848` 与 `127.0.0.1:8848` 均可。
通过 `RegistryCenterFactory`（SPI）创建时必须带 `nacos://` 前缀，以便选中 Nacos 实现：
`RegistryCenterFactory.createCoordinatorRegistryCenter("nacos://127.0.0.1:8848", "elasticjob", null)`。

**namespace:**

ElasticJob 命名空间，映射为 Nacos 配置 group，用于隔离不同的作业集群。建议使用有意义的名称，如：`elasticjob`。
Nacos 限制配置分组的字符：客户端接受字母、数字、`_`、`-`、`.` 和 `:`，
服务端的参数校验（缺省开启）接受相同的字符，但字母和数字仅限 ASCII，且最多 128 个字符。
如果 Nacos 报告非法参数（例如命名空间或 `tenant`），`init()` 会立即失败，异常信息包含 Nacos 给出的原因。

**tenant:**

Nacos 租户（命名空间 ID），用于隔离开发、测试、生产等不同环境，为空表示 `public`。
注意它与 ElasticJob 的 `namespace` 不同，后者映射为 Nacos 配置 group。

**username 和 password:**

Nacos 认证信息，也可以作为 `RegistryCenterFactory` 的 `digest` 参数（`username:password`）传入，用户名在第一个冒号处结束。没有密码的 digest 会被忽略。
此前的 3.0.6 快照版本会忽略包含冒号的密码，但末尾的冒号除外：它们曾被静默丢弃，现在是密码的一部分。
请删除不属于密码的末尾冒号，例如 `user:pw:` 此前用 `pw` 认证，现在发送 `pw:`。

**注意事项与限制：**

- Nacos 没有临时配置，每个注册中心实例在服务 `elasticjob-session` 注册一个临时实例作为会话，临时节点归属写入它的会话，实例关闭时删除。
  会话消失超过 `sessionTimeoutMilliseconds` 后，同一作业的其他实例删除它的临时节点；作业的实例全部下线时，由下一个启动的实例删除。
  实例的客户端连续判定服务端不可达（或状态查询一直没有应答）达到该时间的四分之三时，实例把自己的会话视为已丢失。只要客户端发现服务端不可达的时间，比服务端判定客户端断开晚不超过该时间的四分之一减去实例自身的检查延迟，就早于其他实例删除它的临时节点。实例每隔 1 秒检查一次，每次检查最长等状态查询 1 秒，断连时正在访问注册中心的检查还要等请求超时，所以这个延迟可达数秒。
  因此 Nacos 需要开启服务发现功能，账号需要有注册实例的权限。
- 选主为 JVM 本地锁，多节点部署下仅保证每个 JVM 内同一时间只有一个线程执行回调。

## 注册中心时间

Nacos 没有返回服务器时间的 API，因此注册中心时间取自服务器 HTTP 响应的 `Date` 头，精度约为一秒。
只有开启了 `maxTimeDiffSeconds` 检查的作业才会发起该请求，且请求无需认证。
`serverLists` 中的地址会被依次访问，每个地址的超时时间为 `timeoutMs`；如果所有地址都无法提供时间，作业将启动失败。
Nacos 前的代理可能自行设置该响应头，此时比较的是代理的时间。
此前的 3.0.6 快照版本返回作业服务器的本机时间，因此该检查总是通过。

## 使用示例

### Java API

```java
import org.apache.shardingsphere.elasticjob.reg.nacos.NacosConfiguration;
import org.apache.shardingsphere.elasticjob.reg.nacos.NacosRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class NacosRegistryCenterExample {
    
    public static void main(String[] args) {
        NacosConfiguration nacosConfig = new NacosConfiguration("nacos://127.0.0.1:8848", "elasticjob");
        nacosConfig.setUsername("nacos");
        nacosConfig.setPassword("nacos");
        nacosConfig.setTimeoutMs(3000L);
        nacosConfig.setSessionTimeoutMilliseconds(30000L);
        
        CoordinatorRegistryCenter registryCenter = new NacosRegistryCenter(nacosConfig);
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
    type: nacos
    server-lists: nacos://127.0.0.1:8848,127.0.0.2:8848
    namespace: elasticjob
    tenant: ""
    username: nacos
    password: nacos
    timeout-ms: 3000
    session-timeout-milliseconds: 30000
```

### Spring Namespace

```xml
<elasticjob:nacos id="regCenter" 
    server-lists="nacos://127.0.0.1:8848,127.0.0.2:8848" 
    namespace="elasticjob"
    tenant=""
    username="nacos"
    password="nacos"
    timeout-ms="3000"
    session-timeout-milliseconds="30000" />
```

### RegistryCenterFactory（SPI）

```java
import org.apache.shardingsphere.elasticjob.lifecycle.internal.reg.RegistryCenterFactory;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;

public class NacosFactoryExample {
    
    public static void main(String[] args) {
        CoordinatorRegistryCenter registryCenter = RegistryCenterFactory.createCoordinatorRegistryCenter("nacos://127.0.0.1:8848", "elasticjob", null);
        
        // 使用注册中心...
    }
}
```
