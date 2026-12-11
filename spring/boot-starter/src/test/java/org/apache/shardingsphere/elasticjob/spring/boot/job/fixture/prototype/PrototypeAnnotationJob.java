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

package org.apache.shardingsphere.elasticjob.spring.boot.job.fixture.prototype;

import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.springframework.context.annotation.Scope;

import java.util.concurrent.atomic.AtomicInteger;

@ElasticJobConfiguration(jobName = "prototypeScannerJob", shardingTotalCount = 1, overwrite = true)
@Scope("prototype")
public class PrototypeAnnotationJob implements SimpleJob {
    
    private static final AtomicInteger INSTANCES = new AtomicInteger();
    
    public PrototypeAnnotationJob() {
        INSTANCES.incrementAndGet();
    }
    
    /**
     * Get the number of instances of the job which are created.
     *
     * @return instances count
     */
    public static int getInstances() {
        return INSTANCES.get();
    }
    
    /**
     * Reset the number of instances.
     */
    public static void reset() {
        INSTANCES.set(0);
    }
    
    @Override
    public void execute(final ShardingContext shardingContext) {
    }
}
