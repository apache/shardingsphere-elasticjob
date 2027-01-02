+++
title = "Tracing"
weight = 3
chapter = true
+++

ElasticJob provides a tracing function, which can handle important events in the scheduling process through event subscription for query, statistics and monitor.
Built-in tracing storage includes relational databases and Micrometer. Multiple tracing configurations can run for the same job, so RDB tracing and metrics export can operate together. Developers can extend tracing through SPI. Built-in relational database tracing storage includes GaussDB support.

The events are written asynchronously. When the JVM shuts down, the shutdown hooks of the jobs wait for the running executions, and then the posted events are written, for at most 120 seconds. With the Spring Boot Starter or the Spring namespace, closing the application context shuts down its jobs, and before the beans, including the data source of the events, are destroyed, waits at most 120 seconds for their traced executions and for the events. The waiting starts after the lifecycle beans of the higher phases, such as the web server, have stopped. An application which shuts jobs down itself and then closes the storage of the events or exits, calls `JobBootstrap.awaitTracingEvents` after `shutdown`, as `shutdown` does not wait for the executions. Events are lost if they are written after the storage is closed, after the waiting has ended, or, with an asynchronous application event multicaster before Spring Framework 6.1, possibly when the context closes.
