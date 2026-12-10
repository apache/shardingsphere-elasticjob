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

package org.apache.shardingsphere.elasticjob.spring.boot.listener;

import org.aopalliance.intercept.MethodInterceptor;
import org.apache.shardingsphere.elasticjob.bootstrap.JobBootstrap;
import org.apache.shardingsphere.elasticjob.bootstrap.type.OneOffJobBootstrap;
import org.apache.shardingsphere.elasticjob.kernel.listener.AbstractDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.ElasticJobListener;
import org.apache.shardingsphere.elasticjob.spi.listener.param.ShardingContexts;
import org.apache.shardingsphere.elasticjob.spring.boot.job.ElasticJobAutoConfiguration;
import org.apache.shardingsphere.elasticjob.spring.boot.job.fixture.listener.LogElasticJobListener;
import org.apache.shardingsphere.elasticjob.spring.boot.job.fixture.listener.NoopElasticJobListener;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.CallRecorder;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.ComponentElasticJobListener;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.NoopSimpleJob;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.RecordingDistributeOnceElasticJobListener;
import org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.RecordingElasticJobListener;
import org.apache.shardingsphere.elasticjob.spring.core.scanner.ElasticJobScan;
import org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils;
import org.apache.shardingsphere.infra.spi.exception.ServiceProviderNotFoundException;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.autoproxy.BeanNameAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that the {@link ElasticJobListener} beans of the container are used by the jobs whose job listener types match them.
 */
class ElasticJobListenerBeanTest {
    
    @Test
    void assertComponentListenerOfPropertiesJob() {
        run(createContextRunner("listener-bean-properties", ComponentListenerConfiguration.class).withPropertyValues(createJobProperties("propertiesBeanJob", "componentListener")), context -> {
            CallRecorder recorder = context.getBean(CallRecorder.class);
            assertThat(context.getBean(ComponentElasticJobListener.class).getRecorder(), sameInstance(recorder));
            context.getBean("propertiesBeanJobBootstrap", OneOffJobBootstrap.class).execute();
            awaitRecord(recorder, "componentListener:after:propertiesBeanJob");
            assertThat(recorder.getRecords(), contains("componentListener:before:propertiesBeanJob", "componentListener:after:propertiesBeanJob"));
        });
    }
    
    @Test
    void assertComponentListenerOfPropertiesJobWithJobType() {
        run(createContextRunner("listener-bean-properties-type", ComponentListenerConfiguration.class).withPropertyValues(
                "elasticjob.jobs.typedBeanJob.elasticJobType=PRINT",
                "elasticjob.jobs.typedBeanJob.jobBootstrapBeanName=typedBeanJobBootstrap",
                "elasticjob.jobs.typedBeanJob.shardingTotalCount=1",
                "elasticjob.jobs.typedBeanJob.jobListenerTypes=componentListener",
                "elasticjob.jobs.typedBeanJob.props.print.content=test"), context -> {
                    CallRecorder recorder = context.getBean(CallRecorder.class);
                    context.getBean("typedBeanJobBootstrap", OneOffJobBootstrap.class).execute();
                    awaitRecord(recorder, "componentListener:after:typedBeanJob");
                    assertThat(recorder.getRecords(), contains("componentListener:before:typedBeanJob", "componentListener:after:typedBeanJob"));
                });
    }
    
    @Test
    void assertComponentListenerOfAnnotationJob() {
        run(createContextRunner("listener-bean-annotation", ComponentListenerConfiguration.class, AnnotationJobScanConfiguration.class), context -> {
            CallRecorder recorder = context.getBean(CallRecorder.class);
            context.getBean("beanListenerAnnotationJob", OneOffJobBootstrap.class).execute();
            awaitRecord(recorder, "componentListener:after:beanListenerAnnotationJob");
            assertThat(recorder.getRecords(), contains("componentListener:before:beanListenerAnnotationJob", "componentListener:after:beanListenerAnnotationJob"));
        });
    }
    
    @Test
    void assertSpiListenerOfAnnotationJobIsUsedWithoutListenerBean() {
        run(createContextRunner("listener-bean-annotation-spi", AnnotationJobScanConfiguration.class, ComponentListenerConfiguration.class), context -> {
            List<ElasticJobListener> actual = getJobListeners(context, "spiListenerAnnotationJob");
            assertThat(actual.size(), is(1));
            assertThat(actual.get(0), instanceOf(NoopElasticJobListener.class));
        });
    }
    
    @Test
    void assertSpiListenersOfPropertiesJobAreUsedWithoutListenerBean() {
        run(createContextRunner("listener-bean-spi", JobBeansConfiguration.class).withPropertyValues(createJobProperties("spiJob", "NOOP,LOG")), context -> {
            List<ElasticJobListener> actual = getJobListeners(context, "spiJobBootstrap");
            assertThat(actual.size(), is(2));
            assertThat(actual.get(0), instanceOf(NoopElasticJobListener.class));
            assertThat(actual.get(1), instanceOf(LogElasticJobListener.class));
        });
    }
    
    @Test
    void assertListenerBeanIsPreferredToSpiListenerOfTheSameType() {
        run(createContextRunner("listener-bean-preferred", JobBeansConfiguration.class, SpiTypeListenerConfiguration.class).withPropertyValues(createJobProperties("preferredJob", "NOOP,LOG")),
                context -> {
                    List<ElasticJobListener> actual = getJobListeners(context, "preferredJobBootstrap");
                    assertThat(actual.size(), is(2));
                    assertThat(actual.get(0), sameInstance(context.getBean("noopListenerBean")));
                    assertThat(actual.get(1), instanceOf(LogElasticJobListener.class));
                });
    }
    
    @Test
    void assertListenerBeansAreNotAttachedToJobsWithoutTheirTypes() {
        run(createContextRunner("listener-bean-not-attached", ComponentListenerConfiguration.class).withPropertyValues(createJobProperties("notAttachedJob", "")),
                context -> assertThat(getJobListeners(context, "notAttachedJobBootstrap"), empty()));
    }
    
    @Test
    void assertListenerBeanIsMatchedByTypeIgnoringCase() {
        run(createContextRunner("listener-bean-ignore-case", ComponentListenerConfiguration.class).withPropertyValues(createJobProperties("ignoreCaseJob", "COMPONENTLISTENER")),
                context -> assertThat(getJobListeners(context, "ignoreCaseJobBootstrap"), contains(sameInstance(context.getBean(ComponentElasticJobListener.class)))));
    }
    
    @Test
    void assertListenerBeanIsNotMatchedByBeanName() {
        createContextRunner("listener-bean-bean-name", ComponentListenerConfiguration.class).withPropertyValues(createJobProperties("beanNameJob", "beanListener")).run(context -> {
            assertNotNull(context.getStartupFailure());
            assertInstanceOf(ServiceProviderNotFoundException.class, getRootCause(context.getStartupFailure()));
        });
    }
    
    @Test
    void assertListenerTypeWithoutBeanAndSpiFailsStartup() {
        createContextRunner("listener-bean-unknown", JobBeansConfiguration.class).withPropertyValues(createJobProperties("unknownJob", "unknownListener")).run(context -> {
            assertNotNull(context.getStartupFailure());
            assertInstanceOf(ServiceProviderNotFoundException.class, getRootCause(context.getStartupFailure()));
        });
    }
    
    @Test
    void assertAmbiguousListenerBeansFailStartup() {
        createContextRunner("listener-bean-ambiguous", JobBeansConfiguration.class, AmbiguousListenerConfiguration.class).withPropertyValues(createJobProperties("ambiguousJob", "duplicated"))
                .run(context -> {
                    assertNotNull(context.getStartupFailure());
                    Throwable actual = getRootCause(context.getStartupFailure());
                    assertThat(actual.getMessage(), containsString("`duplicated`"));
                    assertThat(actual.getMessage(), containsString("`ambiguousJob`"));
                });
    }
    
    @Test
    void assertSingletonListenerBeanIsSharedByJobs() {
        run(createContextRunner("listener-bean-singleton", JobBeansConfiguration.class, SingletonListenerConfiguration.class)
                .withPropertyValues(createJobProperties("singletonJobA", "singleton")).withPropertyValues(createJobProperties("singletonJobB", "singleton")), context -> {
                    ElasticJobListener first = getJobListeners(context, "singletonJobABootstrap").get(0);
                    assertThat(first, sameInstance(context.getBean("singletonListener")));
                    assertThat(getJobListeners(context, "singletonJobBBootstrap").get(0), sameInstance(first));
                });
    }
    
    @Test
    void assertPrototypeListenerBeanIsNewInstanceOfEachJob() {
        PrototypeListenerConfiguration.CREATED_COUNT.set(0);
        run(createContextRunner("listener-bean-prototype", JobBeansConfiguration.class, PrototypeListenerConfiguration.class)
                .withPropertyValues(createJobProperties("prototypeJobA", "prototype")).withPropertyValues(createJobProperties("prototypeJobB", "prototype")), context -> {
                    ElasticJobListener first = getJobListeners(context, "prototypeJobABootstrap").get(0);
                    ElasticJobListener second = getJobListeners(context, "prototypeJobBBootstrap").get(0);
                    assertThat(first, not(sameInstance(second)));
                    assertThat(PrototypeListenerConfiguration.CREATED_COUNT.get(), is(2));
                });
    }
    
    @Test
    void assertPrototypeDistributeOnceListenerBeanIsNewInstanceOfEachJob() {
        run(createContextRunner("listener-bean-distribute-prototype", JobBeansConfiguration.class, PrototypeDistributeOnceListenerConfiguration.class)
                .withPropertyValues(createJobProperties("distributeJobA", "distribute")).withPropertyValues(createJobProperties("distributeJobB", "distribute")), context -> {
                    ElasticJobListener first = getJobListeners(context, "distributeJobABootstrap").get(0);
                    ElasticJobListener second = getJobListeners(context, "distributeJobBBootstrap").get(0);
                    assertThat(first, not(sameInstance(second)));
                    assertThat(getGuaranteeService(first), notNullValue());
                    assertThat(getGuaranteeService(second), notNullValue());
                });
    }
    
    @Test
    void assertSingletonDistributeOnceListenerBeanOfOneJob() {
        run(createContextRunner("listener-bean-distribute-single-job", JobBeansConfiguration.class, SingletonDistributeOnceListenerConfiguration.class)
                .withPropertyValues(createJobProperties("singleDistributeJob", "distribute")), context -> {
                    ElasticJobListener actual = getJobListeners(context, "singleDistributeJobBootstrap").get(0);
                    assertThat(actual, sameInstance(context.getBean("distributeListener")));
                    assertThat(getGuaranteeService(actual), notNullValue());
                });
    }
    
    @Test
    void assertSingletonDistributeOnceListenerBeanOfTwoJobsFailsStartup() {
        createContextRunner("listener-bean-distribute-singleton", JobBeansConfiguration.class, SingletonDistributeOnceListenerConfiguration.class)
                .withPropertyValues(createJobProperties("sharedDistributeJobA", "distribute")).withPropertyValues(createJobProperties("sharedDistributeJobB", "distribute")).run(context -> {
                    assertNotNull(context.getStartupFailure());
                    Throwable actual = getRootCause(context.getStartupFailure());
                    assertThat(actual.getMessage(), containsString("`prototype`"));
                    assertThat(actual.getMessage(), containsString("sharedDistributeJob"));
                });
    }
    
    @Test
    void assertTypesInRegistryCenterAreUsedWhenJobIsNotOverwritten() {
        String namespace = "listener-bean-registry-center";
        run(createContextRunner(namespace, JobBeansConfiguration.class, TwoListenersConfiguration.class).withPropertyValues(createJobProperties("registryCenterJob", "first")),
                context -> assertThat(getJobListeners(context, "registryCenterJobBootstrap"), contains(sameInstance(context.getBean("firstListener")))));
        run(createContextRunner(namespace, JobBeansConfiguration.class, TwoListenersConfiguration.class).withPropertyValues(createJobProperties("registryCenterJob", "second")),
                context -> assertThat(getJobListeners(context, "registryCenterJobBootstrap"), contains(sameInstance(context.getBean("firstListener")))));
        run(createContextRunner(namespace, JobBeansConfiguration.class, TwoListenersConfiguration.class).withPropertyValues(createJobProperties("registryCenterJob", "second"))
                .withPropertyValues("elasticjob.jobs.registryCenterJob.overwrite=true"),
                context -> assertThat(getJobListeners(context, "registryCenterJobBootstrap"), contains(sameInstance(context.getBean("secondListener")))));
    }
    
    @Test
    void assertProxyOfPlainListenerBeanIsKeptSoThatAdvicesApplyToTheJob() {
        run(createContextRunner("listener-bean-proxy-plain", JobBeansConfiguration.class, ProxiedPlainListenerConfiguration.class)
                .withPropertyValues(createJobProperties("proxiedPlainJob", "proxiedPlain")),
                context -> {
                    CallRecorder recorder = context.getBean(CallRecorder.class);
                    assertTrue(AopUtils.isCglibProxy(getJobListeners(context, "proxiedPlainJobBootstrap").get(0)));
                    context.getBean("proxiedPlainJobBootstrap", OneOffJobBootstrap.class).execute();
                    awaitRecord(recorder, "proxiedPlain:after:proxiedPlainJob");
                    assertThat(recorder.getRecords(), contains("advice:beforeJobExecuted", "proxiedPlain:before:proxiedPlainJob", "advice:afterJobExecuted", "proxiedPlain:after:proxiedPlainJob"));
                });
    }
    
    @Test
    void assertCglibProxyOfDistributeOnceListenerBeanIsUnwrapped() {
        run(createContextRunner("listener-bean-proxy-cglib", JobBeansConfiguration.class, CglibProxiedDistributeOnceListenerConfiguration.class)
                .withPropertyValues(createJobProperties("cglibJob", "proxiedDistribute")), context -> assertUnwrapped(context, "cglibJobBootstrap"));
    }
    
    @Test
    void assertJdkProxyOfDistributeOnceListenerBeanIsUnwrapped() {
        run(createContextRunner("listener-bean-proxy-jdk", JobBeansConfiguration.class, JdkProxiedDistributeOnceListenerConfiguration.class)
                .withPropertyValues(createJobProperties("jdkJob", "proxiedDistribute")), context -> assertUnwrapped(context, "jdkJobBootstrap"));
    }
    
    @Test
    void assertListenerBeansAreNotCreatedForJobsWithoutListenerTypes() {
        UnusedListenerConfiguration.CREATED_COUNT.set(0);
        run(createContextRunner("listener-bean-not-created", JobBeansConfiguration.class, UnusedListenerConfiguration.class).withPropertyValues(createJobProperties("notCreatedJob", "")),
                context -> assertThat(UnusedListenerConfiguration.CREATED_COUNT.get(), is(0)));
    }
    
    @Test
    void assertListenerWhichTriggersAnotherJobCanInjectItsBootstrap() {
        run(createContextRunner("listener-bean-chain", ChainJobScanConfiguration.class, ChainListenerConfiguration.class), context -> {
            context.getBean("chainUpstream", OneOffJobBootstrap.class).execute();
            awaitRecord(context.getBean(CallRecorder.class), "downstream:executed");
        });
    }
    
    @Test
    void assertListenerWhichTriggersAJobWithListenersCanInjectItsBootstrapLazily() {
        run(createContextRunner("listener-bean-lazy-chain", LazyChainJobScanConfiguration.class, LazyChainListenerConfiguration.class), context -> {
            context.getBean("lazyChainUpstream", OneOffJobBootstrap.class).execute();
            awaitRecord(context.getBean(CallRecorder.class), "downstream:executed");
        });
    }
    
    @Test
    void assertListenerWhichTriggersAPropertiesJobCanInjectItsBootstrapLazily() {
        run(createContextRunner("listener-bean-properties-chain", JobBeansConfiguration.class, PropertiesChainListenerConfiguration.class)
                .withPropertyValues(createJobProperties("chainDownstreamJob", "audit")).withPropertyValues(createJobProperties("chainUpstreamJob", "chain")), context -> {
                    context.getBean("chainUpstreamJobBootstrap", OneOffJobBootstrap.class).execute();
                    awaitRecord(context.getBean(CallRecorder.class), "audit:after:chainDownstreamJob");
                });
    }
    
    @Test
    void assertScopedProxyListenerBeanIsNotAmbiguous() {
        run(createContextRunner("listener-bean-scoped-proxy", JobBeansConfiguration.class, ScopedProxyListenerConfiguration.class)
                .withPropertyValues(createJobProperties("scopedProxyJob", "scopedCglib,scopedJdk")), context -> {
                    CallRecorder recorder = context.getBean(CallRecorder.class);
                    context.getBean("scopedProxyJobBootstrap", OneOffJobBootstrap.class).execute();
                    awaitRecord(recorder, "scopedJdk:after:scopedProxyJob");
                    assertThat(recorder.getRecords(), contains("scopedCglib:before:scopedProxyJob", "scopedJdk:before:scopedProxyJob",
                            "scopedCglib:after:scopedProxyJob", "scopedJdk:after:scopedProxyJob"));
                });
    }
    
    @Test
    void assertListenerBeanExcludedFromAutowiringIsNotUsed() {
        run(createContextRunner("listener-bean-not-candidate", JobBeansConfiguration.class, NotAutowireCandidateListenerConfiguration.class)
                .withPropertyValues(createJobProperties("notCandidateJob", "candidate")),
                context -> assertThat(getJobListeners(context, "notCandidateJobBootstrap"), contains(sameInstance(context.getBean("candidateListener")))));
    }
    
    @Test
    void assertScopedProxyOfDistributeOnceListenerBeanDoesNotFailJobsWithoutItsType() {
        run(createContextRunner("listener-bean-unused-scoped-proxy", JobBeansConfiguration.class, ScopedProxyDistributeOnceListenerConfiguration.class)
                .withPropertyValues(createJobProperties("otherListenerJob", "plain")).withPropertyValues(createJobProperties("noListenerJob", "")),
                context -> assertThat(getJobListeners(context, "otherListenerJobBootstrap"), contains(sameInstance(context.getBean("plainListener")))));
    }
    
    @Test
    void assertScopedProxyOfDistributeOnceListenerBeanFailsTheJobWithItsType() {
        createContextRunner("listener-bean-scoped-distribute", JobBeansConfiguration.class, ScopedProxyDistributeOnceListenerConfiguration.class)
                .withPropertyValues(createJobProperties("scopedDistributeJob", "scopedDistribute")).run(context -> {
                    assertNotNull(context.getStartupFailure());
                    Throwable actual = getRootCause(context.getStartupFailure());
                    assertThat(actual.getMessage(), containsString("`" + RecordingDistributeOnceElasticJobListener.class.getName() + "`"));
                    assertThat(actual.getMessage(), containsString("scoped proxy"));
                });
    }
    
    private void assertUnwrapped(final ApplicationContext context, final String bootstrapBeanName) {
        assertTrue(AopUtils.isAopProxy(context.getBean("proxiedDistributeListener")));
        ElasticJobListener actual = getJobListeners(context, bootstrapBeanName).get(0);
        assertFalse(AopUtils.isAopProxy(actual));
        assertThat(actual, instanceOf(RecordingDistributeOnceElasticJobListener.class));
        assertThat(getGuaranteeService(actual), notNullValue());
    }
    
    private ApplicationContextRunner createContextRunner(final String namespace, final Class<?>... configurations) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ElasticJobAutoConfiguration.class))
                .withUserConfiguration(configurations)
                .withPropertyValues("elasticjob.reg-center.type=memory", "elasticjob.reg-center.namespace=" + namespace);
    }
    
    private String[] createJobProperties(final String jobName, final String jobListenerTypes) {
        return new String[]{
                "elasticjob.jobs." + jobName + ".elasticJobClass=" + NoopSimpleJob.class.getName(),
                "elasticjob.jobs." + jobName + ".jobBootstrapBeanName=" + jobName + "Bootstrap",
                "elasticjob.jobs." + jobName + ".shardingTotalCount=1",
                "elasticjob.jobs." + jobName + ".jobListenerTypes=" + jobListenerTypes};
    }
    
    private void run(final ApplicationContextRunner runner, final ContextConsumer<? super AssertableApplicationContext> consumer) {
        runner.run(context -> {
            if (null != context.getStartupFailure()) {
                throw context.getStartupFailure();
            }
            try {
                consumer.accept(context);
            } finally {
                context.getBeansOfType(JobBootstrap.class).values().forEach(JobBootstrap::shutdown);
            }
        });
    }
    
    @SuppressWarnings("unchecked")
    private List<ElasticJobListener> getJobListeners(final ApplicationContext context, final String bootstrapBeanName) {
        Object jobScheduler = ReflectionUtils.getFieldValue(context.getBean(bootstrapBeanName), "jobScheduler");
        return new ArrayList<>((Collection<ElasticJobListener>) ReflectionUtils.getFieldValue(jobScheduler, "jobListeners"));
    }
    
    private Object getGuaranteeService(final ElasticJobListener listener) {
        try {
            Field field = AbstractDistributeOnceElasticJobListener.class.getDeclaredField("guaranteeService");
            field.setAccessible(true);
            return field.get(listener);
        } catch (final ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
    
    private Throwable getRootCause(final Throwable throwable) {
        Throwable result = throwable;
        while (null != result.getCause()) {
            result = result.getCause();
        }
        return result;
    }
    
    private void awaitRecord(final CallRecorder recorder, final String expected) {
        Awaitility.await().atMost(30L, TimeUnit.SECONDS).until(() -> recorder.getRecords().contains(expected));
    }
    
    private static BeanNameAutoProxyCreator createProxyCreator(final boolean proxyTargetClass) {
        BeanNameAutoProxyCreator result = new BeanNameAutoProxyCreator();
        result.setBeanNames("proxied*Listener");
        result.setInterceptorNames("listenerAdvice");
        result.setProxyTargetClass(proxyTargetClass);
        return result;
    }
    
    private static MethodInterceptor createAdvice(final CallRecorder recorder) {
        return invocation -> {
            if (invocation.getMethod().getName().endsWith("JobExecuted")) {
                recorder.getRecords().add("advice:" + invocation.getMethod().getName());
            }
            return invocation.proceed();
        };
    }
    
    @Configuration(proxyBeanMethods = false)
    static class JobBeansConfiguration {
        
        @Bean
        NoopSimpleJob noopSimpleJob() {
            return new NoopSimpleJob();
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackageClasses = CallRecorder.class)
    static class ComponentListenerConfiguration extends JobBeansConfiguration {
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = "org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.annotation")
    static class AnnotationJobScanConfiguration {
    }
    
    @Configuration(proxyBeanMethods = false)
    static class UnusedListenerConfiguration {
        
        private static final AtomicInteger CREATED_COUNT = new AtomicInteger();
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        @Lazy
        ElasticJobListener lazyListener(final CallRecorder recorder) {
            CREATED_COUNT.incrementAndGet();
            return new RecordingElasticJobListener("lazy", recorder);
        }
        
        @Bean
        @Scope("prototype")
        ElasticJobListener prototypeListener(final CallRecorder recorder) {
            CREATED_COUNT.incrementAndGet();
            return new RecordingElasticJobListener("prototype", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = "org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.chain")
    static class ChainJobScanConfiguration {
    }
    
    @Configuration(proxyBeanMethods = false)
    static class ChainListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ChainListener chainListener(final CallRecorder recorder) {
            return new ChainListener(recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    @ElasticJobScan(basePackages = "org.apache.shardingsphere.elasticjob.spring.boot.listener.fixture.lazychain")
    static class LazyChainJobScanConfiguration {
    }
    
    @Configuration(proxyBeanMethods = false)
    static class LazyChainListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        LazyChainListener lazyChainListener(final CallRecorder recorder) {
            return new LazyChainListener(recorder);
        }
        
        @Bean
        ElasticJobListener auditListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("audit", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class PropertiesChainListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        PropertiesChainListener propertiesChainListener(final CallRecorder recorder) {
            return new PropertiesChainListener(recorder);
        }
        
        @Bean
        ElasticJobListener auditListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("audit", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class ScopedProxyListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        @Scope(value = "prototype", proxyMode = ScopedProxyMode.TARGET_CLASS)
        RecordingElasticJobListener scopedCglibListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("scopedCglib", recorder);
        }
        
        @Bean
        @Scope(value = "prototype", proxyMode = ScopedProxyMode.INTERFACES)
        RecordingElasticJobListener scopedJdkListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("scopedJdk", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class NotAutowireCandidateListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ElasticJobListener candidateListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("candidate", recorder);
        }
        
        @Bean(autowireCandidate = false)
        ElasticJobListener excludedListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("candidate", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class ScopedProxyDistributeOnceListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ElasticJobListener plainListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("plain", recorder);
        }
        
        @Bean
        @Scope(value = "prototype", proxyMode = ScopedProxyMode.TARGET_CLASS)
        RecordingDistributeOnceElasticJobListener scopedDistributeListener(final CallRecorder recorder) {
            return new RecordingDistributeOnceElasticJobListener("scopedDistribute", recorder);
        }
    }
    
    /**
     * Triggers a downstream job after the upstream job.
     */
    static class ChainListener extends RecordingElasticJobListener {
        
        @Autowired
        @Qualifier("chainDownstream")
        private OneOffJobBootstrap downstream;
        
        ChainListener(final CallRecorder recorder) {
            super("chain", recorder);
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
            downstream.execute();
        }
    }
    
    /**
     * Triggers a downstream job which has listeners of its own.
     */
    static class LazyChainListener extends RecordingElasticJobListener {
        
        @Autowired
        @Lazy
        @Qualifier("lazyChainDownstream")
        private OneOffJobBootstrap downstream;
        
        LazyChainListener(final CallRecorder recorder) {
            super("chain", recorder);
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
            downstream.execute();
        }
    }
    
    /**
     * Triggers a downstream job which is configured by {@code elasticjob.jobs}.
     */
    static class PropertiesChainListener extends RecordingElasticJobListener {
        
        @Autowired
        @Lazy
        @Qualifier("chainDownstreamJobBootstrap")
        private OneOffJobBootstrap downstream;
        
        PropertiesChainListener(final CallRecorder recorder) {
            super("chain", recorder);
        }
        
        @Override
        public void afterJobExecuted(final ShardingContexts shardingContexts) {
            downstream.execute();
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class SpiTypeListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ElasticJobListener noopListenerBean(final CallRecorder recorder) {
            return new RecordingElasticJobListener("NOOP", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class AmbiguousListenerConfiguration extends SpiTypeListenerConfiguration {
        
        @Bean
        ElasticJobListener firstDuplicatedListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("duplicated", recorder);
        }
        
        @Bean
        ElasticJobListener secondDuplicatedListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("DUPLICATED", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class SingletonListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ElasticJobListener singletonListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("singleton", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class PrototypeListenerConfiguration {
        
        private static final AtomicInteger CREATED_COUNT = new AtomicInteger();
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        @Scope("prototype")
        ElasticJobListener prototypeListener(final CallRecorder recorder) {
            CREATED_COUNT.incrementAndGet();
            return new RecordingElasticJobListener("prototype", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class SingletonDistributeOnceListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ElasticJobListener distributeListener(final CallRecorder recorder) {
            return new RecordingDistributeOnceElasticJobListener("distribute", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class PrototypeDistributeOnceListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        @Scope("prototype")
        ElasticJobListener distributeListener(final CallRecorder recorder) {
            return new RecordingDistributeOnceElasticJobListener("distribute", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class TwoListenersConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ElasticJobListener firstListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("first", recorder);
        }
        
        @Bean
        ElasticJobListener secondListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("second", recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class ProxiedPlainListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        RecordingElasticJobListener proxiedPlainListener(final CallRecorder recorder) {
            return new RecordingElasticJobListener("proxiedPlain", recorder);
        }
        
        @Bean
        static BeanNameAutoProxyCreator listenerProxyCreator() {
            return createProxyCreator(true);
        }
        
        @Bean
        MethodInterceptor listenerAdvice(final CallRecorder recorder) {
            return createAdvice(recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class CglibProxiedDistributeOnceListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        RecordingDistributeOnceElasticJobListener proxiedDistributeListener(final CallRecorder recorder) {
            return new RecordingDistributeOnceElasticJobListener("proxiedDistribute", recorder);
        }
        
        @Bean
        static BeanNameAutoProxyCreator listenerProxyCreator() {
            return createProxyCreator(true);
        }
        
        @Bean
        MethodInterceptor listenerAdvice(final CallRecorder recorder) {
            return createAdvice(recorder);
        }
    }
    
    @Configuration(proxyBeanMethods = false)
    static class JdkProxiedDistributeOnceListenerConfiguration {
        
        @Bean
        CallRecorder callRecorder() {
            return new CallRecorder();
        }
        
        @Bean
        ElasticJobListener proxiedDistributeListener(final CallRecorder recorder) {
            return new RecordingDistributeOnceElasticJobListener("proxiedDistribute", recorder);
        }
        
        @Bean
        static BeanNameAutoProxyCreator listenerProxyCreator() {
            return createProxyCreator(false);
        }
        
        @Bean
        MethodInterceptor listenerAdvice(final CallRecorder recorder) {
            return createAdvice(recorder);
        }
    }
}
