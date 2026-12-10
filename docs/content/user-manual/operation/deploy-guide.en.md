+++
title = "Deploy Guide"
weight = 1
chapter = true
+++

## Application deployment

1. Start the ZooKeeper of the ElasticJob designated registry.
1. Run the jar file containing ElasticJob and business code. It is not limited to the startup mode of jar or war.
1. When the job server is configured with multiple network cards, the network card address can be specified by setting the system variable `elasticjob.preferred.network.interface`
or specify network addresses by setting the system variable `elasticjob.preferred.network.ip`. ElasticJob obtains the first non-loopback available IPV4 address in the network card list by default.
   To specify the IP address of the job server directly, see "Job server IP and job instance labels" below.

## Job server IP and job instance labels

ElasticJob determines the IP address of the job server and the labels of the job instance by the following system properties or environment variables:

| System property                          | Environment variable         | Description                                                                                                                                                                                                                                      |
| ---------------------------------------- | ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `elasticjob.preferred.network.interface` | None                         | The network card to use when the job server is configured with multiple network cards                                                                                                                                                            |
| `elasticjob.preferred.network.ip`        | None                         | The IP address to use when the job server is configured with multiple network cards, supports an IP prefix or a regular expression                                                                                                               |
| `elasticjob.instance.ip`                 | `ELASTICJOB_INSTANCE_IP`     | Specify the IP address of the job server directly. It must be an IPv4 address, and does not need to belong to a local network card. It takes precedence over the two system properties above. The job fails to start if the value is invalid       |
| `elasticjob.instance.labels`             | `ELASTICJOB_INSTANCE_LABELS` | The labels of the job instance, separated by comma. Blanks around labels and empty labels are ignored. A custom [job sharding strategy](/en/dev-manual/sharding) can get them via `JobInstance#getLabels()`                                       |

If both the system property and the environment variable of `elasticjob.instance.ip` or `elasticjob.instance.labels` are set, the system property takes precedence. A blank value is regarded as not set.
The IP address of the job server is used for the primary key of the job running instance, the `servers` node and the job tracing records.
The labels are read when the job instance starts, so the job instance needs to be restarted after the labels are changed.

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

