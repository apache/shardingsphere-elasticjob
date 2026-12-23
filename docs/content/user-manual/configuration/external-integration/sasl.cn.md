+++
title = "连接至开启 SASL 鉴权的 Zookeeper Server"
weight = 2
+++

## 使用方式

ElasticJob 的 `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter` 能正常连接至开启 SASL 鉴权的 Zookeeper Server。
SASL 机制允许在客户端和服务器之间实现安全通信，而 ZooKeeper 支持 Kerberos 或 DIGEST-MD5 作为身份验证方案。
下文讨论常见情景。

### DIGEST-MD5

假设通过 Docker Engine 部署单个 Zookeeper Server 实例，对应的 `docker-compose.yml` 内容如下，

```yaml
services:
  zookeeper-test:
    image: zookeeper:3.9.5
    volumes:
      - ./jaas-server-test.conf:/jaas-test.conf
    environment:
      JVMFLAGS: "-Djava.security.auth.login.config=/jaas-test.conf"
      ZOO_CFG_EXTRA: "authProvider.1=org.apache.zookeeper.server.auth.SASLAuthenticationProvider sessionRequireClientSASLAuth=true"
    ports:
      - "2181:2181"
```

假设存在文件为 `./jaas-server-test.conf`，内容如下，

```
Server {
    org.apache.zookeeper.server.auth.DigestLoginModule required
    user_bob="bobsecret";
};
```

假设存在独立的 Spring Boot 应用，只需要在 Spring Boot 的启动类配置 SASL 的鉴权信息。逻辑类似如下，

```java
import javax.security.auth.login.AppConfigurationEntry;
import javax.security.auth.login.Configuration;
import java.util.HashMap;
import java.util.Map;

public class ExampleUtils {
    public void initSasl() {
        System.setProperty("zookeeper.fips-mode", "false");
        Configuration configuration = new Configuration() {
            @Override
            public AppConfigurationEntry[] getAppConfigurationEntry(final String name) {
                Map<String, String> conf = new HashMap<>();
                conf.put("username", "bob");
                conf.put("password", "bobsecret");
                AppConfigurationEntry[] entries = new AppConfigurationEntry[1];
                entries[0] = new AppConfigurationEntry(
                        "org.apache.zookeeper.server.auth.DigestLoginModule",
                        AppConfigurationEntry.LoginModuleControlFlag.REQUIRED,
                        conf);
                return entries;
            }
        };
        Configuration.setConfiguration(configuration);
    }
}
```

自 3.9.4 版本起，Zookeeper 客户端在 FIPS 模式开启时不会使用 DIGEST-MD5，而 FIPS 模式默认是开启的。
ElasticJob 使用的是 Zookeeper 客户端 3.9.5，因此需要通过系统属性 `zookeeper.fips-mode` 关闭 FIPS 模式，上面的 `initSasl` 已经这样做了。
请在创建注册中心之前设置它，也可以在启动应用时传入 `-Dzookeeper.fips-mode=false`。
如果没有设置，客户端会输出 `Client will not use DIGEST-MD5 as SASL mechanism, because FIPS mode is enabled.`，
连接服务器会以 `KeeperErrorCode = AuthFailed` 失败。

此时可正常初始化 ElasticJob 的 `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter`。逻辑类似如下，

```java
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperConfiguration;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;

public class ExampleUtils {
    public CoordinatorRegistryCenter initElasticJob() {
        ZookeeperConfiguration zookeeperConfiguration = new ZookeeperConfiguration("127.0.0.1:2181", "test-namespace");
        CoordinatorRegistryCenter regCenter = new ZookeeperRegistryCenter(zookeeperConfiguration);
        regCenter.init();
        return regCenter;
    }
}
```

对于单个 JVM 进程，同一时间只能存在单个 SASL 鉴权信息，因为 Zookeeper Client 通过 JAAS 机制读取 SASL 鉴权信息。
若当前 Spring Boot 应用需切换到使用不同 SASL 鉴权信息的 Zookeeper Server，则需要注销已有的 SASL 鉴权信息。逻辑类似如下，

```java
import javax.security.auth.login.Configuration;

public class ExampleUtils {
    public void exitSasl() {
        Configuration.setConfiguration(null);
    }
}
```

### 使用 JAAS 文件的 DIGEST-MD5

用户名和密码也可以不写在代码中，而是放在 JAAS 文件里。Zookeeper 客户端读取名为 `Client` 的配置段。
假设存在文件 `/etc/elasticjob/jaas-client.conf`，内容如下，

```
Client {
    org.apache.zookeeper.server.auth.DigestLoginModule required
    username="bob"
    password="bobsecret";
};
```

启动应用时，通过系统属性 `java.security.auth.login.config` 传入该文件的路径即可。
无需其他代码，`ZookeeperRegistryCenter` 的创建方式与上文相同，

```bash
java -Dzookeeper.fips-mode=false -Djava.security.auth.login.config=/etc/elasticjob/jaas-client.conf -jar my-elasticjob-app.jar
```

### GraalVM Native Image

DIGEST-MD5 在 GraalVM Native Image 下的用法与在 JVM 下相同，JAAS 配置既可以写在代码中，也可以放在 JAAS 文件里。
SASL 登录所需的 reachability metadata 已包含在 `elasticjob-reachability-metadata` 中，而 `elasticjob-bootstrap` 依赖了它，
因此无需额外的构建参数。
构建镜像的方式请参见 [GraalVM Native Image](/cn/user-manual/configuration/graalvm-native-image/)。

启动 native 可执行文件时，像给 `java` 传参一样传入系统属性。JAAS 文件必须存在于运行该可执行文件的机器上。

```bash
./my-elasticjob-app -Dzookeeper.fips-mode=false -Djava.security.auth.login.config=/etc/elasticjob/jaas-client.conf
```

可通过应用日志确认是否生效，需将 `org.apache.zookeeper` 的日志级别设为 `INFO`。
注册中心连接 Zookeeper Server 时，日志中会出现如下两行，

```
INFO org.apache.zookeeper.Login - Client successfully logged in.
INFO org.apache.zookeeper.client.ZooKeeperSaslClient - Client will use DIGEST-MD5 as SASL mechanism.
```

ElasticJob 的 native 测试覆盖了 DIGEST-MD5。
测试 `ZookeeperSaslJavaTest` 在容器中启动要求 SASL 鉴权的 Zookeeper Server，
分别以代码中的 JAAS 配置和 JAAS 文件连接，并检查错误密码和缺失凭据会被拒绝。
可执行 `./mvnw -PnativeTestInElasticJob -T1C -e clean test` 运行 native 测试。

如果连接失败，请在日志中查找如下信息：

- `Client will not use DIGEST-MD5 as SASL mechanism, because FIPS mode is enabled.`：将 `zookeeper.fips-mode` 设为 `false`。
- `SASL config status: Will not attempt to authenticate using SASL`：客户端没有找到 `Client` 配置段。
请确认 `Configuration.setConfiguration` 在创建注册中心之前执行，或者 JAAS 文件的路径正确。
- `SASL configuration failed.`：JAAS 文件无法读取或内容有误，随它一起输出的异常会说明原因。
- `the quorum member's saslToken is null`：服务器不接受该用户名或密码。
请将它们与服务器 JAAS 文件中的 `user_bob` 条目对照。

### Kerberos

要使 ElasticJob 的 `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter` 连接至开启 Kerberos 鉴权的 Zookeeper Server，
流程类似于 DIGEST-MD5。以 https://cwiki.apache.org/confluence/display/ZOOKEEPER/Client-Server+mutual+authentication 为准。

Kerberos KDC 不存在可用的 Docker Image，用户可能需要手动启动 Kerberos KDC。
