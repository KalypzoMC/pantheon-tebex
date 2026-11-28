package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;

import de.kalypzo.pantheon.core.backend.agora.ProtoMapper;
import de.kalypzo.pantheon.core.data.codec.FieldSpecs;
import de.kalypzo.pantheon.data.DataNamespace;
import org.junit.jupiter.api.Test;

class SpecsContractTest {

    @Test
    void specsMatchPantheon() {
        DataNamespace ns = DataNamespace.of("pantebex");
        assertThat(ProtoMapper.toProto(FieldSpecs.of(ns.ofSet("pending_orders", String.class))))
                .isEqualTo(Specs.PENDING_ORDERS);
        assertThat(ProtoMapper.toProto(FieldSpecs.of(ns.ofLong("status", 0)))).isEqualTo(Specs.STATUS);
    }
}
