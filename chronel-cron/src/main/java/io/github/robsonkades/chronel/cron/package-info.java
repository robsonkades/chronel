/*
 * Copyright 2026 The Chronel Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
/**
 * Calendar matching for six-field cron expressions. The first field specifies
 * seconds. Sunday is 0 or 7. Day fields also support the {@code L}, {@code W}
 * and {@code #} extensions described by {@link io.github.robsonkades.chronel.cron.CronExpression#parse(String)}.
 *
 * <p>Use a zoned seed to evaluate the expression in local calendar time.
 * {@snippet :
 * var close = CronExpression.parse("0 0 9 L * ?");
 * var seed = ZonedDateTime.parse("2028-02-01T00:00:00Z");
 * var next = close.next(seed); // 2028-02-29T09:00Z
 * }
 *
 * <p>Adapted from Spring Framework's {@code org.springframework.scheduling.support}
 * package under the Apache License 2.0. Source headers describe the adaptations.
 */
@NullMarked
package io.github.robsonkades.chronel.cron;

import org.jspecify.annotations.NullMarked;
