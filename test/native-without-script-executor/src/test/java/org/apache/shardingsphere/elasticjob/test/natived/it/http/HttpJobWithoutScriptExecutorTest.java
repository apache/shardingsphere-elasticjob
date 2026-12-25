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

package org.apache.shardingsphere.elasticjob.test.natived.it.http;

import com.sun.net.httpserver.HttpServer;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.bootstrap.type.ScheduleJobBootstrap;
import org.apache.shardingsphere.elasticjob.http.props.HttpJobProperties;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryConfiguration;
import org.apache.shardingsphere.elasticjob.reg.memory.MemoryRegistryCenter;
import org.apache.shardingsphere.elasticjob.spi.executor.item.type.TypedJobItemExecutor;
import org.apache.shardingsphere.infra.spi.ShardingSphereServiceLoader;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledInNativeImage;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;

/**
 * An HTTP job sends the sharding context of its sharding item under GraalVM Native Image when the script executor is not in the image.
 *
 * <p>Gson reads the fields of the sharding context by reflection, so the reachability metadata has to register them whichever job executors are in the image.
 * The native tests of the module {@code elasticjob-test-native} cannot tell, because the script executor is always in their image.</p>
 */
@EnabledInNativeImage
class HttpJobWithoutScriptExecutorTest {
    
    private static final String JOB_NAME = "nativeHttpWithoutScriptExecutorJob";
    
    private static final List<String> RECEIVED_SHARDING_CONTEXTS = new CopyOnWriteArrayList<>();
    
    private static HttpServer httpServer;
    
    private static CoordinatorRegistryCenter regCenter;
    
    @BeforeAll
    static void beforeAll() throws IOException {
        regCenter = new MemoryRegistryCenter(new MemoryConfiguration("elasticjob-test-native-without-script-executor"));
        regCenter.init();
        httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/", exchange -> {
            RECEIVED_SHARDING_CONTEXTS.add(String.valueOf(exchange.getRequestHeaders().getFirst(HttpJobProperties.SHARDING_CONTEXT_KEY)));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        httpServer.start();
    }
    
    @AfterAll
    static void afterAll() {
        if (null != httpServer) {
            httpServer.stop(0);
        }
        if (null != regCenter) {
            regCenter.close();
        }
    }
    
    @Test
    void assertImageHasHttpExecutorWithoutScriptExecutor() {
        List<String> actual = new ArrayList<>();
        for (TypedJobItemExecutor each : ShardingSphereServiceLoader.getServiceInstances(TypedJobItemExecutor.class)) {
            actual.add(String.valueOf(each.getType()));
        }
        assertThat(actual, hasItem("HTTP"));
        assertThat(actual, not(hasItem("SCRIPT")));
    }
    
    @Test
    void assertHttpJobSendsShardingContext() {
        ScheduleJobBootstrap jobBootstrap = new ScheduleJobBootstrap(regCenter, "HTTP",
                JobConfiguration.newBuilder(JOB_NAME, 3)
                        .setProperty(HttpJobProperties.URI_KEY, "http://127.0.0.1:" + httpServer.getAddress().getPort() + "/" + JOB_NAME)
                        .setProperty(HttpJobProperties.METHOD_KEY, "GET")
                        .cron("0/5 * * * * ?")
                        .jobParameter("jobParameter")
                        .shardingItemParameters("0=Norddorf,1=Bordeaux,2=Somerset")
                        .build());
        jobBootstrap.schedule();
        try {
            Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                List<String> actual = new ArrayList<>(RECEIVED_SHARDING_CONTEXTS);
                assertShardingContext(actual, 0, "Norddorf");
                assertShardingContext(actual, 1, "Bordeaux");
                assertShardingContext(actual, 2, "Somerset");
            });
        } finally {
            jobBootstrap.shutdown();
        }
    }
    
    private void assertShardingContext(final List<String> actual, final int shardingItem, final String shardingParameter) {
        assertThat(actual, hasItem(allOf(
                containsString("\"jobName\":\"" + JOB_NAME + "\""), containsString("\"taskId\":\"" + JOB_NAME + "@-@"), containsString("\"shardingTotalCount\":3"),
                containsString("\"jobParameter\":\"jobParameter\""), containsString("\"shardingItem\":" + shardingItem), containsString("\"shardingParameter\":\"" + shardingParameter + "\""))));
    }
}
