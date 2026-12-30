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

package org.apache.shardingsphere.elasticjob.script.executor;

import com.google.common.base.Strings;
import org.apache.commons.exec.CommandLine;
import org.apache.commons.exec.DefaultExecutor;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.executor.item.type.TypedJobItemExecutor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.json.GsonFactory;
import org.apache.shardingsphere.elasticjob.script.props.ScriptJobProperties;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Script job executor.
 */
public final class ScriptJobExecutor implements TypedJobItemExecutor {
    
    @Override
    public void process(final ElasticJob elasticJob, final JobConfiguration jobConfig, final JobRuntimeService jobRuntimeService, final ShardingContext shardingContext) {
        List<String> words = splitWords(getScriptCommandLine(jobConfig.getProps()));
        words.add(GsonFactory.getGson().toJson(shardingContext));
        CommandLine commandLine = createCommandLine(words);
        try {
            new DefaultExecutor().execute(commandLine);
        } catch (final IOException ex) {
            throw new JobSystemException("Execute script failure.", ex);
        }
    }
    
    /*
     * CommandLine#addArgument of commons-exec trims the arguments, so they are not added to the command line, but returned as they are by CommandLine#toStrings, which starts the process, and by
     * CommandLine#getArguments, which the OpenVMS launcher reads.
     */
    private CommandLine createCommandLine(final List<String> words) {
        return new CommandLine(words.get(0)) {
            
            @Override
            public String[] toStrings() {
                String[] result = words.toArray(new String[0]);
                result[0] = getExecutable();
                return result;
            }
            
            @Override
            public String[] getArguments() {
                return words.subList(1, words.size()).toArray(new String[0]);
            }
        };
    }
    
    /*
     * CommandLine#parse of commons-exec is not used, because it adds quote characters to the arguments which contain blanks or quotes.
     */
    private List<String> splitWords(final String scriptCommandLine) {
        List<String> result = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        boolean inWord = false;
        char quote = 0;
        for (char each : scriptCommandLine.toCharArray()) {
            if (0 != quote) {
                if (quote == each) {
                    quote = 0;
                } else {
                    word.append(each);
                }
            } else if ('\'' == each || '"' == each) {
                quote = each;
                inWord = true;
            } else if (' ' == each || '\t' == each || '\n' == each || '\r' == each) {
                if (inWord) {
                    result.add(word.toString());
                    word.setLength(0);
                    inWord = false;
                }
            } else {
                word.append(each);
                inWord = true;
            }
        }
        if (0 != quote) {
            throw new JobConfigurationException("Unbalanced quotes in script command line `%s`.", scriptCommandLine);
        }
        if (inWord) {
            result.add(word.toString());
        }
        if (result.isEmpty() || result.get(0).trim().isEmpty()) {
            throw new JobConfigurationException("Cannot find script command line, job is not executed.");
        }
        return result;
    }
    
    private String getScriptCommandLine(final Properties props) {
        String result = props.getProperty(ScriptJobProperties.SCRIPT_KEY);
        if (Strings.isNullOrEmpty(result)) {
            throw new JobConfigurationException("Cannot find script command line, job is not executed.");
        }
        return result;
    }
    
    @Override
    public String getType() {
        return "SCRIPT";
    }
}
