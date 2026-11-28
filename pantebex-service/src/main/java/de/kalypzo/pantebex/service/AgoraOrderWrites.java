package de.kalypzo.pantebex.service;

import de.kalypzo.agora.proto.v1.ApplyRequest;
import de.kalypzo.agora.proto.v1.CreateRequest;
import de.kalypzo.agora.proto.v1.DocRef;
import de.kalypzo.agora.proto.v1.FieldOp;
import de.kalypzo.agora.proto.v1.FieldSpec;
import de.kalypzo.agora.proto.v1.LoadRequest;
import de.kalypzo.agora.proto.v1.StoreDoc;
import de.kalypzo.agora.proto.v1.Value;
import de.kalypzo.agora.proto.v1.ValueList;
import de.kalypzo.pantheon.agora.AgoraConnection;
import io.grpc.StatusRuntimeException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** {@link OrderWrites} over plain unary calls of {@link AgoraConnection#stub()}; the stream is never started. */
final class AgoraOrderWrites implements OrderWrites {

    private static final Logger log = LoggerFactory.getLogger(AgoraOrderWrites.class);

    private final AgoraConnection connection;

    AgoraOrderWrites(AgoraConnection connection) {
        this.connection = connection;
    }

    @Override
    public boolean createOrder(String tx, String raw, long status, Instant receivedAt, List<UUID> recipients,
            String idemKey) {
        log.trace("Create store={} tx={} fields=[raw, status, received_at, recipients]", Specs.ORDERS, tx);
        ValueList.Builder ids = ValueList.newBuilder();
        recipients.forEach(r -> ids.addValues(str(r.toString())));
        CreateRequest request = CreateRequest.newBuilder().setIdempotencyKey(idemKey).setDoc(orderDoc(tx))
                .putData("raw", str(raw)).putData("status", lng(status))
                .putData("received_at", lng(receivedAt.toEpochMilli()))
                .putData("recipients", Value.newBuilder().setListValue(ids).build()).build();
        return await(() -> connection.stub().create(request)).getCreated();
    }

    @Override
    public Optional<List<UUID>> recipients(String tx) {
        log.trace("Load store={} tx={} fields=[recipients]", Specs.ORDERS, tx);
        LoadRequest request = LoadRequest.newBuilder().setDoc(DocRef.newBuilder().setStoreDoc(orderDoc(tx))).build();
        return await(() -> connection.stub().load(request)).getRowsList().stream().findFirst()
                .map(row -> row.getDataMap().get("recipients").getListValue().getValuesList().stream()
                        .map(v -> UUID.fromString(v.getStringValue())).toList());
    }

    @Override
    public void setStatus(String tx, long status, String idemKey) {
        apply("status", DocRef.newBuilder().setStoreDoc(orderDoc(tx)).build(), tx,
                FieldOp.newBuilder().setField(Specs.STATUS).setSet(lng(status)).build(), idemKey);
    }

    @Override
    public void addPending(UUID player, String tx, String idemKey) {
        apply("pending_add", DocRef.newBuilder().setPlayer(player.toString()).build(), tx,
                FieldOp.newBuilder().setField(Specs.PENDING_ORDERS).setAdd(str(tx)).build(), idemKey);
    }

    @Override
    public void removePending(UUID player, String tx, String idemKey) {
        apply("pending_remove", DocRef.newBuilder().setPlayer(player.toString()).build(), tx,
                FieldOp.newBuilder().setField(Specs.PENDING_ORDERS).setRemove(str(tx)).build(), idemKey);
    }

    private void apply(String what, DocRef doc, String tx, FieldOp op, String idemKey) {
        FieldSpec field = op.getField();
        log.trace("Apply {} tx={} field={}", what, tx, field.getName());
        ApplyRequest request = ApplyRequest.newBuilder().setIdempotencyKey(idemKey).setDoc(doc).addOps(op)
                .setCreatedAtMillis(System.currentTimeMillis()).build();
        await(() -> connection.stub().apply(request));
    }

    private static StoreDoc orderDoc(String tx) {
        return StoreDoc.newBuilder().setStore(Specs.ORDERS).setId(tx).build();
    }

    private static Value str(String s) {
        return Value.newBuilder().setStringValue(s).build();
    }

    private static Value lng(long l) {
        return Value.newBuilder().setLongValue(l).build();
    }

    /** Waits for the call and rethrows the gRPC failure instead of an ExecutionException. */
    private static <T> T await(Supplier<com.google.common.util.concurrent.ListenableFuture<T>> call) {
        try {
            return call.get().get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof StatusRuntimeException s) throw s;
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
