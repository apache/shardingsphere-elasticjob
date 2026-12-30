+++
title = "Error Handler Strategy"
weight = 3
+++

## Log Strategy

Type: LOG

Built-in: Yes

Log error and do not interrupt job.

## Throw Strategy

Type: THROW

Built-in: Yes

Throw system exception and interrupt job.

## Ignore Strategy

Type: IGNORE

Built-in: Yes

Ignore exception and do not interrupt job.

## Email Notification Strategy

Type: EMAIL

Built-in: No

Send email message notification and do not interrupt job.

Maven POM: 

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-email</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

Configuration: 

| Name                             | Description                                                            | Required | Default Value            |
| -------------------------------- | :--------------------------------------------------------------------- | :------- | :----------------------- |
| email.host                       | Email server host address                                              | Yes      | -                        |
| email.port                       | Email server port                                                      | Yes      | -                        |
| email.username                   | Email server username                                                  | Yes      | -                        |
| email.password                   | Email server password                                                  | Yes      | -                        |
| email.useSsl                     | Whether to enable SSL encrypted transmission                           | No       | true                     |
| email.subject                    | Email Subject                                                          | No       | ElasticJob error message |
| email.from                       | Sender email address                                                   | Yes      | -                        |
| email.to                         | Recipient's email address, multiple addresses separated by commas      | Yes      | -                        |
| email.cc                         | Carbon copy email address, multiple addresses separated by commas      | No       | null                     |
| email.bcc                        | Blind carbon copy email address, multiple addresses separated by commas | No       | null                     |
| email.debug                      | Whether to enable debug mode                                           | No       | false                    |
| email.connectTimeoutMilliseconds | The timeout period for establishing a connection with the email server | No       | 3000 milliseconds        |
| email.readTimeoutMilliseconds    | The timeout period for each read from and write to the email server    | No       | 5000 milliseconds        |

## Wechat Enterprise Notification Strategy

Type: WECHAT

Built-in: No

Send wechat message notification and do not interrupt job

Maven POM: 

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-wechat</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

Configuration: 

| Name                              | Description                                                               | Required | Default Value     |
| --------------------------------- |:------------------------------------------------------------------------- |:-------- |:----------------- |
| wechat.webhook                    | The webhook address of the wechat robot                                   | Yes      | -                 |
| wechat.connectTimeoutMilliseconds | The timeout period for establishing a connection with the wechat server   | No       | 3000 milliseconds |
| wechat.readTimeoutMilliseconds    | The timeout period for reading available resources from the wechat server | No       | 5000 milliseconds |

## Dingtalk Notification Strategy

Type: DINGTALK

Built-in: No

Send dingtalk message notification and do not interrupt job

Maven POM: 

```xml
<dependency>
    <groupId>org.apache.shardingsphere.elasticjob</groupId>
    <artifactId>elasticjob-error-handler-dingtalk</artifactId>
    <version>${latest.release.version}</version>
</dependency>
```

Configuration: 

| Name                                | Description                                                                 | Required | Default Value     |
| ----------------------------------- |:--------------------------------------------------------------------------- |:-------- |:----------------- |
| dingtalk.webhook                    | The webhook address of the dingtalk robot                                   | Yes      | -                 |
| dingtalk.keyword                    | Custom keywords                                                             | No       | null              |
| dingtalk.secret                     | Secret for dingtalk robot                                                   | No       | null              |
| dingtalk.connectTimeoutMilliseconds | The timeout period for establishing a connection with the dingtalk server   | No       | 3000 milliseconds |
| dingtalk.readTimeoutMilliseconds    | The timeout period for reading available resources from the dingtalk server | No       | 5000 milliseconds |

## Multiple Error Handler Strategies

Type: multiple types separated by commas, such as `EMAIL,DINGTALK,THROW`

Built-in: Yes

Since: 3.0.6

Combine several strategies for one job. For example, send the email and dingtalk notifications first, and then throw the exception to interrupt the job.

* The strategies are invoked one by one in the declared order.
* A strategy that throws an exception, such as `THROW`, does not prevent the following strategies from being invoked. After all the strategies have been invoked, the first exception is thrown, and the exceptions thrown by the other strategies are added to it as suppressed exceptions. Therefore, the strategies after `THROW` are still invoked.
* Spaces around the types and empty types are ignored, and the types are case-insensitive. The same type cannot be configured more than once, otherwise the job fails to start, and `JobConfigurationAPI` rejects such a configuration. Since commas separate the types, the type of a custom `JobErrorHandler` cannot contain commas.
* All the strategies share the `props` of the job. The properties of the built-in strategies are prefixed with `email.`, `dingtalk.` and `wechat.`, so they can be configured together. When the job starts, the properties are validated by the validator of each strategy.
* The behavior of a single type is the same as before, and the default `LOG` strategy is used if no type is configured.

Maven POM: the dependencies of all the strategies in use, `elasticjob-error-handler-email` and `elasticjob-error-handler-dingtalk` in the following example.

Example:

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

Compatibility: ElasticJob 3.0.5 and earlier versions only support a single type. The job configuration is stored in the registry center, so if it contains multiple types, the instances of those versions cannot find the error handler and fail with `ServiceProviderNotFoundException` when they start or before each execution. If the cluster has instances of different versions, upgrade all the instances before configuring multiple types.
