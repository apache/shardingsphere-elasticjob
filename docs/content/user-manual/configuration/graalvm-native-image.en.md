+++
title = "GraalVM Native Image"
weight = 6
chapter = true
+++

## Background information

ElasticJob has been verified for availability under GraalVM Native Image.

To build a GraalVM Native Image with the Maven dependency `org.apache.shardingsphere.elasticjob:elasticjob-bootstrap:${elasticjob.version}`,
you need to use GraalVM Native Build Tools.

GraalVM Native Build Tools provides Maven Plugin and Gradle Plugin to simplify the long-winded shell commands of GraalVM CE's `native-image` command line tool.

ElasticJob requires the following or higher versions of `GraalVM CE` to build the GraalVM Native Image. Users can quickly switch JDKs through `SDKMAN!`. 
This also applies to downstream distributions of `GraalVM CE` such as https://sdkman.io/jdks#graal, https://sdkman.io/jdks#nik and https://sdkman.io/jdks#mandrel.

- GraalVM CE For JDK 25.0.2, corresponding to `25.0.2-graalce` of SDKMAN!

Users can still use old versions of GraalVM CE such as `21.0.2-graalce` on SDKMAN! to build ElasticJob's GraalVM Native Image product.
ElasticJob does not set CI for GraalVM CE versions that have stopped maintenance.

## Using ElasticJob's Java API

### Maven Ecosystem

Users need to actively use the GraalVM Reachability Metadata Central Repository.
The following configuration is for reference. To configure additional Maven Profiles for the project, 
refer to the documentation of GraalVM Native Build Tools.

When the application classpath contains both the Nacos client and Logback, the shaded Netty classes used by
`grpc-netty-shaded` initialize Logback loggers during the image build and the build fails with
`ch.qos.logback.classic.Logger was found in the image heap`. Pass
`--initialize-at-run-time=io.grpc.netty.shaded.io.netty` as a build argument to defer the whole shaded
Netty tree to run time.

The metadata repository bundled with `native-maven-plugin` 1.1.14 marks the Netty `5.0.0.Alpha2` metadata as the
latest one for `io.netty:netty-common` and `io.netty:netty-transport`. Applying that metadata to Netty 4.1.x makes
the gRPC client hang during protocol negotiation, so pin these artifacts, as well as `io.netty:netty-codec`,
to the last Netty 4.x metadata through `metadataRepository`.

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

### Gradle Ecosystem

Users need to actively use the GraalVM Reachability Metadata Central Repository.
The following configuration is for reference. To configure additional Gradle Tasks for the project, refer to the documentation of GraalVM Native Build Tools.
Due to the limitations of https://github.com/gradle/gradle/issues/17559, users need to introduce the Metadata Repository JSON file in the form of Maven dependencies.
Refer to https://github.com/graalvm/native-build-tools/issues/572.

When the application classpath contains both the Nacos client and Logback, add
`--initialize-at-run-time=io.grpc.netty.shaded.io.netty` to the build arguments to defer the shaded Netty tree
to run time. When the metadata repository search of the plugin is enabled instead of the bundled ZIP file, pin
the Netty metadata versions through `moduleToConfigVersion` so that the Netty `5.0.0.Alpha2` metadata is not
applied to Netty 4.1.x.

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
        // When the metadata repository search is enabled instead, pin the Netty metadata versions:
        // moduleToConfigVersion.put("io.netty:netty-common", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-transport", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-codec", "4.1.42.Final")
   }
}
```

## Using ElasticJob's Spring Boot Starter

### Maven Ecosystem

Users need to actively use the GraalVM Reachability Metadata Central Repository.
The following configuration is for reference. 
To configure additional Maven Profiles for the project, refer to the documentation of GraalVM Native Build Tools.
The `buildArgs` and `metadataRepository` configuration is required for the same reasons as described in the
"Using ElasticJob's Java API" section.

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

### Gradle Ecosystem

Users need to actively use the GraalVM Reachability Metadata Central Repository.
The following configuration is for reference. To configure additional Gradle Tasks for the project, refer to the documentation of GraalVM Native Build Tools.
Due to the limitations of https://github.com/gradle/gradle/issues/17559, users need to introduce the Metadata Repository JSON file in the form of Maven dependencies.
Refer to https://github.com/graalvm/native-build-tools/issues/572 .
The `buildArgs` and `moduleToConfigVersion` configuration is required for the same reasons as described in the
"Using ElasticJob's Java API" section.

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
        // When the metadata repository search is enabled instead, pin the Netty metadata versions:
        // moduleToConfigVersion.put("io.netty:netty-common", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-transport", "4.1.115.Final")
        // moduleToConfigVersion.put("io.netty:netty-codec", "4.1.42.Final")
    }
}
```

## For build tools such as sbt that are not supported by GraalVM Native Build Tools

Such requirements require opening additional issues at https://github.com/graalvm/native-build-tools and providing plugin implementations for the corresponding build tools.

## Usage restrictions

1. Users still need to configure GraalVM Reachability Metadata in separate files in the `src/main/resources/META-INF/native-image` folder or the `src/test/resources/META-INF/native-image` folder.
Users can quickly collect GraalVM Reachability Metadata through the GraalVM Tracing Agent of GraalVM Native Build Tools.

2. For `org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap` with `elasticJobType` as `SCRIPT` under Linux, 
if `script.command.line` is set to the relative path of a `.sh` file in the private project's classpath under the GraalVM Native Image when building the GraalVM Native Image, 
then the `.sh` file must at least have the POSIX file permission of `rwxr-xr-x` set in advance. 
This is because `com.oracle.svm.core.jdk.resources.NativeImageResourceFileSystem` obviously does not support `java.nio.file.attribute.PosixFileAttributeView`.
Long story short, users should avoid including logic like the following in their jobs,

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

3. `WeCom Notification Policy`, `DingTalk Notification Policy`, and `Email Notification Policy` are not yet available under GraalVM Native Image.

4. The Spring namespace integration module `org.apache.shardingsphere.elasticjob:elasticjob-spring-namespace` is covered by native tests for the registry center tags `elasticjob:memory`, `elasticjob:etcd`, `elasticjob:nacos` and `elasticjob:zookeeper`, for the job scanner `elasticjob:job-scanner`, for the snapshot `elasticjob:snapshot`, and for RDB tracing with `elasticjob:rdb-tracing`. Jobs defined by `elasticjob:job` are covered for one-off, scheduled and non-streaming dataflow jobs with `job-ref`, and for script jobs and HTTP jobs with `job-type` as `SCRIPT` and `HTTP`. Jobs with a custom `job-type`, which is a typed job item executor registered through SPI, are covered by native tests as well. The custom executor in the tests has a public no-argument constructor and needs no additional reachability metadata to run in the native image build.

5. Jobs defined by `elasticjob:job` with `job-type` as `HTTP` connect to `http` URIs with `java.net.HttpURLConnection`, so the GraalVM Native Image build must enable the `http` URL protocol, for example with `--enable-url-protocols=http`.

6. `org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter` connects to a Zookeeper Server with DIGEST-MD5 SASL authentication enabled, with the JAAS configuration set in code or in a JAAS file, and native tests cover it. The reachability metadata for it is part of `elasticjob-reachability-metadata`, so no build argument is needed. When the native executable starts, pass `-Dzookeeper.fips-mode=false`, and `-Djava.security.auth.login.config=<path of the JAAS file>` if the JAAS configuration is in a file. See [Connect to Zookeeper Server with SASL authentication enabled](/en/user-manual/configuration/external-integration/sasl/) for the details.

## Contribute GraalVM Reachability Metadata

ElasticJob's usability verification under GraalVM Native Image is done by the Maven Plugin subproject of GraalVM Native Build Tools.

Unit test coverage under GraalVM Native Image is tested by running unit tests under JVM, 
tagging unit tests with `junit-platform-unique-ids*`, and then building GraalVM Native Image for nativeTest. 
Contributors are requested not to use test libraries such as `io.kotest:kotest-runner-junit5-jvm:5.5.4` that failed to discover tests in `test listener` mode.

ElasticJob defines the `elasticjob-test-native` Maven Module to provide a small subset of unit tests for native Test,
which avoids the use of third-party libraries such as Mockito that cannot be used under native Test.

ElasticJob defines the `nativeTestInElasticJob` Maven profile to execute nativeTest for the `elasticjob-test-native` module.
The profile also executes nativeTest for the `elasticjob-test-native-without-script-executor` module, whose native image has no script executor,
to verify that the HTTP job type does not depend on it. The `generateMetadata` profile does not generate GraalVM Reachability Metadata from this module.

Assuming the contributor is on a fresh Ubuntu 22.04.4 LTS instance, he can use SDKMAN! to manage JDK and toolchains with the following bash command,
and execute nativeTest for the `elasticjob-test-native` and `elasticjob-test-native-without-script-executor` submodules.

Contributors must install Docker Engine to execute the `testcontainers-java` related unit tests.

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

When contributors find that GraalVM Reachability Metadata for third-party libraries not related to ElasticJob is missing, 
they should open a new issue at https://github.com/oracle/graalvm-reachability-metadata, 
and submit a PR with missing GraalVM Reachability Metadata for dependent third-party libraries. 
ElasticJob proactively hosts GraalVM Reachability Metadata for some third-party libraries in the `elasticjob-reachability-metadata` submodule.

If nativeTest fails, generate preliminary GraalVM Reachability Metadata for unit tests, 
and manually adjust the contents of the `META-INF/native-image/org.apache.shardingsphere.elasticjob/elasticjob-reachability-metadata/` folder in the classpath of the `elasticjob-reachability-metadata` submodule to fix nativeTest.
If necessary, 
use the `org.junit.jupiter.api.condition.DisabledInNativeImage` annotation or the `org.graalvm.nativeimage.imagecode` System Property to shield some unit tests from running under the GraalVM Native Image.

ElasticJob defines the `generateMetadata` Maven Profile to execute unit tests with the GraalVM Tracing Agent under the GraalVM JIT Compiler,
and generates or overwrites the existing GraalVM Reachability Metadata file in the `META-INF/native-image/org.apache.shardingsphere.elasticjob/generated-reachability-metadata/` folder in the classpath of the `elasticjob-reachability-metadata` submodule. 
This process can be easily handled by the following bash command. 
Contributors may still need to manually adjust specific JSON entries and adjust the filter chain of the Maven Profile and GraalVM Tracing Agent as appropriate. 
For the `elasticjob-reachability-metadata` submodule,
manually added, deleted, and modified JSON entries should be located in the `META-INF/native-image/org.apache.shardingsphere.elasticjob/elasticjob-reachability-metadata/` folder,
while the entries in `META-INF/native-image/org.apache.shardingsphere.elasticjob/generated-reachability-metadata/` should only be generated by the `generateMetadata` Maven Profile.

The following command is just an example of generating Conditional GraalVM Reachability Metadata for `elasticjob-test-native`.
The generated GraalVM Reachability Metadata is located in the `elasticjob-reachability-metadata` submodule.
The trailing `native:metadata-copy` goal is optional: omit it to only execute the unit tests with the GraalVM Tracing Agent attached.

For GraalVM Reachability Metadata used independently by test classes and test files, 
contributors should place it in the classpath of the elasticjob-test-native submodule under `META-INF/native-image/elasticjob-test-native-test-metadata/`.

```bash
git clone git@github.com:apache/shardingsphere-elasticjob.git
cd ./shardingsphere-elasticjob/
# Only execute the unit tests with the GraalVM Tracing Agent attached
./mvnw -PgenerateMetadata -e -T1C clean test
# Generate or overwrite the Conditional GraalVM Reachability Metadata
./mvnw -PgenerateMetadata -e -T1C clean test native:metadata-copy
```
