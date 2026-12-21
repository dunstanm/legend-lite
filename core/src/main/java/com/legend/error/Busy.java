// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.error;

/**
 * A REQUEST THAT FOUND ITS KEPT DATABASE IN ANOTHER REQUEST'S USE, and waited for it as long as the server allows
 * (the serving path's D13; docs/records/serving-path-2026-12-11/PLAN.md, step 6): nothing ran for it, and the client
 * may ask again. Lite's door answers it 503, kind {@code busy}, with a {@code Retry-After} of its own, a second
 * ({@code LiteV1Api}; SPIKE, 2026-12-20, docs/designs/2026-12-20-commons-pool.md, departure (i), awaiting the owner's
 * ruling: the wait the request was given until then, a second by default, now 30), from the layer that bounds a wait
 * (the serving path's phase 3, keeping); before it no caller of {@code exec.Wait} passes a bound, so none is thrown.
 */
public final class Busy extends RuntimeException {

    public Busy(String message) {
        super(message);
    }
}
