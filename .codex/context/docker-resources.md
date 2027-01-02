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

# Docker Resources

Read this file before a command or test which starts containers, such as a Testcontainers test.

- Reuse an image which is already present, and pull one only when the verification needs it.
- Take image versions from the `DockerImageName.parse` calls in the tests; do not substitute another or a floating tag.
- Clean up only the containers which the current task started; leave other containers, images, volumes and data alone.
