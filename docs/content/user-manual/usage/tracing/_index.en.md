+++
title = "Tracing"
weight = 3
chapter = true
+++

ElasticJob provides a tracing function, which can handle important events in the scheduling process through event subscription for query, statistics and monitor.
Built-in tracing storage includes relational databases and Micrometer. Multiple tracing configurations can run for the same job, so RDB tracing and metrics export can operate together. Developers can extend tracing through SPI. Built-in relational database tracing storage includes GaussDB support.

The events are written asynchronously. When the JVM shuts down, it waits for the shutdown of the jobs, and then at most 120 seconds for the executions which are still running and the events which are not written yet. With the Spring Boot Starter or the Spring namespace, closing the application context shuts down its jobs and waits in the same way, at most 120 seconds, for their executions and events before the beans, including the data source of the events, are destroyed. Events written after the application has closed the storage in another way, or after the waiting has ended, are lost.
