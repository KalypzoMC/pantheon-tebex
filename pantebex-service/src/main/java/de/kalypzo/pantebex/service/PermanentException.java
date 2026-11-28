package de.kalypzo.pantebex.service;

/** The entry can never be processed (unparsable body, missing required fields). */
final class PermanentException extends Exception {
    PermanentException(String message) {
        super(message);
    }
}
