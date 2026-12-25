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
 * Adapted from Spring Framework's org.springframework.util.Assert.
 * Only the text check shared by the cron parser is retained.
 */
package io.github.robsonkades.chronel.cron;

import org.jspecify.annotations.Nullable;

import io.github.robsonkades.chronel.cron.exception.InvalidCronExpressionException;

final class Assert {
    private Assert() {
    }

    static void hasLength(final @Nullable String text, final String message) {
        if (text == null || text.isEmpty()) {
            throw new InvalidCronExpressionException(message);
        }
    }
}
