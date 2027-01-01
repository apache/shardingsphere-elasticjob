+++
title = "Job Sharding Strategy"
weight = 1
+++

## Average Allocation Strategy

Type: AVG_ALLOCATION

Sharding or average by sharding item.

If the job server number and sharding count cannot be divided, 
the redundant sharding item that cannot be divided will be added to the server with small sequence number in turn.
 
For example: 
1. If there are 3 job servers and the total sharding count is 9, each job server is divided into: 1=[0,1,2], 2=[3,4,5], 3=[6,7,8];
2. If there are 3 job servers and the total sharding count is 8, each job server is divided into: 1=[0,1,6], 2=[2,3,7], 3=[4,5];
3. If there are 3 job servers and the total sharding count is 10, each job server is divided into: 1=[0,1,2,9], 2=[3,4,5], 3=[6,7,8].

## Odevity Strategy

Type: ODEVITY

The registry center returns job instances in descending order of instance ID.
Before applying average allocation, `ODEVITY` reverses this order if the job name's hash code is even and keeps it if the hash code is odd.
This helps spread the load more evenly across servers when several jobs run together.

For three servers with IP addresses `10.0.0.1`, `10.0.0.2` and `10.0.0.3`, the two sharding items are assigned as follows.

| Job name hash code | Instance order | Item 0 | Item 1 |
| --- | --- | --- | --- |
| Even | Ascending | `10.0.0.1` | `10.0.0.2` |
| Odd | Descending | `10.0.0.3` | `10.0.0.2` |

## Round Robin Strategy

Type: ROUND_ROBIN

Sharding for round robin by name job.

## Single Sharding Balance Strategy

Type: SINGLE_SHARDING_BALANCE

Before applying average allocation, this strategy rotates the job-instance order using the job-name hash and current time. For a single-shard job, the selected instance can therefore change across sharding calculations.

A job with a single sharding item and this strategy also moves on to the next job instance each time a run completes, if another job instance is available. This assigns the sharding item again, which increases the [fencing token](/en/user-manual/usage/job-api/job-interface/#fencing-token) of the sharding item.
