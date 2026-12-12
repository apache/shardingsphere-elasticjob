+++
title = "Deploy Guide"
weight = 1
chapter = true
+++

## Application deployment

1. Start the ZooKeeper of the ElasticJob designated registry.
1. Run the jar file containing ElasticJob and business code. It is not limited to the startup mode of jar or war.
1. When the job server is configured with multiple network cards, the network card address can be specified by setting the system variable `elasticjob.preferred.network.interface`
or specify network addresses by setting the system variable `elasticjob.preferred.network.ip`. ElasticJob obtains the first non-loopback available IPv4 address in the network card list by default, and uses an IPv6 address if there is no available IPv4 address. See "IPv6" below.
   To specify the IP address of the job server directly, see "Job server IP and job instance labels" below.

## Job server IP and job instance labels

ElasticJob determines the IP address of the job server and the labels of the job instance by the following system properties or environment variables:

| System property                          | Environment variable         | Description                                                                                                                                                                                                                                      |
| ---------------------------------------- | ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `elasticjob.preferred.network.interface` | None                         | The network card to use when the job server is configured with multiple network cards                                                                                                                                                            |
| `elasticjob.preferred.network.ip`        | None                         | The IP address to use when the job server is configured with multiple network cards, supports an IP prefix or a regular expression. An IPv6 address is matched in its canonical form, such as `2001:db8::1`                                      |
| `elasticjob.preferred.network.ipv6`      | None                         | Whether to use an IPv6 address first. The default value is `false`, which means an IPv4 address is used first and an IPv6 address is used only if there is no available IPv4 address. See "IPv6" below                                           |
| `elasticjob.instance.ip`                 | `ELASTICJOB_INSTANCE_IP`     | Specify the IP address of the job server directly. It must be an IPv4 or IPv6 address, and does not need to belong to a local network card. An IPv6 address is converted to the canonical form. It takes precedence over the three system properties above. The job fails to start if the value is invalid |
| `elasticjob.instance.labels`             | `ELASTICJOB_INSTANCE_LABELS` | The labels of the job instance, separated by comma. Blanks around labels and empty labels are ignored. A custom [job sharding strategy](/en/dev-manual/sharding) can get them via `JobInstance#getLabels()`                                       |

If both the system property and the environment variable of `elasticjob.instance.ip` or `elasticjob.instance.labels` are set, the system property takes precedence. A blank value is regarded as not set.
The IP address of the job server is used for the primary key of the job running instance, the `servers` node and the job tracing records.
The labels are read when the job instance starts, so the job instance needs to be restarted after the labels are changed.

## IPv6

ElasticJob works on job servers with IPv6 addresses. The IP address of the job server is used as text in the `servers` node and in the primary key of the job running instance, so an IPv6 address shows up as, for example, `2001:db8::1` and `2001:db8::1@-@1-3f2a9c1e`.

When ElasticJob detects the IP address of the job server from the network cards:

1. An available IPv4 address is used first. If there is no available IPv4 address, an available IPv6 address is used instead, so a job server which only has IPv6 addresses starts without any setting.
1. If the system property `elasticjob.preferred.network.ipv6` is `true`, an available IPv6 address is used first, and an IPv4 address is used only if there is no available IPv6 address. Set it on a dual stack host which should register with its IPv6 address.
1. IPv6 loopback addresses, link-local addresses (`fe80::/10`) and multicast addresses are never used. Unique local addresses (`fc00::/7`), which are common in containers and Kubernetes, and global unicast addresses can be used. IPv4 link-local addresses (`169.254.0.0/16`) are used only if there is no other available address. Earlier versions selected them in the order of the network cards, so such a host gets another job server IP when it is upgraded, and the disabled state of its old `servers` node is not carried over.
1. An IPv6 address is written in the canonical compressed form of RFC 5952, in lower case and without the zone ID (the part after `%`, such as `%eth0`). The same address always has the same text, no matter how the operating system prints it.

`elasticjob.preferred.network.interface` limits the network card in both cases. `elasticjob.preferred.network.ip` is matched against the canonical text and applies to IPv4 and IPv6 addresses alike. Use a prefix such as `2001:db8:` or a regular expression such as `2001:db8:.*`, and not `2001:0db8:`. A prefix such as `192.168.` never selects an IPv6 address.

`elasticjob.instance.ip` accepts an IPv4 address or an IPv6 address. An IPv6 address is converted to the canonical form, for example `2001:DB8:0:0:0:0:0:1` is used as `2001:db8::1`. Host names, addresses with a zone ID and addresses in brackets are rejected.

Please also note the following:

- `JobOperateAPI` and `JobStatisticsAPI` accept an IPv6 address in any form, and convert it to the canonical form used in the `servers` node.
- A virtual network card with an IPv4 address, such as `docker0` of Docker (`172.17.0.1`), makes a host which only has IPv6 addresses register with that address, which several hosts share. Set `elasticjob.preferred.network.ipv6` or `elasticjob.instance.ip` on such a host.
- `-Djava.net.preferIPv4Stack=true` hides IPv6 addresses from the JVM. Do not use it on a host that has no IPv4 address.
- A dual stack host whose IPv4 address is not ready yet when the job starts registers with its IPv6 address, because there is no available IPv4 address at that moment, and the job then has another `servers` node than after a restart with IPv4. Specify `elasticjob.instance.ip` or `elasticjob.preferred.network.ip` where this can happen.
- A host with IPv6 privacy extensions (temporary addresses) may have more than one global address, and the temporary ones change over time. Specify `elasticjob.preferred.network.ip` or `elasticjob.instance.ip` to use a stable address.

## Docker bridge network

With the default bridge network of Docker, ElasticJob gets the IP address of the container. Containers on different hosts may have the same IP address (for example, both are `172.17.0.2`), and the PID of a Java process started by an exec-form ENTRYPOINT is usually 1.
The primary key of the job running instance is composed of the IP address, the PID and a random suffix generated when each JVM process starts, so such containers have different primary keys of the job running instance. They do not overwrite the instance nodes of each other, nor execute the same sharding item repeatedly.

However, the IP address of the job server is still the IP address of the container. Containers with the same IP address share the same `servers` node, so disabling one server affects all of them, and the host where a container runs cannot be distinguished on the operation and maintenance platform.
It can be avoided by any one of the following ways:

1. Use the host network (`--network host`), then ElasticJob gets the IP address of the host.
   If the host has multiple network cards, also specify the network card or the IP address via `elasticjob.preferred.network.interface` or `elasticjob.preferred.network.ip`, to avoid selecting the address of a bridge such as docker0.
1. Configure a different subnet for the docker0 bridge of each host (for example, via the `bip` option of the Docker daemon), so that the IP addresses of containers on different hosts do not overlap.
1. Set the IP address of the job server to the IP address of the host via the system property `elasticjob.instance.ip` or the environment variable `ELASTICJOB_INSTANCE_IP`, for example, `docker run -e ELASTICJOB_INSTANCE_IP=192.168.1.10 ...`.
   Containers on the same host will use the same job server IP address, which is the same as running multiple JVM processes on one server.

## Operation and maintenance platform and RESTFul API deployment (optional)

1. Unzip `elasticjob-console-${version}.tar.gz` and execute `bin\start.sh`.
1. Open the browser and visit `http://localhost:8899/` to access the console. 8899 is the default port number. You can customize the port number by entering `-p` through the startup script.
1. The method of accessing RESTFul API is the same as the console.
1. `elasticjob-console-${version}.tar.gz` can be obtained by compiling `mvn install`.

