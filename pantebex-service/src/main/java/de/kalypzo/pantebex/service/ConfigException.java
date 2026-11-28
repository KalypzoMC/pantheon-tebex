package de.kalypzo.pantebex.service;

/** Invalid or missing configuration. The message names the variable, never its value. */
public final class ConfigException extends Exception {
    public ConfigException(String message) {
        super(message);
    }

    public ConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
