// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.ValueSpecification;

/** A function's body held as the nodes it was built as, and read as the Pure they are written as. */
public interface FromNodes {

    /** The node {@code pure} was written from, where the body is written and {@code pure} is a node of it; else
     *  null. */
    @Nullable SetNode origin(ValueSpecification pure);
}
