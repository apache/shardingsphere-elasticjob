+++
title = "Connect to Zookeeper Server with SASL authentication enabled"
weight = 2
+++

## Usage

ElasticJob's `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter` can connect to Zookeeper Server with SASL authentication enabled.
The SASL mechanism allows secure communication between the client and the server, 
and ZooKeeper supports Kerberos or DIGEST-MD5 as authentication schemes.
Common scenarios are discussed below.

### DIGEST-MD5

Assuming that a single Zookeeper Server instance is deployed through Docker Engine, 
the corresponding `docker-compose.yml` content is as follows,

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

Assume that there is a file called `./jaas-server-test.conf` with the following content:

```
Server {
    org.apache.zookeeper.server.auth.DigestLoginModule required
    user_bob="bobsecret";
};
```

Assuming there is an independent Spring Boot application, 
users only need to configure SASL authentication information in the Spring Boot startup class. 
The logic is similar to the following:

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

Since version 3.9.4, the Zookeeper client does not use DIGEST-MD5 while its FIPS mode is on, and the FIPS mode is on by default.
ElasticJob uses Zookeeper client 3.9.5, so turn the FIPS mode off with the system property `zookeeper.fips-mode`, as `initSasl` does above.
Do it before the registry center is created, or pass `-Dzookeeper.fips-mode=false` when you start the application.
If it is not set, the client logs `Client will not use DIGEST-MD5 as SASL mechanism, because FIPS mode is enabled.`
and the connection to the server fails with `KeeperErrorCode = AuthFailed`.

At this time, the `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter` of ElasticJob can be initialized normally. 
The logic is similar to the following:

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

For a single JVM process, only one SASL authentication information can exist at the same time, 
because Zookeeper Client reads SASL authentication information through the JAAS mechanism.
If the current Spring Boot application needs to switch to a Zookeeper Server that uses different SASL authentication information, 
the existing SASL authentication information needs to be deregistered. 
The logic is similar to the following,

```java
import javax.security.auth.login.Configuration;

public class ExampleUtils {
    public void exitSasl() {
        Configuration.setConfiguration(null);
    }
}
```

### DIGEST-MD5 with a JAAS file

The user name and the password can also be in a JAAS file instead of in code.
The Zookeeper client reads the section named `Client`.
Assume that there is a file called `/etc/elasticjob/jaas-client.conf` with the following content:

```
Client {
    org.apache.zookeeper.server.auth.DigestLoginModule required
    username="bob"
    password="bobsecret";
};
```

Pass the path of the file with the system property `java.security.auth.login.config` when the application starts.
No other code is needed, the `ZookeeperRegistryCenter` is created as above:

```bash
java -Dzookeeper.fips-mode=false -Djava.security.auth.login.config=/etc/elasticjob/jaas-client.conf -jar my-elasticjob-app.jar
```

### GraalVM Native Image

DIGEST-MD5 works in a GraalVM Native Image the same way as on the JVM, 
with the JAAS configuration either in code or in a JAAS file.
The reachability metadata of the SASL login is part of `elasticjob-reachability-metadata`, which `elasticjob-bootstrap` depends on, 
so no extra build argument is needed.
How to build the image is described in [GraalVM Native Image](/en/user-manual/configuration/graalvm-native-image/).

Pass the system properties to the native executable when it starts, as you would to `java`.
The JAAS file has to exist on the machine that runs the executable.

```bash
./my-elasticjob-app -Dzookeeper.fips-mode=false -Djava.security.auth.login.config=/etc/elasticjob/jaas-client.conf
```

To check that it works, look at the log of the application, with the log level of `org.apache.zookeeper` at `INFO`.
When the registry center connects to the server, the log contains these two lines:

```
INFO org.apache.zookeeper.Login - Client successfully logged in.
INFO org.apache.zookeeper.client.ZooKeeperSaslClient - Client will use DIGEST-MD5 as SASL mechanism.
```

The native tests of ElasticJob cover DIGEST-MD5.
The test `ZookeeperSaslJavaTest` starts a Zookeeper Server that requires SASL authentication in a container, 
connects with the JAAS configuration in code and in a JAAS file, 
and checks that a wrong password and missing credentials are rejected.
To run the native tests, execute `./mvnw -PnativeTestInElasticJob -T1C -e clean test`.

If the connection fails, look for these messages in the log:

- `Client will not use DIGEST-MD5 as SASL mechanism, because FIPS mode is enabled.`: set `zookeeper.fips-mode` to `false`.
- `SASL config status: Will not attempt to authenticate using SASL`: the client found no `Client` section. 
Make sure that `Configuration.setConfiguration` runs before the registry center is created, or that the path of the JAAS file is right.
- `SASL configuration failed.`: the JAAS file could not be read or is wrong. The exception that is logged with it tells why.
- `the quorum member's saslToken is null`: the server did not accept the user name or the password. 
Compare them with the `user_bob` entry in the JAAS file of the server.

### Kerberos

To connect ElasticJob's `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter` to Zookeeper Server with Kerberos authentication enabled,
the process is similar to DIGEST-MD5. 
Refer to https://cwiki.apache.org/confluence/display/ZOOKEEPER/Client-Server+mutual+authentication .

There is no available Docker Image for Kerberos KDC. Users may need to start Kerberos KDC manually.
