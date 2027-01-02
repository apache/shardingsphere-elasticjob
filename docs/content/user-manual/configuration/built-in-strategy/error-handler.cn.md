+++
title = "错误处理策略"
weight = 3
+++

## 记录日志策略

类型：LOG

默认内置：是

记录作业异常日志，但不中断作业执行。

## 抛出异常策略

类型：THROW

默认内置：是

抛出系统异常并中断作业执行。

如果分片项执行失败或超时，只有当作业实例在本次执行中只运行一个分片项时，作业才会被中断。如果运行多个分片项，异常只会被记录到日志，其他分片项和本次执行的后续流程会继续进行。

## 忽略异常策略

类型：IGNORE

默认内置：是

忽略系统异常且不中断作业执行。

## 邮件通知策略

类型：EMAIL

默认内置：否

发送邮件消息通知，但不中断作业执行。

Maven 坐标：

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-email</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

可配置属性：

| 属性名                           | 说明                                     | 是否必填 | 默认值                   |
| -------------------------------- | :--------------------------------------- | :------- | :----------------------- |
| email.host                       | 邮件服务器地址                           | 是       | -                        |
| email.port                       | 邮件服务器端口                           | 是       | -                        |
| email.username                   | 邮件服务器用户名                         | 是       | -                        |
| email.password                   | 邮件服务器密码                           | 是       | -                        |
| email.useSsl                     | 是否启用 SSL 加密传输                    | 否       | true                     |
| email.ssl.trust                  | 无需校验证书即信任的主机                     | 否       | -                        |
| email.subject                    | 邮件主题                                 | 否       | ElasticJob error message |
| email.from                       | 发送方邮箱地址                           | 是       | -                        |
| email.to                         | 接收方邮箱地址，多个地址用英文逗号分隔    | 是       | -                        |
| email.cc                         | 抄送邮箱地址，多个地址用英文逗号分隔      | 否       | null                     |
| email.bcc                        | 密送邮箱地址，多个地址用英文逗号分隔      | 否       | null                     |
| email.debug                      | 是否开启调试模式                         | 否       | false                    |
| email.connectTimeoutMilliseconds | 与邮件服务器建立连接的超时时间           | 否       | 3000 毫秒                |
| email.readTimeoutMilliseconds    | 每次读写邮件服务器数据的超时时间         | 否       | 5000 毫秒                |

当 `email.useSsl` 为 `true` 且未配置 `email.ssl.trust` 时，服务器证书必须受 JVM 信任，并且是签发给 `email.host` 的。
在 Java 16 及以上版本中，只匹配证书中的 DNS 名称（没有 DNS 名称时匹配通用名称 CN），因此 `email.host` 应配置为主机名而不是 IP 地址。

`email.ssl.trust` 是以空白字符分隔的主机列表，`*` 表示所有主机。列表中主机的证书完全不会被校验，不在列表中的主机会被拒绝。
这样的连接可能被中间人拦截，从而泄露用户名和密码。

升级说明：之前的版本不校验证书是否签发给 `email.host`，现在使用此类证书的服务器会被拒绝。请将 `email.host` 配置为证书中的名称，或更换证书，而不是用 `email.ssl.trust` 关闭校验。

## 企业微信通知策略

类型：WECHAT

默认内置：否

发送企业微信消息通知，但不中断作业执行。

企业微信机器人最多接受 2048 字节的 UTF-8 文本。超出的消息会截去末尾部分，保留作业名称和异常堆栈的开头。完整的异常堆栈见作业实例的日志。

Maven 坐标：

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-wechat</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

可配置属性：

| 属性名                             | 说明                                | 是否必填    | 默认值    |
| --------------------------------- |:----------------------------------- |:--------- |:--------- |
| wechat.webhook                    | 企业微信机器人的 webhook 地址         | 是         | -         |
| wechat.connectTimeoutMilliseconds | 与企业微信服务器建立连接的超时时间      | 否         | 3000 毫秒 |
| wechat.readTimeoutMilliseconds    | 从企业微信服务器读取到可用资源的超时时间 | 否         | 5000 毫秒 |

## 钉钉通知策略

类型：DINGTALK

默认内置：否

发送钉钉消息通知，但不中断作业执行。

Maven 坐标：

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-dingtalk</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

可配置属性：

| 属性名                               | 说明                              | 是否必填 | 默认值    |
| ----------------------------------- |:----------------------------------|:------- |:-------- |
| dingtalk.webhook                    | 钉钉机器人的 webhook 地址           | 是       | -       |
| dingtalk.keyword                    | 自定义关键词                       | 否       | null     |
| dingtalk.secret                     | 签名的密钥                         | 否       | null     |
| dingtalk.connectTimeoutMilliseconds | 与钉钉服务器建立连接的超时时间       | 否       | 3000 毫秒 |
| dingtalk.readTimeoutMilliseconds    | 从钉钉服务器读取到可用资源的超时时间  | 否       | 5000 毫秒 |

## 多个错误处理策略

类型：多个类型以英文逗号分隔，例如 `EMAIL,DINGTALK,THROW`

默认内置：是

提供版本：3.0.6

可以为同一个作业同时配置多个错误处理策略。例如先发送邮件和钉钉通知，最后抛出异常中断作业执行。

* 多个策略按配置的顺序依次执行。
* 某个策略抛出异常（例如 `THROW`）时，不会影响后面的策略继续执行。所有策略执行完毕后，抛出第一个异常，其余策略抛出的异常会作为 suppressed 异常附加到该异常上。因此 `THROW` 之后的策略仍会被执行。
* 类型两侧的空格和空类型会被忽略，类型不区分大小写。同一个类型不能重复配置，否则作业启动失败，运维 API 也会拒绝写入这样的配置。由于逗号用于分隔多个类型，自定义 `JobErrorHandler` 的类型不能包含逗号。
* 所有策略共用作业的 `props`。内置策略的属性分别以 `email.`、`dingtalk.`、`wechat.` 为前缀，可以放在一起配置。作业启动时，会分别使用各个策略的校验器校验属性。
* 只配置一个类型时，行为与之前一致；未配置类型时使用默认的 `LOG` 策略。

Maven 坐标：需要引入所使用的全部策略的依赖，以下示例需要引入 `elasticjob-error-handler-email` 和 `elasticjob-error-handler-dingtalk`。

示例：

```java
JobConfiguration jobConfig = JobConfiguration.newBuilder("myScheduleJob", 3).cron("0/5 * * * * ?").jobErrorHandlerType("EMAIL,DINGTALK,THROW").build();
jobConfig.getProps().setProperty("email.host", "host");
jobConfig.getProps().setProperty("email.port", "465");
jobConfig.getProps().setProperty("email.username", "username");
jobConfig.getProps().setProperty("email.password", "password");
jobConfig.getProps().setProperty("email.from", "from@xxx.xx");
jobConfig.getProps().setProperty("email.to", "to@xxx.xx");
jobConfig.getProps().setProperty("dingtalk.webhook", "you_webhook");
```

兼容性：ElasticJob 3.0.5 及更早版本只支持配置单个类型。作业配置保存在注册中心，如果其中配置了多个类型，这些版本的实例在启动时或每次执行前会因为找不到对应的错误处理策略而抛出 `ServiceProviderNotFoundException`。如果集群中存在不同版本的实例，请先升级所有实例，再配置多个类型。
