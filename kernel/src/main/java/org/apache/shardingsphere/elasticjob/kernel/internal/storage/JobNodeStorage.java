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

package org.apache.shardingsphere.elasticjob.kernel.internal.storage;

import org.apache.shardingsphere.elasticjob.kernel.internal.listener.ListenerNotifierManager;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobRegistry;
import org.apache.shardingsphere.elasticjob.kernel.internal.schedule.JobScheduleController;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.base.LeaderExecutionCallback;
import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.exception.RegExceptionHandler;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Job node storage.
 */
public final class JobNodeStorage {
    
    private final CoordinatorRegistryCenter regCenter;
    
    private final String jobName;
    
    private final JobNodePath jobNodePath;
    
    public JobNodeStorage(final CoordinatorRegistryCenter regCenter, final String jobName) {
        this.regCenter = regCenter;
        this.jobName = jobName;
        jobNodePath = new JobNodePath(jobName);
    }
    
    /**
     * Judge is job node existed or not.
     * 
     * @param node node
     * @return is job node existed or not
     */
    public boolean isJobNodeExisted(final String node) {
        return regCenter.isExisted(jobNodePath.getFullPath(node));
    }
    
    /**
     * Judge is job root node existed or not.
     *
     * @return is job root node existed or not
     */
    public boolean isJobRootNodeExisted() {
        return regCenter.isExisted("/" + jobName);
    }
    
    /**
     * Get job node data.
     * 
     * @param node node
     * @return data of job node
     */
    public String getJobNodeData(final String node) {
        return regCenter.get(jobNodePath.getFullPath(node));
    }
    
    /**
     * Get job node data from registry center directly.
     * 
     * @param node node
     * @return data of job node
     */
    public String getJobNodeDataDirectly(final String node) {
        return regCenter.getDirectly(jobNodePath.getFullPath(node));
    }
    
    /**
     * Get job node children keys.
     * 
     * @param node node
     * @return children keys
     */
    public List<String> getJobNodeChildrenKeys(final String node) {
        return regCenter.getChildrenKeys(jobNodePath.getFullPath(node));
    }
    
    /**
     * Get the keys of the nodes of the job.
     *
     * @return children keys of the job root node, empty if they cannot be read
     */
    public List<String> getJobRootNodeChildrenKeys() {
        return regCenter.getChildrenKeys("/" + jobName);
    }
    
    /**
     * Get job root node data.
     *
     * @return data of job node
     */
    public String getJobRootNodeData() {
        return regCenter.get("/" + jobName);
    }
    
    /**
     * Create job node if needed.
     * 
     * <p>Do not create node if root node not existed, which means job is shutdown.</p>
     * 
     * @param node node
     */
    public void createJobNodeIfNeeded(final String node) {
        if (isJobRootNodeExisted() && !isJobNodeExisted(node)) {
            regCenter.persist(jobNodePath.getFullPath(node), "");
        }
    }
    
    /**
     * Remove job node if existed.
     * 
     * @param node node
     */
    public void removeJobNodeIfExisted(final String node) {
        if (isJobNodeExisted(node)) {
            regCenter.remove(jobNodePath.getFullPath(node));
        }
    }
    
    /**
     * Remove job node only if its data equals the expected data.
     *
     * @param node node
     * @param expectedData data which the job node must have
     * @return whether the job node has been removed
     */
    public boolean removeJobNodeIfEquals(final String node, final String expectedData) {
        return null != expectedData && regCenter.removeIfEquals(jobNodePath.getFullPath(node), expectedData);
    }
    
    /**
     * Remove the job root node, with all the nodes of the job under it.
     */
    public void removeJobRootNode() {
        regCenter.remove("/" + jobName);
    }
    
    /**
     * Remove job node and the nodes under it, without judging whether it is existed.
     *
     * <p>
     * Use it for a node which is only the parent of other nodes. Registry centers other than ZooKeeper have no node for such a parent,
     * so they do not report it as existed, although there are nodes under it.
     * </p>
     * 
     * @param node node
     */
    public void removeJobNode(final String node) {
        regCenter.remove(jobNodePath.getFullPath(node));
    }
    
    /**
     * Fill job node.
     *
     * @param node node
     * @param value data of job node
     */
    public void fillJobNode(final String node, final Object value) {
        regCenter.persist(jobNodePath.getFullPath(node), value.toString());
    }
    
    /**
     * Fill ephemeral job node.
     * 
     * @param node node
     * @param value data of job node
     */
    public void fillEphemeralJobNode(final String node, final Object value) {
        regCenter.persistEphemeral(jobNodePath.getFullPath(node), value.toString());
    }
    
    /**
     * Update job node.
     * 
     * @param node node
     * @param value data of job node
     */
    public void updateJobNode(final String node, final Object value) {
        regCenter.update(jobNodePath.getFullPath(node), value.toString());
    }
    
    /**
     * Replace data.
     * 
     * @param node node
     * @param value to be replaced data
     */
    public void replaceJobNode(final String node, final Object value) {
        regCenter.persist(jobNodePath.getFullPath(node), value.toString());
    }
    
    /**
     * Replace data of job node only if it still holds the expected data, as one operation of the registry center.
     *
     * @param node node
     * @param expectedValue expected data, {@code null} if the node is expected to be absent
     * @param value to be replaced data
     * @return whether the data is replaced, {@code false} if the node does not hold the expected data
     */
    public boolean compareAndSetJobNode(final String node, final String expectedValue, final Object value) {
        return regCenter.compareAndSet(jobNodePath.getFullPath(node), expectedValue, value.toString());
    }
    
    /**
     * Set job node only if its current value is the expected one, as one atomic step of the registry center.
     * 
     * @param node node
     * @param expectedValue expected current value, {@code null} if the node is expected to be absent
     * @param value data of job node
     * @param ephemeral whether a node created by this call is removed when the session of the registry center client ends
     * @return whether the data is set, {@code false} if the current value is not the expected one
     */
    public boolean compareAndSetJobNode(final String node, final String expectedValue, final Object value, final boolean ephemeral) {
        return regCenter.compareAndSet(jobNodePath.getFullPath(node), expectedValue, value.toString(), ephemeral);
    }
    
    /**
     * Replace data to root node.
     *
     * @param value to be replaced data
     */
    public void replaceJobRootNode(final Object value) {
        regCenter.persist("/" + jobName, value.toString());
    }
    
    /**
     * Execute operations in transaction.
     * 
     * @param transactionOperations operations to be executed in transaction
     */
    public void executeInTransaction(final List<TransactionOperation> transactionOperations) {
        List<TransactionOperation> result = new ArrayList<>(transactionOperations.size() + 1);
        result.add(TransactionOperation.opCheckExists("/"));
        result.addAll(transactionOperations);
        try {
            regCenter.executeInTransaction(result);
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
        }
    }
    
    /**
     * Execute operations in transaction, reporting failure instead of swallowing it silently.
     *
     * <p>
     * Only exceptions that the registry center treats as ignorable are reported as {@code false}. Any other exception is still rethrown, as in {@link #executeInTransaction(List)}.
     * </p>
     *
     * @param transactionOperations operations to be executed in transaction
     * @return true if transaction succeeded, false if it failed with an ignored registry-center exception
     */
    public boolean executeInTransactionStrict(final List<TransactionOperation> transactionOperations) {
        List<TransactionOperation> result = new ArrayList<>(transactionOperations.size() + 1);
        result.add(TransactionOperation.opCheckExists("/"));
        result.addAll(transactionOperations);
        try {
            regCenter.executeInTransaction(result);
            return true;
            // CHECKSTYLE:OFF
        } catch (final Exception ex) {
            // CHECKSTYLE:ON
            RegExceptionHandler.handleException(ex);
            return false;
        }
    }
    
    /**
     * Execute in leader server.
     * 
     * @param latchNode node for leader latch
     * @param callback execute callback
     */
    public void executeInLeader(final String latchNode, final LeaderExecutionCallback callback) {
        regCenter.executeInLeader(jobNodePath.getFullPath(latchNode), callback);
    }
    
    /**
     * Execute in leader server, unless the job shuts down while the registry center is unavailable before the leader latch is acquired.
     *
     * @param latchNode node for leader latch
     * @param callback execute callback
     */
    public void executeInLeaderUnlessShutDownWhileUnavailable(final String latchNode, final LeaderExecutionCallback callback) {
        regCenter.executeInLeader(jobNodePath.getFullPath(latchNode), callback, this::isShutDownWhileUnavailable);
    }
    
    /**
     * Judge whether the job is shutting down while the registry center is unavailable.
     *
     * <p>A graceful shutdown waits for the job threads, so a job thread must not wait for the registry center then.</p>
     *
     * @return whether the job is shutting down while the registry center is unavailable
     */
    public boolean isShutDownWhileUnavailable() {
        JobScheduleController jobScheduleController = JobRegistry.getInstance().getJobScheduleController(jobName);
        return null != jobScheduleController && jobScheduleController.isShutdownStarted() && !JobRegistry.getInstance().findAvailableRegistryCenterConnectionVersion(jobName).isPresent();
    }
    
    /**
     * Add connection state listener.
     * 
     * @param listener connection state listener
     */
    public void addConnectionStateListener(final ConnectionStateChangedEventListener listener) {
        regCenter.addConnectionStateChangedEventListener("/" + jobName, listener);
    }
    
    /**
     * Remove the connection state listeners of the job.
     */
    public void removeConnStateListener() {
        regCenter.removeConnStateListener("/" + jobName);
    }
    
    /**
     * Add data listener.
     * 
     * @param listener data listener
     */
    public void addDataListener(final DataChangedEventListener listener) {
        Executor executor = ListenerNotifierManager.getInstance().getJobNotifyExecutor(jobName);
        regCenter.watch("/" + jobName, listener, executor);
    }
    
    /**
     * Remove the data listeners of the job.
     */
    public void removeDataListeners() {
        regCenter.removeDataListeners("/" + jobName);
    }
    
    /**
     * Get registry center time.
     * 
     * @return registry center time
     */
    public long getRegistryCenterTime() {
        return regCenter.getRegistryCenterTime(jobNodePath.getFullPath("systemTime/current"));
    }
}
