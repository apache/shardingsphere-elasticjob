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

package org.apache.shardingsphere.elasticjob.spring.namespace.fixture.listenerbean;

import lombok.RequiredArgsConstructor;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;

/**
 * Aspect of the listener beans whose names start with {@code proxied}, which records the calls of the job.
 */
@Aspect
@RequiredArgsConstructor
public class ListenerAspect {
    
    private final ListenerRecorder recorder;
    
    /**
     * Record the call of a listener.
     *
     * @param joinPoint join point
     */
    @Before("bean(proxied*) && execution(* *JobExecuted(..))")
    public void before(final JoinPoint joinPoint) {
        recorder.getRecords().add("advice:" + joinPoint.getSignature().getName());
    }
}
