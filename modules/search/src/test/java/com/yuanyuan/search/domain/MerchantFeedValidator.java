package com.yuanyuan.search.domain;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 测试用的 feed 校验器：按 {@code merchant-feed/rules.json}（摘自 Google 商品数据规范）逐条检查，返回全部违规。
 * 与生产代码的 {@link MerchantFeedXml} 独立实现（DOM 解析），避免“自己验证自己”。
 */
public final class MerchantFeedValidator {

    private final JsonNode rules;

    public MerchantFeedValidator() {
        try (InputStream in = MerchantFeedValidator.class.getResourceAsStream("/merchant-feed/rules.json")) {
            this.rules = JsonMapper.builder().build().readTree(in);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 解析后的条目：字段名（g: 命名空间的带前缀）→ 文本。 */
    public static List<Map<String, String>> items(byte[] xml) {
        Document doc = parse(xml);
        List<Map<String, String>> out = new ArrayList<>();
        NodeList nodes = doc.getElementsByTagName("item");
        for (int i = 0; i < nodes.getLength(); i++) {
            out.add(fields((Element) nodes.item(i)));
        }
        return out;
    }

    public List<String> validate(byte[] xml) {
        List<String> errors = new ArrayList<>();
        Document doc = parse(xml);
        Element rss = doc.getDocumentElement();
        if (!"rss".equals(rss.getLocalName()) || !"2.0".equals(rss.getAttribute("version"))) {
            errors.add("root must be <rss version=\"2.0\">");
        }
        NodeList channels = rss.getElementsByTagName("channel");
        if (channels.getLength() != 1) {
            errors.add("exactly one <channel> required");
            return errors;
        }
        Map<String, String> channel = fields((Element) channels.item(0));
        rules.get("channelRequired").forEach(f -> {
            if (blank(channel.get(f.asString()))) {
                errors.add("channel missing " + f.asString());
            }
        });
        Pattern price = Pattern.compile(rules.get("pricePattern").asString());
        Pattern gtin = Pattern.compile(rules.get("gtinPattern").asString());
        Set<String> ids = new HashSet<>();
        List<Map<String, String>> items = items(xml);
        for (int i = 0; i < items.size(); i++) {
            Map<String, String> it = items.get(i);
            String at = "item[" + i + "](" + it.get("g:id") + ") ";
            rules.get("itemRequired").forEach(f -> {
                if (blank(it.get(f.asString()))) {
                    errors.add(at + "missing " + f.asString());
                }
            });
            if (it.get("g:id") != null && !ids.add(it.get("g:id"))) {
                errors.add(at + "duplicate g:id");
            }
            rules.get("maxLength").properties().forEach(e -> {
                String v = it.get(e.getKey());
                if (v != null && v.length() > e.getValue().asInt()) {
                    errors.add(at + e.getKey() + " longer than " + e.getValue().asInt());
                }
            });
            rules.get("enums").properties().forEach(e -> {
                String v = it.get(e.getKey());
                if (v != null) {
                    boolean ok = false;
                    for (JsonNode allowed : e.getValue()) {
                        ok |= allowed.asString().equals(v);
                    }
                    if (!ok) {
                        errors.add(at + e.getKey() + " not allowed: " + v);
                    }
                }
            });
            rules.get("priceFields").forEach(f -> {
                String v = it.get(f.asString());
                if (v != null && !price.matcher(v).matches()) {
                    errors.add(at + f.asString() + " bad format: " + v);
                }
            });
            if (it.get("g:sale_price") != null && it.get("g:price") != null) {
                BigDecimal sale = new BigDecimal(it.get("g:sale_price").split(" ")[0]);
                BigDecimal regular = new BigDecimal(it.get("g:price").split(" ")[0]);
                if (sale.compareTo(regular) >= 0) {
                    errors.add(at + "g:sale_price must be lower than g:price");
                }
            }
            rules.get("httpsFields").forEach(f -> {
                String v = it.get(f.asString());
                if (v != null && !v.startsWith("https://")) {
                    errors.add(at + f.asString() + " must be https: " + v);
                }
            });
            rules.get("linkMustContain").forEach(p -> {
                String link = it.get("link");
                if (link != null && !link.contains(p.asString())) {
                    errors.add(at + "link missing " + p.asString());
                }
            });
            boolean noIdentifier = "no".equals(it.get("g:identifier_exists"));
            boolean hasId = it.get("g:gtin") != null || it.get("g:mpn") != null;
            if (noIdentifier == hasId) {
                errors.add(at + "exactly one of identifier_exists=no or gtin/mpn required");
            }
            if (it.get("g:gtin") != null && !gtin.matcher(it.get("g:gtin")).matches()) {
                errors.add(at + "g:gtin bad length: " + it.get("g:gtin"));
            }
            if (it.get("g:mpn") != null && blank(it.get("g:brand"))) {
                errors.add(at + "g:mpn requires g:brand");
            }
        }
        return errors;
    }

    private static Map<String, String> fields(Element parent) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && !"item".equals(e.getLocalName())) {
                String key =
                        MerchantFeedXml.NS_G.equals(e.getNamespaceURI()) ? "g:" + e.getLocalName() : e.getLocalName();
                out.put(key, e.getTextContent());
            }
        }
        return out;
    }

    private static Document parse(byte[] xml) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            throw new IllegalStateException("feed is not well-formed XML: " + e.getMessage(), e);
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
