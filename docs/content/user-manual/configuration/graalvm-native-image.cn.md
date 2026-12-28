+++
title = "GraalVM Native Image"
weight = 6
chapter = true
+++

## 背景信息

ElasticJob 已在 GraalVM Native Image 下完成可用性验证。

构建包含 `org.apache.shardingsphere.elasticjob:elasticjob-bootstrap:${elasticjob.version}` 的 Maven 依赖的 GraalVM Native Image，
你需要借助于 GraalVM Native Build Tools。
GraalVM Native Build Tools 提供了 Maven Plugin 和 Gradle Plugin 来简化 GraalVM CE 的 `native-image` 命令行工具的长篇大论的 shell 命令。

ElasticJob 要求在如下或更高版本的 `GraalVM CE` 完成构建 GraalVM Native Image。使用者可通过 `SDKMAN!` 快速切换 JDK。这同理
适用于 https://sdkman.io/jdks#graal ， https://sdkman.io/jdks#nik 和 https://sdkman.io/jdks#mandrel 等 `GraalVM CE` 的下游发行版。

- GraalVM CE For JDK 25.0.2，对应于 SDKMAN! 的 `25.0.2-graalce`

用户依然可以使用 SDKMAN! 上的 `21.0.2-graalce` 等旧版本的 GraalVM CE 来构建 ElasticJob 的 GraalVM Native Image 产物。
ElasticJob 不为已停止维护的 GraalVM CE 版本设置 CI。

## 使用 ElasticJob 的 Java API

### Maven 生态

使用者需要主动使用 GraalVM Reachability Metadata 中央仓库。
如下配置可供参考，以配置项目额外的 Maven Profiles，以 GraalVM Native Build Tools 的文档为准。

当应用的 classpath 同时包含 Nacos 客户端和 Logback 时，`grpc-netty-shaded` 使用的 shaded Netty 类会在镜像构建期
初始化 Logback logger，构建将以 `ch.qos.logback.classic.Logger was found in the image heap` 失败。
请通过构建参数 `--initialize-at-run-time=io.grpc.netty.shaded.io.netty` 将整棵 shaded Netty 树推迟到运行时初始化。

`native-maven-plugin` 1.1.14 捆绑的 metadata 仓库将 `io.netty:netty-common` 和 `io.netty:netty-transport` 的
latest metadata 标记为 Netty `5.0.0.Alpha2`。将该 metadata 应用于 Netty 4.1.x 会导致 gRPC 客户端在协议协商阶段挂起，
因此需要通过 `metadataRepository` 将这些构件以及 `io.netty:netty-codec` 固定到最后一个 Netty 4.x metadata。

```xml
<project>
    <dependencies>
        <dependency>
            <groupId>org.apache.shardingsphere.elasticjob</groupId>
            <artifactId>elasticjob-bootstrap</artifactId>
            <version>${elasticjob.version}</version>
        </dependency>
    </dependencies>
    
    <build>
        <plugins>
            <plugin>
                <groupId>org.graalvm.buildtools</groupId>
                <artifactId>native-maven-plugin</artifactId>
                <version>1.1.14</version>
                <extensions>true</extensions>
                <configuration>
                    <buildArgs>
                        <arg>--initialize-at-run-time=io.grpc.netty.shaded.io.netty</arg>
                    </buildArgs>
                    <metadataRepository>
                        <enabled>true</enabled>
                        <dependencies>
                            <dependency>
                                <groupId>io.netty</groupId>
                                <artifactId>netty-common</artifactId>
                                <metadataVersion>4.1.115.Final</metadataVersion>
                            </dependency>
                            <dependency>
                                <groupId>io.netty</groupId>
                                <artifactId>netty-transport</artifactId>
                                <metadataVersion>4.1.115.Final</metadataVersion>
                            </dependency>
                            <dependency>
                                <groupId>io.netty</groupId>
                                <artifactId>netty-codec</artifactId>
                                <metadataVersion>4.1.42.Final</metadataVersion>
                            </dependency>
                        </dependencies>
                    </metadataRepository>
                </configuration>
                <executions>
                    <execution>
                        <id>build-native</id>
                        <goals>
                            <goal>compile-no-fork</goal>
                        </goals>
                        <phase>package</phase>
                    </execution>
                    <execution>
                        <id>test-native</id>
                        <goals>
                            <goal>test</goal>
                        </goals>
                        <phase>test</phase>
                    </execution>
                </executions>
            </plugin>
        </plugins>
    </build>
</project>
```

### Gradle 生态

使用者需要主动使用 GraalVM Reachability Metadata 中央仓库。
如下配置可供参考，以配置项目额外的 Gradle Tasks，以 GraalVM Native Build Tools 的文档为准。
由于 https://github.com/gradle/gradle/issues/17559 的限制，用户需要通过 Maven 依赖的形式引入 Metadata Repository 的 JSON 文件。
参考 https://github.com/graalvm/native-build-tools/issues/572 。

当应用的 classpath 同时包含 Nacos 客户端和 Logback 时，请通过构建参数
`--initialize-at-run-time=io.grpc.netty.shaded.io.netty` 将 shaded Netty 树推迟到运行时初始化。
当启用插件的 metadata 仓库检索而不是捆绑的 ZIP 文件时，请通过 `moduleToConfigVersion` 固定 Netty metadata 版本，
避免将 Netty `5.0.0.Alpha2` 的 metadata 应用于 Netty 4.1.x。

```groovy
plugins {
   id 'org.graalvm.buildtools.native' version '1.1.14'
}

dependencies {
   implementation 'org.apache.shardingsphere.elasticjob:elasticjob-bootstrap:${elasticjob.version}'
   implementation(group: 'org.graalvm.buildtools', name: 'graalvm-reachability-metadata', version: '1.1.14', classifier: 'repository', ext: 'zip')
}

graalvmNative {
   binaries.all {
       buildArgs.add('--initialize-at-run-time=io.grpc.netty.shaded.io.netty')
   }
   metadataRepository {
        enabled.set(false)
        // 当启用 metadata 仓库检索时，请固定 Netty metadata 版本：
        // moduleToConfigVersion.put("io.netty:netty-common", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-transport", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-codec", "4.1.42.Final")
   }
}
```

## 使用 ElasticJob 的 Spring Boot Starter

### Maven 生态

使用者需要主动使用 GraalVM Reachability Metadata 中央仓库。
如下配置可供参考，以配置项目额外的 Maven Profiles，以 GraalVM Native Build Tools 的文档为准。
与“使用 ElasticJob 的 Java API”一节同理，`buildArgs` 与 `metadataRepository` 配置是必需的。

```xml
<project>
    <dependencies>
        <dependency>
            <groupId>org.apache.shardingsphere.elasticjob</groupId>
            <artifactId>elasticjob-spring-boot-starter</artifactId>
            <version>${elasticjob.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
            <version>3.5.16</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <version>3.5.16</version>
            <scope>test</scope>
        </dependency>
    </dependencies>
    
    <build>
        <plugins>
            <plugin>
                <groupId>org.graalvm.buildtools</groupId>
                <artifactId>native-maven-plugin</artifactId>
                <version>1.1.14</version>
                <extensions>true</extensions>
                <configuration>
                    <buildArgs>
                        <arg>--initialize-at-run-time=io.grpc.netty.shaded.io.netty</arg>
                    </buildArgs>
                    <metadataRepository>
                        <enabled>true</enabled>
                        <dependencies>
                            <dependency>
                                <groupId>io.netty</groupId>
                                <artifactId>netty-common</artifactId>
                                <metadataVersion>4.1.115.Final</metadataVersion>
                            </dependency>
                            <dependency>
                                <groupId>io.netty</groupId>
                                <artifactId>netty-transport</artifactId>
                                <metadataVersion>4.1.115.Final</metadataVersion>
                            </dependency>
                            <dependency>
                                <groupId>io.netty</groupId>
                                <artifactId>netty-codec</artifactId>
                                <metadataVersion>4.1.42.Final</metadataVersion>
                            </dependency>
                        </dependencies>
                    </metadataRepository>
                </configuration>
                <executions>
                    <execution>
                        <id>build-native</id>
                        <goals>
                            <goal>compile-no-fork</goal>
                        </goals>
                        <phase>package</phase>
                    </execution>
                    <execution>
                        <id>test-native</id>
                        <goals>
                            <goal>test</goal>
                        </goals>
                        <phase>test</phase>
                    </execution>
                </executions>
            </plugin>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <version>3.5.16</version>
                <executions>
                    <execution>
                        <id>process-test-aot</id>
                        <goals>
                            <goal>process-test-aot</goal>
                        </goals>
                    </execution>
                </executions>
            </plugin>
        </plugins>
    </build>
</project>
```

### Gradle 生态

使用者需要主动使用 GraalVM Reachability Metadata 中央仓库。
如下配置可供参考，以配置项目额外的 Gradle Tasks，以 GraalVM Native Build Tools 的文档为准。
由于 https://github.com/gradle/gradle/issues/17559 的限制，用户需要通过 Maven 依赖的形式引入 Metadata Repository 的 JSON 文件。
参考 https://github.com/graalvm/native-build-tools/issues/572 。
`buildArgs` 与 `moduleToConfigVersion` 配置与“使用 ElasticJob 的 Java API”一节同理，是必需的。

```groovy
plugins {
    id 'org.springframework.boot' version '3.5.16'
    id 'io.spring.dependency-management' version '1.1.7'
    id 'org.graalvm.buildtools.native' version '1.1.14'
}

dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-web'
    testImplementation 'org.springframework.boot:spring-boot-starter-test'
    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
    implementation 'org.apache.shardingsphere.elasticjob:elasticjob-spring-boot-starter:${elasticjob.version}'
    implementation(group: 'org.graalvm.buildtools', name: 'graalvm-reachability-metadata', version: '1.1.14', classifier: 'repository', ext: 'zip')
}

graalvmNative {
   binaries.all {
       buildArgs.add('--initialize-at-run-time=io.grpc.netty.shaded.io.netty')
   }
   metadataRepository {
        enabled.set(false)
        // 当启用 metadata 仓库检索时，请固定 Netty metadata 版本：
        // moduleToConfigVersion.put("io.netty:netty-common", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-transport", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-codec", "4.1.42.Final")
   }
}
```

## 对于 sbt 等不被 GraalVM Native Build Tools 支持的构建工具

此类需求需要在 https://github.com/graalvm/native-build-tools 打开额外的 issue 并提供对应构建工具的 Plugin 实现。

## 使用限制

1. 使用者依然需要在 `src/main/resources/META-INF/native-image` 文件夹或 `src/test/resources/META-INF/native-image` 文件夹配置独立文件的 GraalVM Reachability Metadata。
使用者可通过 GraalVM Native Build Tools 的 GraalVM Tracing Agent 来快速采集 GraalVM Reachability Metadata。

2. 对于在 Linux 系统下执行 `elasticJobType` 为 `SCRIPT` 的 `org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap`，
若 `script.command.line` 设置为构建 GraalVM Native Image 时， 私有项目的 classpath 下的某个 `.sh` 文件在 GraalVM Native Image 下的相对路径，
则此 `.sh` 文件至少提前设置 `rwxr-xr-x` 的 POSIX 文件权限。
因为 `com.oracle.svm.core.jdk.resources.NativeImageResourceFileSystem` 显然不支持 `java.nio.file.attribute.PosixFileAttributeView`。
长话短说，用户应该避免在作业内包含类似如下的逻辑，

```java
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;

public class ExampleUtils {
    public void setPosixFilePermissions() throws IOException {
        URL resource = ExampleUtils.class.getResource("/script/demo.sh");
        assert resource != null;
        Path path = Paths.get(resource.getPath());
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}
```

3. `企业微信通知策略`，`钉钉通知策略`，`邮件通知策略`尚未在 GraalVM Native Image 下可用。

4. ElasticJob 的 Spring 命名空间集成模块 `org.apache.shardingsphere.elasticjob:elasticjob-spring-namespace` 已有 native 测试覆盖注册中心标签 `elasticjob:memory`、`elasticjob:etcd`、`elasticjob:nacos` 和 `elasticjob:zookeeper`、作业扫描 `elasticjob:job-scanner`、快照导出 `elasticjob:snapshot`，以及 RDB 事件追踪 `elasticjob:rdb-tracing`。通过 `elasticjob:job` 和 `job-ref` 定义的一次性作业、定时作业和非流式数据流作业，以及 `job-type` 为 `SCRIPT` 和 `HTTP` 的脚本作业和 HTTP 作业，也已有 native 测试覆盖。`job-type` 为通过 SPI 注册的自定义类型化作业执行器的作业，也已有 native 测试覆盖。测试中的自定义执行器拥有公有无参构造器，无需额外的 reachability 元数据即可在 native 构建中运行。

5. `job-type` 为 `HTTP` 的作业通过 `java.net.HttpURLConnection` 访问 `http` 地址，因此 GraalVM Native Image 构建时需要启用 `http` URL 协议，例如使用 `--enable-url-protocols=http`。

6. `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter` 可以连接至开启 DIGEST-MD5 SASL 鉴权的 Zookeeper Server，JAAS 配置既可以写在代码中，也可以放在 JAAS 文件里，且已有 native 测试覆盖。所需的 reachability metadata 已包含在 `elasticjob-reachability-metadata` 中，无需额外的构建参数。启动 native 可执行文件时请传入 `-Dzookeeper.fips-mode=false`；若 JAAS 配置放在文件里，还需传入 `-Djava.security.auth.login.config=<JAAS 文件的路径>`。详情请参见[连接至开启 SASL 鉴权的 Zookeeper Server](/cn/user-manual/configuration/external-integration/sasl/)。

## 贡献 GraalVM Reachability Metadata

ElasticJob 对在 GraalVM Native Image 下的可用性的验证，是通过 GraalVM Native Build Tools 的 Maven Plugin 子项目来完成的。
通过在 JVM 下运行单元测试，为单元测试打上 `junit-platform-unique-ids*` 标签，此后构建为 GraalVM Native Image 进行 nativeTest 来测试
在 GraalVM Native Image 下的单元测试覆盖率。请贡献者不要使用 `io.kotest:kotest-runner-junit5-jvm:5.5.4` 等在 `test listener` mode 下
failed to discover tests 的测试库。

ElasticJob 定义了 `elasticjob-test-native` 的 Maven Module 用于为 native Test 提供小型的单元测试子集，
此单元测试子集避免了使用 Mockito 等 native Test 下无法使用的第三方库。

ElasticJob 定义了 `nativeTestInElasticJob` 的 Maven Profile 用于为 `elasticjob-test-native` 模块执行 nativeTest 。
该 Profile 同时为 `elasticjob-test-native-without-script-executor` 模块执行 nativeTest，该模块的原生镜像不含脚本执行器，
用于验证 HTTP 作业类型不依赖脚本执行器。`generateMetadata` Profile 不会用该模块生成 GraalVM Reachability Metadata。

假设贡献者处于新的 Ubuntu 22.04.4 LTS 实例下，其可通过如下 bash 命令通过 SDKMAN! 管理 JDK 和工具链，
并为 `elasticjob-test-native` 和 `elasticjob-test-native-without-script-executor` 子模块执行 nativeTest。

贡献者必须安装 Docker Engine 以执行 `testcontainers-java` 相关的单元测试。

```bash
sudo apt install unzip zip curl sed -y
curl -s "https://get.sdkman.io" | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk install java 25.0.2-graalce
sdk use java 25.0.2-graalce
sudo apt-get install build-essential zlib1g-dev -y

git clone git@github.com:apache/shardingsphere-elasticjob.git
cd ./shardingsphere-elasticjob/
./mvnw -PnativeTestInElasticJob -T1C -e clean test
```

当贡献者发现缺少与 ElasticJob 无关的第三方库的 GraalVM Reachability Metadata 时，应当在
https://github.com/oracle/graalvm-reachability-metadata 打开新的 issue， 并提交包含依赖的第三方库缺失的 GraalVM Reachability
Metadata 的 PR。ElasticJob 在 `elasticjob-reachability-metadata` 子模块主动托管了部分第三方库的 GraalVM Reachability Metadata。

如果 nativeTest 执行失败， 应为单元测试生成初步的 GraalVM Reachability Metadata，
并手动调整 `elasticjob-reachability-metadata` 子模块的 classpath 的 `META-INF/native-image/org.apache.shardingsphere.elasticjob/elasticjob-reachability-metadata/` 文件夹下的内容以修复 nativeTest。
如有需要，请使用 `org.junit.jupiter.api.condition.DisabledInNativeImage` 注解或 `org.graalvm.nativeimage.imagecode` 的
System Property 屏蔽部分单元测试在 GraalVM Native Image 下运行。

ElasticJob 定义了 `generateMetadata` 的 Maven Profile 用于在 GraalVM JIT Compiler 下携带 GraalVM Tracing Agent 执行单元测试，
并在 `elasticjob-reachability-metadata` 子模块的 classpath 的 `META-INF/native-image/org.apache.shardingsphere.elasticjob/generated-reachability-metadata/` 文件夹下，
生成或覆盖已有的 GraalVM Reachability Metadata 文件。可通过如下 bash 命令简单处理此流程。
贡献者仍可能需要手动调整具体的 JSON 条目，并适时调整 Maven Profile 和 GraalVM Tracing Agent 的 Filter 链。
针对 `elasticjob-reachability-metadata` 子模块，
手动增删改动的 JSON 条目应位于 `META-INF/native-image/org.apache.shardingsphere.elasticjob/elasticjob-reachability-metadata/` 文件夹下，
而 `META-INF/native-image/org.apache.shardingsphere.elasticjob/generated-reachability-metadata/` 中的条目仅应由 `generateMetadata` 的 Maven Profile 生成。

以下命令仅为 `elasticjob-test-native` 生成 Conditional 形态的 GraalVM Reachability Metadata 的一个举例。
生成的 GraalVM Reachability Metadata 位于 `elasticjob-reachability-metadata` 子模块下。
末尾的 `native:metadata-copy` 目标为可选项，省略后仅携带 GraalVM Tracing Agent 执行单元测试，不生成 Metadata 文件。

对于测试类和测试文件独立使用的 GraalVM Reachability Metadata，贡献者应该放置到 `elasticjob-test-native` 子模块的 classpath 的
`META-INF/native-image/elasticjob-test-native-test-metadata/` 下。

```bash
git clone git@github.com:apache/shardingsphere-elasticjob.git
cd ./shardingsphere-elasticjob/
# 仅携带 GraalVM Tracing Agent 执行单元测试
./mvnw -PgenerateMetadata -e -T1C clean test
# 生成或覆盖 Conditional 形态的 GraalVM Reachability Metadata
./mvnw -PgenerateMetadata -e -T1C clean test native:metadata-copy
```
