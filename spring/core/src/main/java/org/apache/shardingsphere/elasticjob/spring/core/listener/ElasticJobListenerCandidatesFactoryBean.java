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

package org.apache.shardingsphere.elasticjob.spring.core.listener;

import lombok.Setter;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.FactoryBean;

import java.util.Collection;

/**
 * Factory bean of the {@link ElasticJobListener} candidates of a job.
 *
 * <p>
 * The candidates are the {@link ElasticJobListener} beans of the Spring container, see {@link ElasticJobListenerCandidates}.
 * They are found when the job bootstrap is created, and a new collection is created for each job,
 * so a bean of prototype scope is a new instance of each job.
 * The bean definition of this factory bean has no property values, so that Spring AOT can generate code for it.
 * </p>
 */
@Setter
public final class ElasticJobListenerCandidatesFactoryBean implements FactoryBean<Collection<ElasticJobListener>>, BeanFactoryAware {
    
    private BeanFactory beanFactory;
    
    @Override
    public Collection<ElasticJobListener> getObject() {
        return ElasticJobListenerCandidates.getCandidates(beanFactory.getBeanProvider(ElasticJobListener.class));
    }
    
    @Override
    public Class<?> getObjectType() {
        return Collection.class;
    }
    
    @Override
    public boolean isSingleton() {
        return false;
    }
}
