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

# Java Precondition Rules

Apply these rules to Java `throw` statements, conditional exception paths, and validation or precondition calls added or changed by the current task.

## Preconditions and Direct Throws

- Use `com.google.common.base.Preconditions` `checkArgument`, `checkState` or `checkNotNull` when a branch does nothing except throw `IllegalArgumentException`, `IllegalStateException` or `NullPointerException` because a required condition is false.
- Pass message arguments as a `%s` template with parameters instead of concatenating the message before the check.
- Throw directly for the exceptions of ElasticJob, such as `JobConfigurationException` and `JobSystemException`, and for exception translation, wrapping and rethrowing.

## Semantic Preservation

- Preserve the exception type, message, cause, condition evaluation order, and surrounding control flow.
- Do not replace existing manual throws mechanically.
- When outcome-sensitive behavior or a required contract cannot be determined, preserve the existing code in implementation mode and mark the affected check as blocked in standalone audit mode.
