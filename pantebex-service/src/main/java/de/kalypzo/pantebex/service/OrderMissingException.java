package de.kalypzo.pantebex.service;

/** The order a refund or dispute refers to does not exist in Agora (yet). */
final class OrderMissingException extends Exception {
    OrderMissingException(String message) {
        super(message);
    }
}
