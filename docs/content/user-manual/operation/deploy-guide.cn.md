+++
title = "部署指南"
weight = 1
chapter = true
+++

## 应用部署

1. 启动 ElasticJob 指定注册中心的 ZooKeeper。
1. 运行包含 ElasticJob 和业务代码的 jar 文件。不限于 jar 或 war 的启动方式。
1. 当作业服务器配置多网卡时，可通过设置系统变量 `elasticjob.preferred.network.interface` 指定网卡地址或
 `elasticjob.preferred.network.ip` 指定IP。 ElasticJob 默认获取网卡列表中第一个非回环可用 IPV4 地址。
   如果需要直接指定作业服务器 IP，请参考下文的“作业服务器 IP 和作业实例标签”。

## 作业服务器 IP 和作业实例标签

ElasticJob 通过以下系统属性或环境变量确定作业服务器的 IP 地址和作业实例的标签：

| 系统属性                                  | 环境变量                       | 描述                                                                                                          |
| ---------------------------------------- | ----------------------------- | ------------------------------------------------------------------------------------------------------------- |
| `elasticjob.preferred.network.interface` | 无                             | 作业服务器配置多网卡时，指定使用的网卡                                                                              |
| `elasticjob.preferred.network.ip`        | 无                             | 作业服务器配置多网卡时，指定使用的 IP，支持 IP 前缀或正则表达式                                                       |
| `elasticjob.instance.ip`                 | `ELASTICJOB_INSTANCE_IP`      | 直接指定作业服务器 IP，必须是 IPv4 地址，不要求是本机网卡上的地址。设置后优先于上面两个系统属性。取值不合法时作业启动失败      |
| `elasticjob.instance.labels`             | `ELASTICJOB_INSTANCE_LABELS`  | 作业实例标签，多个标签以逗号分隔，忽略标签两端的空白和空标签。自定义的[作业分片策略](/cn/dev-manual/sharding)可通过 `JobInstance#getLabels()` 获取 |

`elasticjob.instance.ip` 和 `elasticjob.instance.labels` 同时设置了系统属性和环境变量时，以系统属性为准；值为空白时视为未设置。
作业服务器 IP 同时用于作业运行实例主键、`servers` 节点以及作业执行追踪记录。
标签在作业实例启动时读取，修改后需要重启作业实例才能生效。

## Docker bridge 网络

在 Docker 默认的 bridge 网络下，ElasticJob 获取到的是容器 IP。不同宿主机上的容器可能拥有相同的 IP（例如都是 `172.17.0.2`），以 exec 形式 ENTRYPOINT 启动的 Java 进程 PID 通常也都是 1。
作业运行实例主键由 IP、PID 和每个 JVM 进程启动时随机生成的后缀构成，因此这类容器的作业运行实例主键不会相同，不会互相覆盖实例节点，也不会重复执行同一个分片项。

但是，作业服务器 IP 仍然是容器 IP。IP 相同的容器会共用同一个 `servers` 节点，禁用其中一个服务器会同时影响它们，运维平台上也无法区分它们所在的宿主机。
可以通过以下任意一种方式避免：

1. 使用 host 网络（`--network host`），此时 ElasticJob 获取到的是宿主机 IP。
   宿主机存在多个网卡时，请同时通过 `elasticjob.preferred.network.interface` 或 `elasticjob.preferred.network.ip` 指定网卡或 IP，避免选中 docker0 等网桥地址。
1. 为每台宿主机的 docker0 网桥配置不同的子网（例如通过 Docker daemon 的 `bip` 配置项），使不同宿主机上的容器 IP 不重复。
1. 通过系统属性 `elasticjob.instance.ip` 或环境变量 `ELASTICJOB_INSTANCE_IP` 将作业服务器 IP 设置为宿主机 IP，例如 `docker run -e ELASTICJOB_INSTANCE_IP=192.168.1.10 ...`。
   同一宿主机上的多个容器将使用相同的作业服务器 IP，与同一台服务器上运行多个 JVM 进程的情况一致。

## 运维平台和 RESTFul API 部署(可选)

1. 解压缩 `elasticjob-console-${version}.tar.gz` 并执行 `bin\start.sh`。
1. 打开浏览器访问 `http://localhost:8899/` 即可访问控制台。8899 为默认端口号，可通过启动脚本输入 `-p` 自定义端口号。
1. 访问 RESTFul API 方法同控制台。
1. `elasticjob-console-${version}.tar.gz` 可通过 `mvn install` 编译获取。
