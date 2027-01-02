+++
title = "部署指南"
weight = 1
chapter = true
+++

## 应用部署

1. 启动 ElasticJob 指定注册中心的 ZooKeeper。
1. 运行包含 ElasticJob 和业务代码的 jar 文件。不限于 jar 或 war 的启动方式。
1. 当作业服务器配置多网卡时，可通过设置系统变量 `elasticjob.preferred.network.interface` 指定网卡地址或
 `elasticjob.preferred.network.ip` 指定IP。 ElasticJob 默认获取网卡列表中第一个非回环可用 IPv4 地址，没有可用的 IPv4 地址时使用 IPv6 地址，详见下文的“IPv6”。
   网卡处于启用状态时其地址即为可用，不要求该地址能够响应 ping。
   如果需要直接指定作业服务器 IP，请参考下文的“作业服务器 IP 和作业实例标签”。

## 作业服务器 IP 和作业实例标签

ElasticJob 通过以下系统属性或环境变量确定作业服务器的 IP 地址和作业实例的标签：

| 系统属性                                  | 环境变量                       | 描述                                                                                                          |
| ---------------------------------------- | ----------------------------- | ------------------------------------------------------------------------------------------------------------- |
| `elasticjob.preferred.network.interface` | 无                             | 作业服务器配置多网卡时，指定使用的网卡                                                                              |
| `elasticjob.preferred.network.ip`        | 无                             | 作业服务器配置多网卡时，指定使用的 IP，支持 IP 前缀或正则表达式。IPv6 地址按规范写法匹配，例如 `2001:db8::1`                   |
| `elasticjob.preferred.network.ipv6`      | 无                             | 是否优先使用 IPv6 地址。默认值为 `false`，即优先使用 IPv4 地址，没有可用的 IPv4 地址时才使用 IPv6 地址，详见下文的“IPv6” |
| `elasticjob.instance.ip`                 | `ELASTICJOB_INSTANCE_IP`      | 直接指定作业服务器 IP，必须是 IPv4 地址或 IPv6 地址，不要求是本机网卡上的地址。IPv6 地址会被转换为规范写法。设置后优先于上面三个系统属性。取值不合法时作业启动失败 |
| `elasticjob.instance.labels`             | `ELASTICJOB_INSTANCE_LABELS`  | 作业实例标签，多个标签以逗号分隔，忽略标签两端的空白和空标签。配置了 `label` 的作业只在带有该标签的作业实例上运行，详见下文的“让作业只在指定的作业实例上运行”。自定义的[作业分片策略](/cn/dev-manual/sharding)可通过 `JobInstance#getLabels()` 获取 |

`elasticjob.instance.ip` 和 `elasticjob.instance.labels` 同时设置了系统属性和环境变量时，以系统属性为准；值为空白时视为未设置。
作业服务器 IP 同时用于作业运行实例主键、`servers` 节点以及作业执行追踪记录。
标签在作业实例启动时读取，修改后需要重启作业实例才能生效。

## 让作业只在指定的作业实例上运行

配置了 `label` 的作业，只在 `elasticjob.instance.labels` 中包含相同标签的作业实例上运行。它可以用于灰度发布：新版本的作业先在少数作业实例上运行。
`label` 是[作业配置](/cn/user-manual/configuration)中的配置项，作业实例标签的配置方式见上文。规则如下：

1. 没有配置 `label` 的作业，在所有作业实例上运行。
1. 配置了 `label`（例如 `gray`）的作业，只在带有 `gray` 标签的作业实例上运行。作业的 `label` 只能是一个标签，并且必须与作业实例的某一个标签完全相同，区分大小写。
1. 其他作业实例仍然在线，但作业不会在它们上运行：它们不会分到分片项，也不会接管崩溃的作业实例的分片项（失效转移）。任何作业实例仍可以成为主节点。
1. 开启 `failover` 和 `monitorExecution` 时，在崩溃的作业实例上正在运行的分片项会被标记，只有带有该标签的作业实例会接管它。接管发生在以下情况中最先出现的一种：它发现该作业实例已崩溃；它上线时发现分片项已被标记；它自己的一次执行结束。不带该标签的作业实例可能在任何时候标记分片项，如果这发生在带有该标签的作业实例刚上线之后，分片项要等到该作业实例的下一次执行结束后才会被接管。
1. 如果没有任何作业实例带有作业的标签，作业不会在任何地方运行，主节点会输出一条包含作业名称和标签的警告日志。带逗号的标签（例如 `gray,blue`）也是如此，因为它是一个标签而不是列表。带有该标签的作业实例上线后，作业会在下一次触发时恢复运行。
1. 作业运行期间可以修改作业的 `label`。作业会在下一次触发时重新分片，即使启用了 `staticSharding` 也一样。

例如，让只有一个分片项的作业只在灰度节点上运行：

1. 灰度节点使用 `-Delasticjob.instance.labels=gray` 启动，其他节点不设置该属性。
1. 将作业的 `label` 设置为 `gray`，可以写在作业配置中，对于正在运行的作业也可以通过 `JobConfigurationAPI` 修改。注册中心中保存的作业配置，只会被 `overwrite` 为 `true` 的作业实例的本地配置替换，因此请确保这样的作业实例不会再次替换标签。
1. 作业只在其中一个灰度节点上运行。如果有多个灰度节点，运行作业的节点停止后，分片项会转移到另一个灰度节点。开启 `failover` 和 `monitorExecution` 时，在崩溃的灰度节点上正在运行的分片项，会在另一个灰度节点上重新执行。
1. 如果最后一个灰度节点也停止了，作业不会在其他节点上运行，而是等待灰度节点重新启动。开启 `failover` 和 `monitorExecution` 时，在崩溃的灰度节点上正在运行的分片项会一直保持被标记的状态，直到有灰度节点按上文所述接管它。
1. 灰度发布结束后，去掉作业的 `label`，作业就会重新在所有节点上运行。

作业的 `label` 可以在不重启的情况下修改，而作业实例的标签在启动时读取，因此修改作业实例的标签后需要重启作业实例。

## IPv6

ElasticJob 支持使用 IPv6 地址的作业服务器。作业服务器 IP 以文本形式用于 `servers` 节点和作业运行实例主键，因此 IPv6 地址会以 `2001:db8::1`、`2001:db8::1@-@1-3f2a9c1e` 这样的形式出现。

从网卡获取作业服务器 IP 时：

1. 默认优先使用可用的 IPv4 地址；没有可用的 IPv4 地址时，改用可用的 IPv6 地址。因此只有 IPv6 地址的作业服务器无需任何设置即可启动。
1. 系统属性 `elasticjob.preferred.network.ipv6` 为 `true` 时，优先使用可用的 IPv6 地址，没有可用的 IPv6 地址时才使用 IPv4 地址。双栈主机希望以 IPv6 地址注册时可以设置它。
1. IPv6 的回环地址、链路本地地址（`fe80::/10`）和组播地址不会被选用。唯一本地地址（`fc00::/7`，在容器和 Kubernetes 中很常见）和全局单播地址可以使用。IPv4 链路本地地址（`169.254.0.0/16`）只在没有其他可用地址时使用。之前的版本会按网卡顺序选中它，这类主机升级后作业服务器 IP 会改变，原 `servers` 节点上的禁用状态不会带过来。
1. IPv6 地址使用 RFC 5952 规定的规范压缩写法，字母小写，不含 zone ID（`%eth0` 这样 `%` 之后的部分）。无论操作系统如何显示，同一个地址始终对应同一个文本。

两种情况下，`elasticjob.preferred.network.interface` 都用于限定网卡。`elasticjob.preferred.network.ip` 与规范写法的文本匹配，同时作用于 IPv4 和 IPv6 地址。请使用 `2001:db8:` 这样的前缀或 `2001:db8:.*` 这样的正则表达式，而不是 `2001:0db8:`。`192.168.` 这样的前缀不会选中 IPv6 地址。

`elasticjob.instance.ip` 可以是 IPv4 地址或 IPv6 地址。IPv6 地址会被转换为规范写法，例如 `2001:DB8:0:0:0:0:0:1` 会被当作 `2001:db8::1`。主机名、带 zone ID 的地址和带方括号的地址会被拒绝。

另外请注意：

- 调用 `JobOperateAPI` 或 `JobStatisticsAPI` 时，IPv6 地址可以用任意写法，会被转换为 `servers` 节点中使用的规范写法。
- 带有 IPv4 地址的虚拟网卡（例如 Docker 的 `docker0`，`172.17.0.1`）会使只有 IPv6 地址的主机以该地址注册，多台主机因此重复。这种主机请设置 `elasticjob.preferred.network.ipv6` 或 `elasticjob.instance.ip`。
- `-Djava.net.preferIPv4Stack=true` 会使 JVM 看不到 IPv6 地址，请不要在没有 IPv4 地址的主机上使用。
- 双栈主机在作业启动时 IPv4 地址尚未就绪的话，因为此时没有可用的 IPv4 地址，会使用 IPv6 地址注册，作业的 `servers` 节点也就和之后用 IPv4 重启时不同。可能出现这种情况时，请指定 `elasticjob.instance.ip` 或 `elasticjob.preferred.network.ip`。
- 启用了 IPv6 隐私扩展（临时地址）的主机可能有多个全局地址，临时地址还会随时间变化。请通过 `elasticjob.preferred.network.ip` 或 `elasticjob.instance.ip` 指定稳定的地址。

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

1. 解压缩 `apache-shardingsphere-elasticjob-${version}-lite-ui-bin.tar.gz` 并执行 `bin/start.sh`（Windows 上为 `bin/start.bat`）。3.0.2 的这两个脚本都需要 JDK 8。
1. 打开浏览器访问 `http://localhost:8088/` 即可访问控制台。8088 为默认端口号，可通过 `conf/application.properties` 中的 `server.port` 自定义端口号。
1. 访问 RESTFul API 方法同控制台。
1. 如需自行构建 `apache-shardingsphere-elasticjob-${version}-lite-ui-bin.tar.gz`，请检出 [shardingsphere-elasticjob-ui](https://github.com/apache/shardingsphere-elasticjob-ui) 仓库的 `3.0.2` 标签，并执行 `mvn clean package -Prelease`。
