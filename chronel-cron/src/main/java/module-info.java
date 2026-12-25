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
 * Parses seconds-first cron expressions and calculates their next matching time.
 */
module io.github.robsonkades.chronel.cron {
    requires static org.jspecify;

    exports io.github.robsonkades.chronel.cron;
    exports io.github.robsonkades.chronel.cron.exception;
}
