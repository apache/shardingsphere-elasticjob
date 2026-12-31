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

package org.apache.shardingsphere.elasticjob.reg.base;

import org.apache.shardingsphere.elasticjob.reg.base.transaction.TransactionOperation;
import org.apache.shardingsphere.elasticjob.reg.listener.ConnectionStateChangedEventListener;
import org.apache.shardingsphere.elasticjob.reg.listener.DataChangedEventListener;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * Coordinator registry center.
 */
public interface CoordinatorRegistryCenter extends RegistryCenter {
    
    /**
     * Get value from registry center directly, without reading the cache added by {@link #addCacheData(String)}.
     * 
     * @param key key
     * @return value
     */
    String getDirectly(String key);
    
    /**
     * Get children keys.
     * 
     * @param key key
     * @return children keys
     */
    List<String> getChildrenKeys(String key);
    
    /**
     * Get children number.
     *
     * @param key key
     * @return children number
     */
    int getNumChildren(String key);
    
    /**
     * Persist ephemeral data.
     * 
     * @param key key
     * @param value value
     */
    void persistEphemeral(String key, String value);
    
    /**
     * Persist sequential data.
     *
     * @param key key
     * @param value value
     * @return value which include 10 digital
     */
    String persistSequential(String key, String value);
    
    /**
     * Persist ephemeral sequential data.
     * 
     * @param key key
     */
    void persistEphemeralSequential(String key);
    
    /**
     * Add data to cache.
     * 
     * @param cachePath cache path
     */
    void addCacheData(String cachePath);
    
    /**
     * Evict data from cache.
     *
     * @param cachePath cache path
     */
    void evictCacheData(String cachePath);
    
    /**
     * Execute in leader.
     *
     * @param key key
     * @param callback callback of leader
     */
    void executeInLeader(String key, LeaderExecutionCallback callback);
    
    /**
     * Execute in leader, and give up the wait for the leadership once told to.
     *
     * <p>A registry center which does not override this keeps waiting, as {@link #executeInLeader(String, LeaderExecutionCallback)} does.</p>
     *
     * @param key key
     * @param callback callback of leader, which is not executed if the wait is given up
     * @param giveUp asked repeatedly on the calling thread while it waits for the leadership, tells whether to give up the wait
     */
    default void executeInLeader(String key, LeaderExecutionCallback callback, BooleanSupplier giveUp) {
        executeInLeader(key, callback);
    }
    
    /**
     * Watch changes of a key.
     *
     * @param key key to be watched
     * @param listener data listener
     * @param executor event notify executor
     */
    void watch(String key, DataChangedEventListener listener, Executor executor);
    
    /**
     * Add connection state changed event listener to registry center.
     *
     * @param key key to be watched.
     * @param listener connection state changed event listener
     */
    void addConnectionStateChangedEventListener(String key, ConnectionStateChangedEventListener listener);
    
    /**
     * Remove data only if its value equals the expected value.
     *
     * <p>
     * The value is checked and the data is removed in one operation, so data which another client has written after it was read is not removed.
     * A registry center which compares a version of the data instead of its value, such as ZooKeeper, cannot tell data which another client has removed and written again
     * after it was read from the data which was read, if both have the same version. So a caller which removes data written by another client does it under a lock.
     * </p>
     *
     * <p>
     * The key must not have children, and the expected value must not be {@code null}.
     * </p>
     *
     * @param key key
     * @param expectedValue value the data must have to be removed
     * @return whether the data has been removed, which is {@code false} if the key does not exist or holds another value
     */
    boolean removeIfEquals(String key, String expectedValue);
    
    /**
     * Execute operations in transaction.
     *
     * @param transactionOperations operations
     * @throws Exception exception
     */
    void executeInTransaction(List<TransactionOperation> transactionOperations) throws Exception;
    
    /**
     * Replace the value of a key only if the key still holds the expected value, as one operation of the registry center.
     *
     * <p>
     * The write is conditional, so a concurrent writer which has changed the value makes the write fail rather than be overwritten.
     * A registry center which is unavailable does not make the write, and the write fails the same way.
     * </p>
     *
     * @param key key
     * @param expectedValue expected current value, {@code null} if the key is expected to be absent
     * @param value new value
     * @return whether the value is replaced, {@code false} if the key does not hold the expected value
     */
    default boolean compareAndSet(final String key, final String expectedValue, final String value) {
        return compareAndSet(key, expectedValue, value, false);
    }
    
    /**
     * Set the value of a key only if its current value is the expected one, as one atomic step of the registry center.
     *
     * @param key key
     * @param expectedValue expected current value, {@code null} if the key is expected to be absent
     * @param value value to set
     * @param ephemeral whether a key created by this call is removed when the session of the registry center client ends. Whether the session of a key which exists
     *                  changes is up to the registry center: ZooKeeper leaves the key with the session which created it, also when another client writes it. A caller
     *                  which needs the key to end with its own session removes it with {@link #removeIfEquals(String, String)} first
     * @return whether the value is set, {@code false} if the current value is not the expected one
     */
    boolean compareAndSet(String key, String expectedValue, String value, boolean ephemeral);
    
    /**
     * Remove all data listeners that have been bound to the current key.
     * @param key key to be watched
     */
    void removeDataListeners(String key);
    
    /**
     * Remove conn state listener that have been bound to the current key.
     * @param key key to be watched
     */
    void removeConnStateListener(String key);
    
    /**
     * Whether the calling thread is one which the registry center reports its connection states on, so that a listener which blocks it delays the reports which
     * follow. A registry center which also reports states on a thread which calls it, and whose call only returns once the listeners are done, answers
     * {@code false} on such a thread.
     *
     * @return whether the calling thread reports connection states
     */
    default boolean isReportingConnectionStatesOnCurrentThread() {
        return true;
    }
}
