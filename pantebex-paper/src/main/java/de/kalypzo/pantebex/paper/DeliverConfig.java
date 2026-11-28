package de.kalypzo.pantebex.paper;

import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeId;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/** Parsed and validated {@code deliver.yml}. Every validation error carries the YAML line. */
public record DeliverConfig(List<Action> defaultActions, Map<Long, ProductEntry> products) {

    public record ProductEntry(long productId, boolean skipDefaultAction, List<Action> actions) {}

    public sealed interface Action {
        record Chat(String message) implements Action {}

        record Title(String title, String subtitle, int in, int stay, int out) implements Action {}

        record Delay(int ticks) implements Action {}

        record Command(String command, Executor executor) implements Action {}
    }

    public enum Executor { SELF, CONSOLE }

    public static DeliverConfig parse(Reader yaml) throws InvalidConfigException {
        Node root;
        try {
            root = new Yaml().compose(yaml);
        } catch (MarkedYAMLException e) {
            var mark = e.getProblemMark() != null ? e.getProblemMark() : e.getContextMark();
            throw new InvalidConfigException(mark == null ? 1 : mark.getLine() + 1,
                    e.getProblem() == null ? "invalid YAML" : e.getProblem());
        } catch (YAMLException e) { // e.g. ReaderException for control characters, no mark
            throw new InvalidConfigException(1, String.valueOf(e.getMessage()));
        }
        if (root == null) {
            return new DeliverConfig(List.of(), Map.of());
        }
        var top = fields(root, Set.of("default-actions", "products"));
        var defaults = actions(top.get("default-actions"));
        var products = new LinkedHashMap<Long, ProductEntry>();
        for (var node : items(top.get("products"))) {
            var f = fields(node, Set.of("product_id", "skip-default-action", "actions"));
            long id = number(f, "product_id", node, Long.MIN_VALUE);
            var skipNode = f.get("skip-default-action");
            boolean skip = skipNode != null && bool(skipNode);
            if (products.put(id, new ProductEntry(id, skip, actions(f.get("actions")))) != null) {
                throw error(node, "duplicate product_id " + id);
            }
        }
        return new DeliverConfig(List.copyOf(defaults), Map.copyOf(products));
    }

    private static List<Action> actions(Node seq) throws InvalidConfigException {
        var out = new ArrayList<Action>();
        for (var node : items(seq)) {
            var type = fields(node, null).get("type");
            if (type == null) {
                throw error(node, "missing field 'type'");
            }
            var name = text(type);
            out.add(switch (name) {
                case "chat" -> {
                    var f = fields(node, Set.of("type", "message"));
                    yield new Action.Chat(required(f, "message", node));
                }
                case "title" -> {
                    var f = fields(node, Set.of("type", "title", "subtitle", "in", "stay", "out"));
                    yield new Action.Title(required(f, "title", node),
                            f.containsKey("subtitle") ? text(f.get("subtitle")) : "",
                            integer(f, "in", node, 0), integer(f, "stay", node, 0),
                            integer(f, "out", node, 0));
                }
                case "delay" -> new Action.Delay(integer(fields(node, Set.of("type", "duration")), "duration", node, 0));
                case "command" -> {
                    var f = fields(node, Set.of("type", "command", "executor"));
                    var ex = required(f, "executor", node).toUpperCase(Locale.ROOT);
                    if (!ex.equals("SELF") && !ex.equals("CONSOLE")) {
                        throw error(f.get("executor"), "executor must be 'self' or 'console'");
                    }
                    yield new Action.Command(required(f, "command", node), Executor.valueOf(ex));
                }
                default -> throw error(type, "unknown action type '" + name + "'");
            });
        }
        return out;
    }

    /** Elements of an optional sequence; absent means empty. */
    private static List<Node> items(Node n) throws InvalidConfigException {
        if (n == null) {
            return List.of();
        }
        if (!(n instanceof SequenceNode s)) {
            throw error(n, "expected a list");
        }
        return s.getValue();
    }

    /** Key/value map of a mapping node; with {@code allowed} set, other keys are errors. */
    private static Map<String, Node> fields(Node n, Set<String> allowed) throws InvalidConfigException {
        if (!(n instanceof MappingNode m)) {
            throw error(n, "expected a mapping");
        }
        var out = new LinkedHashMap<String, Node>();
        for (var t : m.getValue()) {
            var key = text(t.getKeyNode());
            if (allowed != null && !allowed.contains(key)) {
                throw error(t.getKeyNode(), "unknown key '" + key + "'");
            }
            out.put(key, t.getValueNode());
        }
        return out;
    }

    private static String text(Node n) throws InvalidConfigException {
        if (n.getNodeId() != NodeId.scalar) {
            throw error(n, "expected a text value");
        }
        return ((ScalarNode) n).getValue();
    }

    private static String required(Map<String, Node> f, String key, Node parent) throws InvalidConfigException {
        var v = f.get(key);
        if (v == null) {
            throw error(parent, "missing field '" + key + "'");
        }
        return text(v);
    }

    private static boolean bool(Node n) throws InvalidConfigException {
        var s = text(n);
        if (!s.equalsIgnoreCase("true") && !s.equalsIgnoreCase("false")) {
            throw error(n, "expected true or false");
        }
        return Boolean.parseBoolean(s);
    }

    /** Required integer; values below {@code min} are errors. */
    private static long number(Map<String, Node> f, String key, Node parent, long min) throws InvalidConfigException {
        var v = f.get(key);
        if (v == null) {
            throw error(parent, "missing field '" + key + "'");
        }
        try {
            long l = Long.parseLong(text(v));
            if (l < min) {
                throw error(v, "'" + key + "' must not be negative");
            }
            return l;
        } catch (NumberFormatException e) {
            throw error(v, "'" + key + "' must be a whole number");
        }
    }

    /** Required non-negative value that fits an int. */
    private static int integer(Map<String, Node> f, String key, Node parent, long min) throws InvalidConfigException {
        long l = number(f, key, parent, min);
        if (l > Integer.MAX_VALUE) {
            throw error(f.get(key), "'" + key + "' is too large");
        }
        return (int) l;
    }

    private static InvalidConfigException error(Node n, String problem) {
        return new InvalidConfigException(n.getStartMark().getLine() + 1, problem);
    }
}
