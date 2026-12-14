/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.shardingsphere.elasticjob.test.natived.commons.listener;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Recorder of the calls of the listener beans in native tests, which stands for a dependency injected into a listener bean.
 */
public class NativeListenerRecorder {
    
    private final List<String> records = new CopyOnWriteArrayList<>();
    
    /**
     * Record a call.
     *
     * @param record record
     */
    public void add(final String record) {
        records.add(record);
    }
    
    /**
     * Judge whether a call is recorded.
     *
     * @param record record
     * @return whether the call is recorded
     */
    public boolean contains(final String record) {
        return records.contains(record);
    }
}
