package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 商家后台的身份守护（变更 iteration-5 #1066）：商家 id 只能来自登录会话。请求参数、路径与请求体都不得带商家或店铺 id，也不得出现写死的自营商家——
 * 任何一处破例都可能让一家商家读到、改到另一家的数据。
 */
class SellerIdentityGuardTest {

    private static final Set<String> FORBIDDEN = Set.of("sellerid", "shopid", "merchantid");
    private static final JavaClasses WEB_SELLER = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.yuanyuan.web.seller");

    @Test
    void requestsNeverCarryASellerId() {
        List<String> bad = new ArrayList<>();
        int handlers = 0;
        for (JavaClass c : WEB_SELLER) {
            for (Method m : c.reflect().getDeclaredMethods()) {
                for (Parameter p : m.getParameters()) {
                    boolean body = p.isAnnotationPresent(RequestBody.class);
                    if (!body
                            && !p.isAnnotationPresent(RequestParam.class)
                            && !p.isAnnotationPresent(PathVariable.class)) {
                        continue;
                    }
                    handlers++;
                    String where = c.getSimpleName() + "." + m.getName();
                    if (body) {
                        collect(p.getType(), where, bad);
                    } else if (forbidden(p.getName()) || forbidden(boundName(p))) {
                        bad.add(where + "(" + p.getName() + ")");
                    }
                }
            }
        }
        assertThat(handlers).as("扫描到的请求参数").isGreaterThan(20);
        assertThat(bad).isEmpty();
    }

    @Test
    void theSelfOperatedSellerIsNeverHardCoded() throws Exception {
        Pattern self = Pattern.compile("SELF_SELLER_ID|SELF_SHOP_ID");
        Path root = Path.of("..", "web", "web-seller", "src", "main", "java");
        try (Stream<Path> files = Files.walk(root)) {
            List<Path> java = files.filter(f -> f.toString().endsWith(".java")).toList();
            assertThat(java).isNotEmpty();
            for (Path f : java) {
                assertThat(self.matcher(Files.readString(f)).find())
                        .as(f.toString())
                        .isFalse();
            }
        }
    }

    private static void collect(Class<?> type, String where, List<String> bad) {
        if (!type.isRecord()) {
            return;
        }
        for (RecordComponent r : type.getRecordComponents()) {
            if (forbidden(r.getName())) {
                bad.add(where + " " + type.getSimpleName() + "." + r.getName());
            }
            collect(r.getType(), where, bad);
            if (r.getGenericType() instanceof java.lang.reflect.ParameterizedType t) {
                for (var a : t.getActualTypeArguments()) {
                    if (a instanceof Class<?> k) {
                        collect(k, where, bad);
                    }
                }
            }
        }
    }

    private static String boundName(Parameter p) {
        RequestParam q = p.getAnnotation(RequestParam.class);
        PathVariable v = p.getAnnotation(PathVariable.class);
        return q != null ? q.name() + q.value() : v != null ? v.name() + v.value() : "";
    }

    private static boolean forbidden(String name) {
        return FORBIDDEN.contains(name.toLowerCase(java.util.Locale.ROOT));
    }
}
