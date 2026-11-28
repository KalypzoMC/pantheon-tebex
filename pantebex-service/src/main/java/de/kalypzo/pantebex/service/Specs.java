package de.kalypzo.pantebex.service;

import de.kalypzo.agora.proto.v1.FieldSpec;
import de.kalypzo.agora.proto.v1.ScalarType;
import de.kalypzo.agora.proto.v1.Value;
import de.kalypzo.agora.proto.v1.ValueList;

/** Field contract with the Paper plugin (spec section 2); names are part of the contract. */
final class Specs {

    static final String ORDERS = "pantebex:orders";

    static final FieldSpec PENDING_ORDERS = FieldSpec.newBuilder().setNamespace("pantebex").setName("pending_orders")
            .setType(ScalarType.SET)
            .setDefaultValue(Value.newBuilder().setListValue(ValueList.getDefaultInstance())).build();

    static final FieldSpec STATUS = FieldSpec.newBuilder().setNamespace("pantebex").setName("status")
            .setType(ScalarType.LONG).setDefaultValue(Value.newBuilder().setLongValue(0)).build();

    private Specs() {
    }
}
