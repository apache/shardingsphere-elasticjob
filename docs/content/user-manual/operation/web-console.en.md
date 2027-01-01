+++
title = "Console"
weight = 4
chapter = true
+++

The console is developed and released in the [shardingsphere-elasticjob-ui](https://github.com/apache/shardingsphere-elasticjob-ui) repository. Its latest release is 3.0.2, which this page describes unless stated otherwise.

Unzip `apache-shardingsphere-elasticjob-${version}-lite-ui-bin.tar.gz` and execute `bin/start.sh`, or `bin/start.bat` on Windows. `bin/start.sh` of 3.0.2 needs JDK 8.
Open the browser and visit `http://localhost:8088/` to access the console.
8088 is the default port number. You can customize the port number through `server.port` in `conf/application.properties`.

## Log in

The console provides one account, which has all operation rights.
The default user name and password are root/root. You can modify them, and the number of seconds after which a login expires, through `conf/application.properties`.

```
auth.username=root
auth.password=root
auth.token_expires_after_seconds=3600
```

## Login with Casdoor

The console have integrated [Casdoor](https://casdoor.org/). We can choose it  for SSO.

This is not part of a release yet, 3.0.2 does not include it. To use it, build the console from the source code of [shardingsphere-elasticjob-ui](https://github.com/apache/shardingsphere-elasticjob-ui).

Step1: Deploy Casdoor

Casdoor code in GitHub: https://github.com/casdoor/casdoor 

Here a example for development mode. [More](https://casdoor.org/docs/basic/server-installation)

Backend

```bash
go run main.go
```

Frontend

```bash
cd web
yarn install
yarn start
```

Step2:Configure Casdoor

![casdoorConfig](https://shardingsphere.apache.org/elasticjob/current/img/casdoor/casdoorConfig.png)

RedirectURLs is depend on what url you need redirect.The selected data will use in next.

2.On the certificate editing page, you can see your `Certificate`

![cert](https://shardingsphere.apache.org/elasticjob/current/img/casdoor/cert.png)

Step3:Configure application in ShardingSphere

First we need find the application.properties we need configure

![list](https://shardingsphere.apache.org/elasticjob/current/img/casdoor/list.png)

Second we need copy the data in Casdoor application and paste them into application.

![application](https://shardingsphere.apache.org/elasticjob/current/img/casdoor/application.png)

Now we can use it

## Function list

- Login security control
- Registration center, event tracking data source management
- Quickly modify job settings
- View job and server dimension status
- Operational job disable/enable, stop and delete life cycle
- Event tracking query

## Design concept

The operation and maintenance platform has no direct relationship with ElasticJob. It displays the job status by reading the job registration center data, or updating the registration center data to modify the global configuration.

The console can only control whether the job itself is running, but it cannot control the start of the job process, because the console and the job server are completely separated, and the console cannot control the job server.

## Unsupported item

* Add assignment

The job will be automatically added the first time it runs.
ElasticJob is started as a jar and has no job distribution function.
