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

package org.apache.shardingsphere.elasticjob.kernel.infra.yaml;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.shardingsphere.elasticjob.kernel.infra.yaml.representer.ElasticJobYamlRepresenter;
import org.apache.shardingsphere.elasticjob.kernel.tracing.yaml.YamlTracingConfiguration;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.TypeDescription;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * YAML engine.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class YamlEngine {
    
    // ElasticJob 3.0.4 and earlier stored YamlTracingConfiguration under the pre-3.0.5 package name.
    private static final Tag LEGACY_TRACING_CONFIGURATION_TAG = new Tag(Tag.PREFIX + "org.apache.shardingsphere.elasticjob.tracing.yaml.YamlTracingConfiguration");
    
    /**
     * Marshal YAML.
     *
     * @param value object to be marshaled
     * @return YAML content
     */
    public static String marshal(final Object value) {
        return new Yaml(new ElasticJobYamlRepresenter(new DumperOptions())).dumpAsMap(value);
    }
    
    /**
     * Unmarshal YAML.
     *
     * <p>Accepts the pre-3.0.5 {@code org.apache.shardingsphere.elasticjob.tracing.yaml.YamlTracingConfiguration}
     * global tag as an alias for {@link YamlTracingConfiguration}, while {@link #marshal(Object)} writes the current class name.</p>
     *
     * @param yamlContent YAML content
     * @param classType class type
     * @param <T> type of class
     * @return object from YAML
     */
    public static <T> T unmarshal(final String yamlContent, final Class<T> classType) {
        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setTagInspector(tagInspector -> tagInspector.getClassName().startsWith("org.apache.shardingsphere.elasticjob"));
        Yaml yaml = new Yaml(loaderOptions);
        yaml.addTypeDescription(new TypeDescription(YamlTracingConfiguration.class, LEGACY_TRACING_CONFIGURATION_TAG));
        return yaml.loadAs(yamlContent, classType);
    }
}
