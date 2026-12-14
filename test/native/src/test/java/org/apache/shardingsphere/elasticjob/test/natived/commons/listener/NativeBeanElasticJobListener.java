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

import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;

/**
 * Listener bean in native tests, which is not registered by SPI and has its dependency injected by the Spring container.
 */
public class NativeBeanElasticJobListener implements ElasticJobListener {
    
    public static final String TYPE = "nativeBeanListener";
    
    private final NativeListenerRecorder recorder;
    
    public NativeBeanElasticJobListener(final NativeListenerRecorder recorder) {
        this.recorder = recorder;
    }
    
    @Override
    public void beforeJobExecuted(final ShardingContexts shardingContexts) {
        recorder.add("before:" + shardingContexts.getJobName());
    }
    
    @Override
    public void afterJobExecuted(final ShardingContexts shardingContexts) {
        recorder.add("after:" + shardingContexts.getJobName());
    }
    
    @Override
    public String getType() {
        return TYPE;
    }
}
