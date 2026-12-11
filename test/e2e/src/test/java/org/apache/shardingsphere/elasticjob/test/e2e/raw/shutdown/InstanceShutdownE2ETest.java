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

package org.apache.shardingsphere.elasticjob.test.e2e.raw.shutdown;

import org.apache.shardingsphere.elasticjob.kernel.internal.instance.ShutdownListenerManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.lifecycle.internal.operate.JobOperateAPIImpl;
import org.apache.shardingsphere.elasticjob.reg.zookeeper.ZookeeperRegistryCenter;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.BaseE2ETest;
import org.apache.shardingsphere.elasticjob.test.e2e.raw.fixture.job.E2EFixtureJobImpl;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import javax.management.JMException;
import javax.management.MBeanServer;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

public abstract class InstanceShutdownE2ETest extends BaseE2ETest {
    
    protected InstanceShutdownE2ETest(final TestType type) {
        super(type, new E2EFixtureJobImpl());
    }
    
    @Test
    void assertShutdownByOperateAPI() {
        String instancePath = getInstancePath();
        assertTrue(getRegistryCenter().isExisted(instancePath));
        new JobOperateAPIImpl(getRegistryCenter()).shutdown(getJobName(), JobRegistry.getInstance().getJobInstance(getJobName()).getServerIp());
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> JobRegistry.getInstance().isShutdown(getJobName()));
        assertFalse(getRegistryCenter().isExisted(instancePath));
    }
    
    // The server removes the ephemeral nodes of an expired session and notifies the watchers while the client is still connected,
    // so the removal of the instance node is seen before the connection state changes. The job must neither shut down nor stay without its instance node.
    @Test
    void assertNotShutdownBySessionExpiration() throws Exception {
        String instancePath = getInstancePath();
        assertTrue(getRegistryCenter().isExisted(instancePath));
        long sessionId = getSessionId();
        terminateSession(sessionId);
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).ignoreExceptions().until(() -> sessionId != getSessionId() && getRegistryCenter().isExisted(instancePath));
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).during(ShutdownListenerManager.SHUTDOWN_CONFIRMATION_DELAY_MILLISECONDS + 2000L, TimeUnit.MILLISECONDS)
                .until(() -> !JobRegistry.getInstance().isShutdown(getJobName()) && getRegistryCenter().isExisted(instancePath));
    }
    
    private String getInstancePath() {
        return "/" + getJobName() + "/instances/" + JobRegistry.getInstance().getJobInstance(getJobName()).getJobInstanceId();
    }
    
    private long getSessionId() throws Exception {
        return ((ZookeeperRegistryCenter) getRegistryCenter()).getClient().getZookeeperClient().getZooKeeper().getSessionId();
    }
    
    private void terminateSession(final long sessionId) throws JMException {
        MBeanServer mBeanServer = ManagementFactory.getPlatformMBeanServer();
        String expectedSessionId = "0x" + Long.toHexString(sessionId);
        for (ObjectName each : mBeanServer.queryNames(new ObjectName("org.apache.ZooKeeperService:name1=Connections,*"), null)) {
            if (expectedSessionId.equals(mBeanServer.getAttribute(each, "SessionId"))) {
                mBeanServer.invoke(each, "terminateSession", null, null);
                return;
            }
        }
        fail("Cannot find the connection of session " + expectedSessionId + " in ZooKeeper server.");
    }
}
