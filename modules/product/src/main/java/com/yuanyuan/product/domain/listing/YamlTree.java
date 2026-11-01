package com.yuanyuan.product.domain.listing;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * 带行号的 YAML 节点树（只用 SnakeYAML 的 compose，不构造任意对象，不解析别名展开炸弹）。
 * 标量保留原文与隐式类型（str / int / float / bool / null），以便发现“GTIN 未加引号被当作数字”之类的问题。
 */
final class YamlTree {

    private YamlTree() {}

    sealed interface Y permits YScalar, YSeq, YMap {
        int line();
    }

    /** @param kind STR / INT / FLOAT / BOOL / NULL */
    record YScalar(String value, String kind, int line) implements Y {
        boolean isNull() {
            return "NULL".equals(kind);
        }
    }

    record YSeq(List<Y> items, int line) implements Y {}

    record YMap(Map<String, Y> entries, int line, List<String> duplicateKeys) implements Y {}

    /** 解析失败时的信息（1 基行号，已加上偏移）。 */
    record Failure(String message, Integer line) {}

    record Result(YMap root, Failure failure) {}

    /**
     * @param lineOffset 头部第一行在全文中的行号 - 1
     */
    static Result parse(String yaml, int lineOffset) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(true);
        options.setMaxAliasesForCollections(10);
        options.setCodePointLimit(512 * 1024);
        options.setNestingDepthLimit(20);
        Yaml parser = new Yaml(new SafeConstructor(options));
        Node node;
        try {
            node = parser.compose(new StringReader(yaml));
        } catch (MarkedYAMLException e) {
            Integer line = e.getProblemMark() != null ? e.getProblemMark().getLine() + 1 + lineOffset : null;
            String problem = e.getProblem() != null ? e.getProblem() : "invalid YAML";
            return new Result(null, new Failure("YAML front matter can't be parsed: " + problem, line));
        } catch (RuntimeException e) {
            return new Result(null, new Failure("YAML front matter can't be parsed.", null));
        }
        if (node == null) {
            return new Result(new YMap(Map.of(), lineOffset + 1, List.of()), null);
        }
        Y y = convert(node, lineOffset);
        if (!(y instanceof YMap map)) {
            return new Result(null, new Failure("YAML front matter must be a mapping of fields.", y.line()));
        }
        return new Result(map, null);
    }

    private static Y convert(Node node, int offset) {
        int line = node.getStartMark().getLine() + 1 + offset;
        if (node instanceof ScalarNode s) {
            return new YScalar(s.getValue(), kind(s.getTag()), line);
        }
        if (node instanceof SequenceNode seq) {
            List<Y> items = new ArrayList<>();
            for (Node n : seq.getValue()) {
                items.add(convert(n, offset));
            }
            return new YSeq(items, line);
        }
        MappingNode m = (MappingNode) node;
        Map<String, Y> entries = new LinkedHashMap<>();
        List<String> dups = new ArrayList<>();
        for (NodeTuple t : m.getValue()) {
            String key = t.getKeyNode() instanceof ScalarNode ks ? ks.getValue() : String.valueOf(t.getKeyNode());
            if (entries.containsKey(key)) {
                dups.add(key);
            }
            entries.put(key, convert(t.getValueNode(), offset));
        }
        return new YMap(entries, line, dups);
    }

    private static String kind(Tag tag) {
        if (Tag.INT.equals(tag)) {
            return "INT";
        }
        if (Tag.FLOAT.equals(tag)) {
            return "FLOAT";
        }
        if (Tag.BOOL.equals(tag)) {
            return "BOOL";
        }
        if (Tag.NULL.equals(tag)) {
            return "NULL";
        }
        return "STR";
    }
}
