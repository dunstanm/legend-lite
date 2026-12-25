// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.error;

/**
 * A REQUEST THAT DID NOT SHOW WHO IS ASKING, where its database is opened as the person who is: no ticket, one that does
 * not hold, or one the server may not use. Nothing was opened. Lite's door answers it 401, kind {@code signIn}.
 */
public final class NotSignedIn extends RuntimeException {

    public NotSignedIn(String message) {
        super(message);
    }
}
