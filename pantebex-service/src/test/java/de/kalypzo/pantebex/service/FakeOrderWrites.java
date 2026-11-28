package de.kalypzo.pantebex.service;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory OrderWrites that counts calls and can fail the next n calls. */
final class FakeOrderWrites implements OrderWrites {
    record Order(String raw, long status, Instant receivedAt, List<UUID> recipients) {}

    record Call(String op, UUID player, String tx, Object value, String idemKey) {}

    final Map<String, Order> orders = new HashMap<>();
    final List<Call> calls = new ArrayList<>();
    int createCalls;
    private int failures;
    private Status.Code failCode;
    private Throwable failWith;
    private String failOp;

    /** The next n calls (of op, or any op if null) throw a StatusRuntimeException with this code. */
    void failNext(int n, Status.Code code, String op) {
        failures = n;
        failCode = code;
        failOp = op;
        failWith = null;
    }

    void failNext(int n, RuntimeException e) {
        failures = n;
        failWith = e;
        failOp = null;
    }

    void failNext(int n, Error e) {
        failures = n;
        failWith = e;
        failOp = null;
    }

    private void maybeFail(String op) {
        if (failures > 0 && (failOp == null || failOp.equals(op))) {
            failures--;
            if (failWith instanceof Error err) throw err;
            if (failWith instanceof RuntimeException r) throw r;
            throw new StatusRuntimeException(Status.fromCode(failCode));
        }
    }

    @Override
    public boolean createOrder(String tx, String raw, long status, Instant receivedAt, List<UUID> recipients,
            String idemKey) {
        createCalls++;
        maybeFail("create");
        calls.add(new Call("create", null, tx, status, idemKey));
        return orders.putIfAbsent(tx, new Order(raw, status, receivedAt, List.copyOf(recipients))) == null;
    }

    @Override
    public Optional<List<UUID>> recipients(String tx) {
        maybeFail("recipients");
        return Optional.ofNullable(orders.get(tx)).map(Order::recipients);
    }

    @Override
    public void setStatus(String tx, long status, String idemKey) {
        maybeFail("setStatus");
        calls.add(new Call("setStatus", null, tx, status, idemKey));
        orders.computeIfPresent(tx, (k, o) -> new Order(o.raw(), status, o.receivedAt(), o.recipients()));
    }

    @Override
    public void addPending(UUID player, String tx, String idemKey) {
        maybeFail("addPending");
        calls.add(new Call("addPending", player, tx, null, idemKey));
    }

    @Override
    public void removePending(UUID player, String tx, String idemKey) {
        maybeFail("removePending");
        calls.add(new Call("removePending", player, tx, null, idemKey));
    }

    List<Call> calls(String op) {
        return calls.stream().filter(c -> c.op().equals(op)).toList();
    }
}
