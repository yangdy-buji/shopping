package com.yuanyuan.notification.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 映射的条件表达式（event_template_mapping.condition_expr，通知与统计 §5；变更 iteration-5 #528）。手写解析、只做字符串比较：
 * 不用 SpEL、脚本引擎或反射，表达式碰不到任何对象，变量只来自发送变量表。
 *
 * <pre>
 * expr   := and ('||' and)*
 * and    := unary ('&amp;&amp;' unary)*
 * unary  := '!' unary | '(' expr ')' | atom
 * atom   := 'tag:' NAME | FIELD ('==' | '!=') VALUE | FIELD 'in' '(' VALUE (',' VALUE)* ')'
 * VALUE  := 裸词（字母数字 _ . -）| "双引号字符串"（不支持转义）
 * </pre>
 *
 * 缺失的变量：== 与 in 为假，!= 为真。tag:x 查变量 tags（逗号分隔）。长度、词元数、嵌套都有上限（防止病态输入）。
 */
public final class ConditionExpr {

    public static final int MAX_LENGTH = 255;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_TOKENS = 64;
    /** tag:x 读的变量名。 */
    public static final String TAGS_VARIABLE = "tags";

    private static final Pattern TOKEN = Pattern.compile("\\s*(?:(\\|\\||&&|==|!=|!|\\(|\\)|,)"
            + "|(tag:[A-Za-z0-9_.-]+)"
            + "|\"([^\"]*)\""
            + "|([A-Za-z0-9_.-]+))");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    private final Predicate<Map<String, String>> root;
    private final Set<String> fields;

    private ConditionExpr(Predicate<Map<String, String>> root, Set<String> fields) {
        this.root = root;
        this.fields = fields;
    }

    /** 表达式不合法。 */
    public static final class InvalidConditionException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        InvalidConditionException(String reason) {
            super(reason);
        }
    }

    /** @throws InvalidConditionException 不符合语法或超过上限 */
    public static ConditionExpr parse(String source) {
        if (source == null || source.length() > MAX_LENGTH) {
            throw new InvalidConditionException("length");
        }
        Parser p = new Parser(tokenize(source));
        Predicate<Map<String, String>> node = p.or(0);
        if (!p.done()) {
            throw new InvalidConditionException("trailing");
        }
        return new ConditionExpr(node, Set.copyOf(p.fields));
    }

    /** 空表达式 = 不过滤。 */
    public static boolean isBlank(String source) {
        return source == null || source.isBlank();
    }

    public boolean test(Map<String, String> variables) {
        return root.test(variables == null ? Map.of() : variables);
    }

    /** 引用的变量（含 tag: 用到的 tags）。 */
    public Set<String> fields() {
        return fields;
    }

    private record Token(Kind kind, String text) {}

    private enum Kind {
        OP,
        TAG,
        QUOTED,
        WORD
    }

    private static List<Token> tokenize(String source) {
        List<Token> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(source);
        int at = 0;
        String rest = source.stripTrailing();
        while (at < rest.length()) {
            m.region(at, rest.length());
            if (!m.lookingAt()) {
                throw new InvalidConditionException("token");
            }
            at = m.end();
            if (m.group(1) != null) {
                out.add(new Token(Kind.OP, m.group(1)));
            } else if (m.group(2) != null) {
                out.add(new Token(Kind.TAG, m.group(2).substring(4)));
            } else if (m.group(3) != null) {
                out.add(new Token(Kind.QUOTED, m.group(3)));
            } else {
                out.add(new Token(Kind.WORD, m.group(4)));
            }
            if (out.size() > MAX_TOKENS) {
                throw new InvalidConditionException("tokens");
            }
        }
        if (out.isEmpty()) {
            throw new InvalidConditionException("empty");
        }
        return out;
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int at;
        final Set<String> fields = new TreeSet<>();

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        boolean done() {
            return at == tokens.size();
        }

        private boolean accept(String op) {
            if (!done()
                    && tokens.get(at).kind() == Kind.OP
                    && tokens.get(at).text().equals(op)) {
                at++;
                return true;
            }
            return false;
        }

        private void expect(String op) {
            if (!accept(op)) {
                throw new InvalidConditionException("expected " + op);
            }
        }

        Predicate<Map<String, String>> or(int depth) {
            Predicate<Map<String, String>> left = and(depth);
            while (accept("||")) {
                left = left.or(and(depth));
            }
            return left;
        }

        private Predicate<Map<String, String>> and(int depth) {
            Predicate<Map<String, String>> left = unary(depth);
            while (accept("&&")) {
                left = left.and(unary(depth));
            }
            return left;
        }

        private Predicate<Map<String, String>> unary(int depth) {
            if (depth > MAX_DEPTH) {
                throw new InvalidConditionException("depth");
            }
            if (accept("!")) {
                return unary(depth + 1).negate();
            }
            if (accept("(")) {
                Predicate<Map<String, String>> inner = or(depth + 1);
                expect(")");
                return inner;
            }
            return atom();
        }

        private Predicate<Map<String, String>> atom() {
            if (done()) {
                throw new InvalidConditionException("end");
            }
            Token t = tokens.get(at++);
            if (t.kind() == Kind.TAG) {
                fields.add(TAGS_VARIABLE);
                String tag = t.text();
                return v -> {
                    String tags = v.get(TAGS_VARIABLE);
                    return tags != null
                            && Arrays.stream(tags.split(",")).map(String::trim).anyMatch(tag::equals);
                };
            }
            if (t.kind() != Kind.WORD || !FIELD.matcher(t.text()).matches()) {
                throw new InvalidConditionException("field");
            }
            String field = t.text();
            fields.add(field);
            if (accept("==")) {
                String value = value();
                return v -> value.equals(v.get(field));
            }
            if (accept("!=")) {
                String value = value();
                return v -> !value.equals(v.get(field));
            }
            if (!done()
                    && tokens.get(at).kind() == Kind.WORD
                    && "in".equals(tokens.get(at).text())) {
                at++;
                expect("(");
                List<String> values = new ArrayList<>();
                values.add(value());
                while (accept(",")) {
                    values.add(value());
                }
                expect(")");
                Set<String> set = Set.copyOf(new java.util.HashSet<>(values));
                return v -> v.get(field) != null && set.contains(v.get(field));
            }
            throw new InvalidConditionException("operator");
        }

        private String value() {
            if (done()) {
                throw new InvalidConditionException("end");
            }
            Token t = tokens.get(at++);
            if (t.kind() != Kind.WORD && t.kind() != Kind.QUOTED) {
                throw new InvalidConditionException("value");
            }
            return t.text();
        }
    }
}
