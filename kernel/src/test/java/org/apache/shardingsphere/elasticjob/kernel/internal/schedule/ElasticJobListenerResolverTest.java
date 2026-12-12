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

package org.apache.shardingsphere.elasticjob.kernel.internal.schedule;

import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestAliasElasticJobListener;
import org.apache.shardingsphere.elasticjob.kernel.listener.fixture.TestElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;
import org.apache.shardingsphere.infra.spi.type.typed.TypedSPILoader;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticJobListenerResolverTest {
    
    @Test
    void assertResolveWithoutCandidatesLoadsListenerBySpi() {
        List<ElasticJobListener> actual = new ArrayList<>(ElasticJobListenerResolver.resolve(createJobConfiguration("TEST"), Collections.emptyList()));
        assertThat(actual.size(), is(1));
        assertThat(actual.get(0), instanceOf(TestElasticJobListener.class));
    }
    
    @Test
    void assertResolveWithoutListenerTypes() {
        assertTrue(ElasticJobListenerResolver.resolve(createJobConfiguration(), Collections.singletonList(new CandidateListener("TEST"))).isEmpty());
    }
    
    @Test
    void assertResolveWithoutListenerTypesDoesNotIterateCandidates() {
        assertTrue(ElasticJobListenerResolver.resolve(createJobConfiguration(), () -> {
            throw new IllegalStateException("The candidates are not needed.");
        }).isEmpty());
    }
    
    @Test
    void assertResolveIteratesCandidatesOnceForAllListenerTypes() {
        AtomicInteger iterationCount = new AtomicInteger();
        CandidateListener first = new CandidateListener("first");
        CandidateListener last = new CandidateListener("last");
        ElasticJobListenerResolver.resolve(createJobConfiguration("first", "last"), () -> {
            iterationCount.incrementAndGet();
            return Arrays.<ElasticJobListener>asList(first, last).iterator();
        });
        assertThat(iterationCount.get(), is(1));
    }
    
    @Test
    void assertResolveWithUnusableCandidate() {
        JobConfigurationException actual = assertThrows(JobConfigurationException.class, () -> ElasticJobListenerResolver.resolve(
                createJobConfiguration("unusable"), Collections.singletonList(new UnusableElasticJobListener(new CandidateListener("unusable"), "It is broken."))));
        assertThat(actual.getMessage(), containsString("`unusable`"));
        assertThat(actual.getMessage(), containsString("`test_job`"));
        assertThat(actual.getMessage(), containsString("It is broken."));
    }
    
    @Test
    void assertResolveWithUnusableCandidateOfAnotherType() {
        CandidateListener candidate = new CandidateListener("usable");
        assertThat(ElasticJobListenerResolver.resolve(createJobConfiguration("usable"),
                Arrays.asList(new UnusableElasticJobListener(new CandidateListener("unusable"), "It is broken."), candidate)).iterator().next(), sameInstance(candidate));
    }
    
    @Test
    void assertResolveWithAmbiguousUnusableCandidate() {
        JobConfigurationException actual = assertThrows(JobConfigurationException.class, () -> ElasticJobListenerResolver.resolve(createJobConfiguration("shared"),
                Arrays.asList(new UnusableElasticJobListener(new OtherCandidateListener("shared"), "It is broken."), new CandidateListener("shared"))));
        assertThat(actual.getMessage(), containsString("is ambiguous"));
        assertThat(actual.getMessage(), containsString(OtherCandidateListener.class.getName()));
    }
    
    @Test
    void assertResolveWithCandidatePreferredToSpi() {
        CandidateListener candidate = new CandidateListener("TEST");
        List<ElasticJobListener> actual = new ArrayList<>(ElasticJobListenerResolver.resolve(createJobConfiguration("TEST"), Collections.singletonList(candidate)));
        assertThat(actual.size(), is(1));
        assertThat(actual.get(0), sameInstance(candidate));
    }
    
    @Test
    void assertResolveWithCandidatesOfOtherTypesLoadsListenerBySpi() {
        List<ElasticJobListener> actual = new ArrayList<>(ElasticJobListenerResolver.resolve(createJobConfiguration("TEST"), Collections.singletonList(new CandidateListener("OTHER"))));
        assertThat(actual.size(), is(1));
        assertThat(actual.get(0), instanceOf(TestElasticJobListener.class));
    }
    
    @Test
    void assertResolveKeepsOrderOfListenerTypes() {
        CandidateListener first = new CandidateListener("first");
        CandidateListener last = new CandidateListener("last");
        List<ElasticJobListener> actual = new ArrayList<>(ElasticJobListenerResolver.resolve(createJobConfiguration("last", "TEST", "first"), Arrays.asList(first, last)));
        assertThat(actual.size(), is(3));
        assertThat(actual.get(0), sameInstance(last));
        assertThat(actual.get(1), instanceOf(TestElasticJobListener.class));
        assertThat(actual.get(2), sameInstance(first));
    }
    
    @Test
    void assertResolveIgnoresCaseOfType() {
        CandidateListener candidate = new CandidateListener("simpleJobListener");
        assertThat(resolveFirst(createJobConfiguration("SIMPLEJOBLISTENER"), candidate), sameInstance(candidate));
        assertThat(resolveFirst(createJobConfiguration("simplejoblistener"), candidate), sameInstance(candidate));
    }
    
    @Test
    void assertResolveWithTypeAlias() {
        CandidateListener candidate = new CandidateListener("main", "alias_a", "ALIAS_B");
        assertThat(resolveFirst(createJobConfiguration("alias_a"), candidate), sameInstance(candidate));
        assertThat(resolveFirst(createJobConfiguration("ALIAS_B"), candidate), sameInstance(candidate));
    }
    
    @Test
    void assertResolveWithTypeAliasIsCaseSensitive() {
        CandidateListener candidate = new CandidateListener("main", "alias_a");
        assertThrows(ServiceProviderNotFoundException.class, () -> resolveFirst(createJobConfiguration("ALIAS_A"), candidate));
    }
    
    @Test
    void assertResolveWithNullTypeNeverMatches() {
        assertThat(resolveFirst(createJobConfiguration("TEST"), new CandidateListener(null)), instanceOf(TestElasticJobListener.class));
    }
    
    @Test
    void assertResolveWithNonStringTypeMatchesByAliasOnly() {
        CandidateListener candidate = new CandidateListener(1, "alias_a");
        assertThat(resolveFirst(createJobConfiguration("alias_a"), candidate), sameInstance(candidate));
        assertThrows(ServiceProviderNotFoundException.class, () -> resolveFirst(createJobConfiguration("1"), candidate));
    }
    
    @Test
    void assertResolveWithAmbiguousCandidates() {
        JobConfigurationException actual = assertThrows(JobConfigurationException.class, () -> ElasticJobListenerResolver.resolve(
                createJobConfiguration("simpleJobListener"), Arrays.asList(new CandidateListener("simpleJobListener"), new OtherCandidateListener("SIMPLEJOBLISTENER"))));
        assertThat(actual.getMessage(), containsString("`simpleJobListener`"));
        assertThat(actual.getMessage(), containsString("`test_job`"));
        assertThat(actual.getMessage(), containsString(CandidateListener.class.getName()));
        assertThat(actual.getMessage(), containsString(OtherCandidateListener.class.getName()));
    }
    
    @Test
    void assertResolveWithAmbiguousCandidatesOfTypeAndAlias() {
        assertThrows(JobConfigurationException.class, () -> ElasticJobListenerResolver.resolve(
                createJobConfiguration("shared"), Arrays.asList(new CandidateListener("shared"), new OtherCandidateListener("other", "shared"))));
    }
    
    @Test
    void assertResolveWithSameCandidateTwiceIsNotAmbiguous() {
        CandidateListener candidate = new CandidateListener("simpleJobListener");
        assertThat(ElasticJobListenerResolver.resolve(createJobConfiguration("simpleJobListener"), Arrays.asList(candidate, candidate)).iterator().next(), sameInstance(candidate));
    }
    
    @Test
    void assertResolveWithCandidatesOfDifferentTypesIsNotAmbiguous() {
        CandidateListener first = new CandidateListener("first");
        CandidateListener second = new OtherCandidateListener("second");
        assertThat(ElasticJobListenerResolver.resolve(createJobConfiguration("second"), Arrays.asList(first, second)).iterator().next(), sameInstance(second));
    }
    
    @Test
    void assertResolveWithUnknownType() {
        assertThrows(ServiceProviderNotFoundException.class, () -> resolveFirst(createJobConfiguration("unknown"), new CandidateListener("other")));
    }
    
    @Test
    void assertResolveMatchesTypeInTheSameWayAsTypedSpiLoader() {
        CandidateListener candidate = new CandidateListener("ALIASED", "alias_a", "ALIAS_B");
        for (String each : Arrays.asList("ALIASED", "aliased", "AliaSed", "alias_a", "ALIAS_A", "ALIAS_B", "alias_b", "unknown", "")) {
            boolean expected = TypedSPILoader.findService(ElasticJobListener.class, each).filter(TestAliasElasticJobListener.class::isInstance).isPresent();
            assertThat(String.format("type `%s`", each), isResolvedToCandidate(candidate, each), is(expected));
        }
    }
    
    private boolean isResolvedToCandidate(final CandidateListener candidate, final String type) {
        try {
            return candidate == resolveFirst(createJobConfiguration(type), candidate);
        } catch (final ServiceProviderNotFoundException ignored) {
            return false;
        }
    }
    
    private ElasticJobListener resolveFirst(final JobConfiguration jobConfig, final CandidateListener candidate) {
        return ElasticJobListenerResolver.resolve(jobConfig, Collections.singletonList(candidate)).iterator().next();
    }
    
    private JobConfiguration createJobConfiguration(final String... jobListenerTypes) {
        return JobConfiguration.newBuilder("test_job", 3).jobListenerTypes(jobListenerTypes).build();
    }
    
    private static class CandidateListener implements ElasticJobListener {
        
        private final Object type;
        
        private final Collection<Object> typeAliases;
        
        CandidateListener(final Object type, final Object... typeAliases) {
            this.type = type;
            this.typeAliases = Arrays.asList(typeAliases);
        }
        
        @Override
        public void beforeJobExecuted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
        }
        
        @Override
        public Object getType() {
            return type;
        }
        
        @Override
        public Collection<Object> getTypeAliases() {
            return typeAliases;
        }
    }
    
    private static final class OtherCandidateListener extends CandidateListener {
        
        OtherCandidateListener(final Object type, final Object... typeAliases) {
            super(type, typeAliases);
        }
    }
}
