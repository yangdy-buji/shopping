package com.yuanyuan.spi.supply;

/** 纯 JDK 的 JSON 语法检查（RFC 8259，只校验不解析）：契约不依赖 JSON 库，{@link AdapterState} 要能直接写进 JSON 列。 */
final class JsonSyntax {

    private final String s;
    private int i;

    private JsonSyntax(String s) {
        this.s = s;
    }

    /** 是否恰好是一个 JSON 对象（前后可有空白）。 */
    static boolean isObject(String text) {
        JsonSyntax p = new JsonSyntax(text);
        try {
            p.ws();
            if (!p.peek('{')) {
                return false;
            }
            p.value(0);
            p.ws();
            return p.i == text.length();
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /** {@code {}}（中间只有空白）。 */
    static boolean isEmptyObject(String text) {
        String t = text.strip();
        return t.length() >= 2
                && t.charAt(0) == '{'
                && t.charAt(t.length() - 1) == '}'
                && t.substring(1, t.length() - 1).isBlank();
    }

    private static final int MAX_DEPTH = 64;

    private void value(int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalStateException("too deep");
        }
        ws();
        char c = next();
        switch (c) {
            case '{' -> object(depth);
            case '[' -> array(depth);
            case '"' -> string();
            case 't' -> literal("rue");
            case 'f' -> literal("alse");
            case 'n' -> literal("ull");
            default -> {
                if (c == '-' || (c >= '0' && c <= '9')) {
                    i--;
                    number();
                } else {
                    throw new IllegalStateException("unexpected " + c);
                }
            }
        }
    }

    private void object(int depth) {
        ws();
        if (peek('}')) {
            i++;
            return;
        }
        while (true) {
            ws();
            expect('"');
            string();
            ws();
            expect(':');
            value(depth + 1);
            ws();
            char c = next();
            if (c == '}') {
                return;
            }
            if (c != ',') {
                throw new IllegalStateException("expected , or }");
            }
        }
    }

    private void array(int depth) {
        ws();
        if (peek(']')) {
            i++;
            return;
        }
        while (true) {
            value(depth + 1);
            ws();
            char c = next();
            if (c == ']') {
                return;
            }
            if (c != ',') {
                throw new IllegalStateException("expected , or ]");
            }
        }
    }

    private void string() {
        while (true) {
            char c = next();
            if (c == '"') {
                return;
            }
            if (c < 0x20) {
                throw new IllegalStateException("control character in string");
            }
            if (c == '\\') {
                char e = next();
                if (e == 'u') {
                    for (int k = 0; k < 4; k++) {
                        if (Character.digit(next(), 16) < 0) {
                            throw new IllegalStateException("bad unicode escape");
                        }
                    }
                } else if ("\"\\/bfnrt".indexOf(e) < 0) {
                    throw new IllegalStateException("bad escape");
                }
            }
        }
    }

    private void number() {
        if (peek('-')) {
            i++;
        }
        if (peek('0')) {
            i++;
        } else {
            digits();
        }
        if (peek('.')) {
            i++;
            digits();
        }
        if (peek('e') || peek('E')) {
            i++;
            if (peek('+') || peek('-')) {
                i++;
            }
            digits();
        }
    }

    private void digits() {
        int start = i;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            i++;
        }
        if (i == start) {
            throw new IllegalStateException("expected digit");
        }
    }

    private void literal(String rest) {
        if (!s.startsWith(rest, i)) {
            throw new IllegalStateException("bad literal");
        }
        i += rest.length();
    }

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                i++;
            } else {
                return;
            }
        }
    }

    private boolean peek(char c) {
        return i < s.length() && s.charAt(i) == c;
    }

    private void expect(char c) {
        if (next() != c) {
            throw new IllegalStateException("expected " + c);
        }
    }

    private char next() {
        if (i >= s.length()) {
            throw new IllegalStateException("unexpected end");
        }
        return s.charAt(i++);
    }
}
