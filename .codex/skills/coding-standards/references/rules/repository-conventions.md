<!--
  Licensed to the Apache Software Foundation (ASF) under one or more
  contributor license agreements.  See the NOTICE file distributed with
  this work for additional information regarding copyright ownership.
  The ASF licenses this file to You under the Apache License, Version 2.0
  (the "License"); you may not use this file except in compliance with
  the License.  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
-->

# Repository Conventions

These are the rules of the [community code of conduct](https://shardingsphere.apache.org/community/en/involved/conduct/code/) which match this repository.
Apply them to Java code added or changed by the current task, and do not rewrite existing code which differs.
`src/resources/checkstyle.xml` and `src/resources/spotless/java.xml` take precedence over this file.
Rules of the code of conduct which this file does not list, such as those for SQL parsing, grammar files and `@HighFrequencyInvocation`, do not apply here.

## Java Code

- Keep code at the Java 8 language and library level.
- Keep lines within 200 characters and do not wrap a line which fits.
- Declare method, constructor and `catch` parameters `final`. Do not declare local variables, loop variables, resources or lambda parameters `final`.
- Declare a production class `final` unless it is designed for inheritance.
- Place the constant or literal on the left of `==`, `!=` and `equals`, as in `null == value`. Place the variable on the left of `<`, `<=`, `>` and `>=`.
- Use `this` only where `RequireThis` of Checkstyle requires it.
- Place the private methods of a method right after it, in the order in which it calls them.
- Do not return or accept `null` unless an API, SPI or framework contract uses it to represent absence. Do not use `Optional` as a parameter type.
- Use Lombok for constructors, accessors and loggers only when the generated signature, visibility and behavior equal the manual code.
- Write comments and logs in English.
- Give public classes and public methods JAVADOC, except methods which override a documented one.

## Unit Tests

- Name a test class `<ProductionClassName>Test` and do not declare it `final`. Keep an existing scenario-specific test class such as `JobSchedulerReplacementTest` where it is.
- Name a test method `assert<MethodName>` or `assert<MethodName>With<Scenario>`.
- Use JUnit 5, Hamcrest `assertThat(actual, is(expected))` and Mockito with `MockitoExtension`.
- Use `assertTrue` or `assertFalse` for an expected boolean literal or constant, `assertNull` or `assertNotNull` for null checks, and `isA` or `sameInstance` for type and identity checks.
- Invoke private members through public APIs only. Access fields with `org.apache.shardingsphere.elasticjob.test.util.ReflectionUtils` of `elasticjob-test-util` or `Plugins.getMemberAccessor()`.
- Restore static state, system properties and security or locale settings which a test changes.
- Give a parameterized test at least three argument sets with distinguishable display names, and only combine cases with the same method under test and the same form of assertion.
