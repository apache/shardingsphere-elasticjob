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

package org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture;

import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;

/**
 * Distribute once listener of a type that records its calls.
 */
public class RecordingDistributeOnceElasticJobListener extends AbstractDistributeOnceElasticJobListener {
    
    private final String type;
    
    private final CallRecorder recorder;
    
    public RecordingDistributeOnceElasticJobListener(final String type, final CallRecorder recorder) {
        super(10000L, 10000L);
        this.type = type;
        this.recorder = recorder;
    }
    
    @Override
    public void doBeforeJobExecutedAtLastStarted(final ShardingContexts shardingContexts) {
        recorder.getRecords().add(type + ":last-started:" + shardingContexts.getJobName());
    }
    
    @Override
    public void doAfterJobExecutedAtLastCompleted(final ShardingContexts shardingContexts) {
        recorder.getRecords().add(type + ":last-completed:" + shardingContexts.getJobName());
    }
    
    @Override
    public String getType() {
        return type;
    }
}
