package de.kalypzo.pantebex.api;

import java.util.Map;

/** A purchased product line for one player; {@code variables} are the checkout options (identifier to option). */
public record OrderProduct(long id, String name, int quantity, Map<String, String> variables) {}
