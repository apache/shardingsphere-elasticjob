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
import org.apache.commons.exec.OS;
import org.apache.commons.exec.PumpStreamHandler;
import org.apache.commons.exec.StreamPumper;
import org.apache.shardingsphere.elasticjob.api.ElasticJob;
import org.apache.shardingsphere.elasticjob.api.JobConfiguration;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.ShardingContext;
import org.apache.shardingsphere.elasticjob.spi.executor.item.param.JobRuntimeService;
import org.apache.shardingsphere.elasticjob.spi.executor.item.type.TypedJobItemExecutor;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobConfigurationException;
import org.apache.shardingsphere.elasticjob.kernel.infra.exception.JobSystemException;
import org.apache.shardingsphere.elasticjob.kernel.infra.json.GsonFactory;
import org.apache.shardingsphere.elasticjob.script.props.ScriptJobProperties;

import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Script job executor.
 */
public final class ScriptJobExecutor implements TypedJobItemExecutor {
    
    @Override
    public void process(final ElasticJob elasticJob, final JobConfiguration jobConfig, final JobRuntimeService jobRuntimeService, final ShardingContext shardingContext) {
        List<String> words = splitWords(getScriptCommandLine(jobConfig.getProps()));
        words.add(getContextArgument(words.get(0), toContextArgument(shardingContext), OS.isFamilyWindows()));
        CommandLine commandLine = createCommandLine(words);
        try {
            new OutputKeptOpenExecutor().execute(commandLine);
        } catch (final IOException ex) {
            throw new JobSystemException("Execute script failure.", ex);
        }
    }
    
    @SuppressWarnings("removal")
    static String getContextArgument(final String executable, final String json, final boolean windows) {
        // Batch files use cmd.exe quoting rules.
        if (!windows || isBatchCommand(executable)) {
            return json;
        }
        return quoteWindowsArgument(json, System.getProperty("jdk.lang.Process.allowAmbiguousCommands"), Objects.nonNull(System.getSecurityManager()));
    }
    
    static String quoteWindowsArgument(final String json, final String allowAmbiguousCommands, final boolean securityManagerPresent) {
        // In strict mode the JDK escapes quotes itself. This is the default when a security manager is installed.
        boolean strict = null == allowAmbiguousCommands ? securityManagerPresent : "false".equalsIgnoreCase(allowAmbiguousCommands);
        if (strict) {
            return json;
        }
        // The default Windows launcher quotes arguments with blanks but leaves embedded quotes unchanged.
        // The C runtime decodes 2n + 1 backslashes before a quote as n backslashes and a literal quote.
        StringBuilder result = new StringBuilder(json.length());
        int backslashes = 0;
        for (int i = 0; i < json.length(); i++) {
            char each = json.charAt(i);
            if ('"' == each) {
                result.append(json, i - backslashes, i).append('\\');
            }
            result.append(each);
            backslashes = '\\' == each ? backslashes + 1 : 0;
        }
        return result.toString();
    }
    
    private static boolean isBatchCommand(final String executable) {
        String name = new File(executable.replace('\\', '/')).getName().toLowerCase(Locale.ROOT);
        return "cmd".equals(name) || "cmd.exe".equals(name) || name.endsWith(".bat") || name.endsWith(".cmd");
    }
    
    /*
     * On Unix a process argument is encoded with the default charset of the JVM, or with its native encoding since JDK 18, which replaces the characters it does not have with "?", for example all but
     * ASCII ones under the POSIX locale. Windows takes the argument as Unicode. The context is escaped only where one of them lacks a character, as the escapes make the argument longer.
     */
    private String toContextArgument(final ShardingContext shardingContext) {
        String json = GsonFactory.getGson().toJson(shardingContext);
        return OS.isFamilyWindows() || isEncodable(json) ? json : escapeNonAscii(json);
    }
    
    private boolean isEncodable(final String value) {
        String nativeEncoding = System.getProperty("sun.jnu.encoding");
        return Charset.defaultCharset().newEncoder().canEncode(value)
                && (null == nativeEncoding || !Charset.isSupported(nativeEncoding) || Charset.forName(nativeEncoding).newEncoder().canEncode(value));
    }
    
    // Gson only writes non-ASCII characters within strings, where JSON allows to escape each UTF-16 code unit.
    private String escapeNonAscii(final String json) {
        StringBuilder result = new StringBuilder(json.length());
        for (char each : json.toCharArray()) {
            if (each < 0x80) {
                result.append(each);
            } else {
                result.append(String.format("\\u%04x", (int) each));
            }
        }
        return result.toString();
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
    
    /*
     * A process which the script left running keeps the output of the script open, so the end of the output must not be waited for without limit. The output is copied by daemon threads, which may go
     * on after the job has returned, so closing it is left to them. The Java runtime may close it by itself once the script has exited, and the process then fails to write to it.
     */
    private static final class OutputKeptOpenExecutor extends DefaultExecutor {
        
        private OutputKeptOpenExecutor() {
            setStreamHandler(new OutputCopyStreamHandler());
        }
        
        @Override
        protected Process launch(final CommandLine command, final Map env, final File dir) throws IOException {
            return new OutputKeptOpenProcess(super.launch(command, env, dir));
        }
    }
    
    private static final class OutputCopyStreamHandler extends PumpStreamHandler {
        
        private static final long OUTPUT_WAIT_MILLISECONDS = 1000L;
        
        private OutputCopyStreamHandler() {
            super(System.out, System.err);
        }
        
        @Override
        protected Thread createPump(final InputStream inputStream, final OutputStream outputStream, final boolean closeWhenExhausted) {
            StreamPumper pumper = new StreamPumper(inputStream, outputStream, closeWhenExhausted);
            Thread result = new Thread(() -> {
                pumper.run();
                ((ProcessOutput) inputStream).closeSource();
            }, "Exec Stream Pumper");
            result.setDaemon(true);
            return result;
        }
        
        @Override
        protected void stopThread(final Thread thread, final long timeout) {
            if (null == thread) {
                return;
            }
            try {
                thread.join(OUTPUT_WAIT_MILLISECONDS);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    private static final class OutputKeptOpenProcess extends Process {
        
        private final Process process;
        
        private final InputStream output;
        
        private final InputStream error;
        
        private OutputKeptOpenProcess(final Process process) {
            this.process = process;
            output = new ProcessOutput(process.getInputStream());
            error = new ProcessOutput(process.getErrorStream());
        }
        
        @Override
        public OutputStream getOutputStream() {
            return process.getOutputStream();
        }
        
        @Override
        public InputStream getInputStream() {
            return output;
        }
        
        @Override
        public InputStream getErrorStream() {
            return error;
        }
        
        @Override
        public int waitFor() throws InterruptedException {
            return process.waitFor();
        }
        
        @Override
        public int exitValue() {
            return process.exitValue();
        }
        
        @Override
        public void destroy() {
            process.destroy();
        }
    }
    
    /*
     * Output of the script process. DefaultExecutor closes it as soon as the process has exited, which is left to the thread which copies it.
     */
    private static final class ProcessOutput extends FilterInputStream {
        
        private ProcessOutput(final InputStream source) {
            super(source);
        }
        
        private void closeSource() {
            try {
                in.close();
            } catch (final IOException ignored) {
            }
        }
        
        @Override
        public void close() {
        }
    }
}
