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

package org.apache.shardingsphere.elasticjob.spring.namespace.fixture.job.blocking;

import com.google.common.util.concurrent.Uninterruptibles;
import lombok.Getter;
import org.apache.shardingsphere.elasticjob.annotation.ElasticJobConfiguration;
import org.apache.shardingsphere.elasticjob.simple.job.SimpleJob;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@ElasticJobConfiguration(jobName = "blockingScannedJob", shardingTotalCount = 1)
@Getter
public final class BlockingElasticJob implements SimpleJob {
    
    private final CountDownLatch started = new CountDownLatch(1);
    
    @Override
    public void execute(final ShardingContext shardingContext) {
        started.countDown();
        // Goes on when it is interrupted, so that it is still running while the context closes.
        Uninterruptibles.sleepUninterruptibly(3L, TimeUnit.SECONDS);
    }
}
