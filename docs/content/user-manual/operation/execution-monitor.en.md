+++
title = "Execution Monitor"
weight = 3
chapter = true
+++

By monitoring several key nodes in the zookeeper registry of ElasticJob, the job running status monitoring function can be completed.

## Monitoring job server alive

Listen for the existence of node job_name\instances\job_instance_id. This node is a temporary node. If the job server is offline, the node will be deleted.

## Monitoring sharding items running

Listen for the existence of node job_name\sharding\item\running. This node is created when a sharding item starts executing and is removed when the item completes.

- When the registry connection is restored, running nodes of the sharding items which are still executing are kept; only the nodes of items which are no longer executing are cleared.
- Before an execution, running nodes which name the local instance while it executes no sharding item of the job are removed.
- When the job is shut down, the running node of a sharding item which is still executing is kept until the item returns, and is removed after that.
