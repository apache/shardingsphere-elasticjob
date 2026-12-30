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

package org.apache.shardingsphere.elasticjob.reg.nacos;

import com.google.common.base.Strings;
import org.apache.shardingsphere.elasticjob.reg.base.CoordinatorRegistryCenter;
import org.apache.shardingsphere.elasticjob.reg.spi.RegistryCenterCreator;

/**
 * Nacos registry center creator.
 */
public final class NacosRegistryCenterCreator implements RegistryCenterCreator {
    
    @Override
    public boolean supports(final String connectString) {
        return connectString.startsWith("nacos://");
    }
    
    @Override
    public CoordinatorRegistryCenter create(final String connectString, final String namespace, final String digest) {
        NacosConfiguration nacosConfig = new NacosConfiguration(connectString, namespace);
        if (!Strings.isNullOrEmpty(digest)) {
            // The user name ends at the first colon, the password may contain colons. A digest without a password is ignored.
            String[] parts = digest.split(":", 2);
            if (parts.length == 2 && !parts[1].isEmpty()) {
                nacosConfig.setUsername(parts[0]);
                nacosConfig.setPassword(parts[1]);
            }
        }
        return new NacosRegistryCenter(nacosConfig);
    }
}
