+++
title = "Tracing"
weight = 3
chapter = true
+++

ElasticJob provides a tracing function, which can handle important events in the scheduling process through event subscription for query, statistics and monitor.
Built-in tracing storage includes relational databases and Micrometer. Multiple tracing configurations can run for the same job, so RDB tracing and metrics export can operate together. Developers can extend tracing through SPI. Built-in relational database tracing storage includes GaussDB support.
