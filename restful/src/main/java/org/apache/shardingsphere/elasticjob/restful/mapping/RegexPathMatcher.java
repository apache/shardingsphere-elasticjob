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

package org.apache.shardingsphere.elasticjob.restful.mapping;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Implemented {@link PathMatcher} by regular expression.
 */
public final class RegexPathMatcher implements PathMatcher {
    
    private static final Pattern PATH_PATTERN = Pattern.compile("^/(([^/{}]+|\\{[^/{}]+})(/([^/{}]+|\\{[^/{}]+}))*/?)?$");
    
    private static final Pattern TEMPLATE_PATTERN = Pattern.compile("\\{(?<template>[^/{}]+)}");
    
    // The group is not named after the variable, as Java only accepts letters and digits in a group name.
    private static final String TEMPLATE_REGEX = "([^/]+)";
    
    private final Map<String, Pattern> patternCache = new ConcurrentHashMap<>();
    
    @Override
    public Map<String, String> captureVariables(final String pathPattern, final String path) {
        Pattern compiled = getCompiledPattern(pathPattern);
        String pathWithoutQuery = trimUriQuery(path);
        Matcher matcher = compiled.matcher(pathWithoutQuery);
        if (!matcher.matches() || 0 == matcher.groupCount()) {
            return Collections.emptyMap();
        }
        Map<String, String> variables = new LinkedHashMap<>();
        List<String> templateNames = extractTemplateNames(pathPattern);
        for (int i = 0; i < templateNames.size(); i++) {
            variables.put(templateNames.get(i), matcher.group(i + 1));
        }
        return Collections.unmodifiableMap(variables);
    }
    
    @Override
    public boolean matches(final String pathPattern, final String path) {
        return getCompiledPattern(pathPattern).matcher(trimUriQuery(path)).matches();
    }
    
    @Override
    public boolean isValidPathPattern(final String pathPattern) {
        if (!PATH_PATTERN.matcher(pathPattern).matches()) {
            return false;
        }
        List<String> templateNames = extractTemplateNames(pathPattern);
        return templateNames.size() == new HashSet<>(templateNames).size();
    }
    
    private Pattern getCompiledPattern(final String pathPattern) {
        String regexPattern = convertToRegexPattern(pathPattern);
        patternCache.computeIfAbsent(regexPattern, Pattern::compile);
        return patternCache.get(regexPattern);
    }
    
    // Everything but the variables is literal text.
    private String convertToRegexPattern(final String pathPattern) {
        StringBuilder result = new StringBuilder();
        Matcher matcher = TEMPLATE_PATTERN.matcher(pathPattern);
        int literalStart = 0;
        while (matcher.find()) {
            result.append(Pattern.quote(pathPattern.substring(literalStart, matcher.start()))).append(TEMPLATE_REGEX);
            literalStart = matcher.end();
        }
        return result.append(Pattern.quote(pathPattern.substring(literalStart))).toString();
    }
    
    private List<String> extractTemplateNames(final String pathPattern) {
        List<String> result = new ArrayList<>();
        Matcher matcher = TEMPLATE_PATTERN.matcher(pathPattern);
        while (matcher.find()) {
            result.add(matcher.group("template"));
        }
        return result;
    }
    
    private String trimUriQuery(final String uri) {
        int index = uri.indexOf('?');
        if (-1 != index) {
            return uri.substring(0, index);
        }
        return uri;
    }
}
