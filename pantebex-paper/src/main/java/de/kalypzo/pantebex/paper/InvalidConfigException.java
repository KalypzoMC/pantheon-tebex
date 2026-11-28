package de.kalypzo.pantebex.paper;

/** A config file is invalid; the message starts with {@code line <n>:}. */
public class InvalidConfigException extends Exception {
    public InvalidConfigException(int line, String problem) {
        super("line " + line + ": " + problem);
    }
}
