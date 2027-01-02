<!--
  Licensed to the Apache Software Foundation (ASF) under one or more
  contributor license agreements.  See the NOTICE file distributed with
  this work for additional information regarding copyright ownership.
  The ASF licenses this file to You under the Apache License, Version 2.0
  (the "License"); you may not use this file except in compliance with
  the License.  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
-->

# Runtime Triage

- For job startup and scheduling behavior, run a focused test of the owning module with explicit upstream modules, or an example under `examples` with a current-source IDE run. Record the entry point, registry center type, connection settings, command, and exit code.
- For registry center behavior, prefer the embedded ZooKeeper of `test/util` or the memory registry center, and start an etcd, Nacos or ZooKeeper container only when the behavior under test needs that service.
- Keep the Java API, YAML, annotation, Spring Boot Starter and Spring Namespace configurations of the affected behavior aligned; call out default changes.
- For startup, election, sharding, failover or execution failures, inspect the application logs and relevant `target/surefire-reports`; correlate decisive lines with the job configuration, the registry center paths and values, session state, the number of instances and the owning data-flow step. Report the job configuration, owning module, and focused test. Do not edit generated output.
- For a sandbox or network denial, report the command, failure, and safe alternative or required authorization.
- When an E2E, integration, native or container-backed smoke fails, hangs, or times out, stop rerunning. Classify it as environment, classpath, stale snapshot, dependency, test design, registry center implementation, data setup, assertion logic, or external-service behavior, then record evidence and minimum fix scope before changing code or configuration. Complete deterministic prerequisites such as classpath consistency, stale-bytecode checks, dependency alignment, or required evidence capture before running one matching sentinel; if it fails unexpectedly, return to analysis.
