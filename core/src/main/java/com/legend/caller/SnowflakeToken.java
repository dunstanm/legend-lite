// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.caller;

import com.legend.base.Nullable;

/** A TOKEN A PERSON IS SIGNED IN TO SNOWFLAKE WITH, and its kind as Snowflake names it: a request's, and gone with it. Its
 *  text names neither; whether it is good is Snowflake's to say. */
public record SnowflakeToken(Kind kind, String token) {

    public enum Kind {
        /** One of the company's own sign-in service. */
        OAUTH,
        /** One a person makes on Snowflake's site. */
        PROGRAMMATIC_ACCESS_TOKEN
    }

    /** {@code said} without the token, wherever it says it. */
    public @Nullable String hiddenIn(@Nullable String said) {
        return said == null ? null : said.replace(token, "(the token)");
    }

    @Override
    public String toString() {
        return "SnowflakeToken";
    }
}
