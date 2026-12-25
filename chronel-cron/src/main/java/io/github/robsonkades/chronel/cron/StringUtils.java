/*
 * Copyright 2002-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from Spring Framework's org.springframework.util.StringUtils.
 * These splitters preserve the cron parser's handling of spaces and empty list entries.
 */
package io.github.robsonkades.chronel.cron;

import java.util.ArrayList;
import java.util.StringTokenizer;

final class StringUtils {
    private StringUtils() {
    }

    static String[] splitFields(final String expression) {
        final var tokenizer = new StringTokenizer(expression, " ");
        final var tokens = new ArrayList<String>();
        while (tokenizer.hasMoreTokens()) {
            final var token = tokenizer.nextToken().trim();
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens.toArray(new String[0]);
    }

    static String[] splitList(final String value) {
        return value.split(",", -1);
    }
}
