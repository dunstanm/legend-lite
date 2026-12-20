// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol.spec;

import java.util.Objects;

/**
 * A data product's access point read as a relation, {@code #P{product.accessPoint}#}
 * (docs/designs/2026-12-18-querying-data-products.md, item 1). The wire shape is legend-studio's
 * ({@code V1_DataProductAccessor}, read at {@code d0dd7ee}): a {@code classInstance} of type {@code P} whose value
 * holds {@code path}, the product's full name then the access point's id, and {@code parameters}, which lite reads
 * only empty (an access point read with parameters is refused by name). The pinned legend-engine 4.145.0 reads no
 * such accessor (register: data-product-shape).
 *
 * <p>The compiler types it as the access point's function, typed when a query first reads it, the rest of the query
 * composed on its relation ({@code compiler.spec.AccessPointReads}).
 *
 * @param product     the product's name as written; its full name once the name resolver has run
 * @param accessPoint the access point's id, in any of the product's groups
 * @param pos         the whole literal's span
 */
public record DataProductAccessor(String product, String accessPoint,
        @com.legend.base.Nullable com.legend.protocol.SourceInfo pos) implements ValueSpecification {

    public DataProductAccessor {
        Objects.requireNonNull(product, "product");
        Objects.requireNonNull(accessPoint, "accessPoint");
    }

    /** This read with the product's name {@code fullName} (the name resolver's rewrite). */
    public DataProductAccessor withProduct(String fullName) {
        return fullName.equals(product) ? this : new DataProductAccessor(fullName, accessPoint, pos);
    }

    /** Position is excluded from equality, as on every value specification ({@code ValueSpecEqualityTest}). */
    @Override
    public boolean equals(Object o) {
        return o instanceof DataProductAccessor other && product.equals(other.product())
                && accessPoint.equals(other.accessPoint());
    }

    @Override
    public int hashCode() {
        return Objects.hash(product, accessPoint);
    }
}
