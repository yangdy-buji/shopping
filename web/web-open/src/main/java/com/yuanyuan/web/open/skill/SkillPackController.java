package com.yuanyuan.web.open.skill;

import com.yuanyuan.product.api.ListingSkillPackApi;
import com.yuanyuan.product.api.ListingSkillPackApi.SkillFile;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import org.springframework.web.util.UrlPathHelper;

/**
 * 技能包与发现文件的公开托管（设计“公网访问与发布”）：/skills/listing/{v1|latest|当前版本号}/…、/.well-known/agent-skills.json、/llms.txt。
 * 一期 dev 由应用直接提供同一路径；上线后由对象存储 + CDN 托管。公网根地址取 shop.open.public-base-url，未配置时取请求的根地址。
 */
@Hidden
@RestController
class SkillPackController {

    private final ListingSkillPackApi skills;
    private final String configuredBaseUrl;

    SkillPackController(ListingSkillPackApi skills, @Value("${shop.open.public-base-url:}") String configuredBaseUrl) {
        this.skills = skills;
        this.configuredBaseUrl = configuredBaseUrl.endsWith("/")
                ? configuredBaseUrl.substring(0, configuredBaseUrl.length() - 1)
                : configuredBaseUrl;
    }

    @GetMapping("/skills/listing/{version}/**")
    ResponseEntity<byte[]> file(@PathVariable String version, HttpServletRequest request) {
        String full = new UrlPathHelper().getPathWithinApplication(request);
        String prefix = "/skills/listing/" + version + "/";
        String path = full.startsWith(prefix) ? full.substring(prefix.length()) : "";
        SkillFile f = skills.file(version, path, baseUrl());
        // 固定版本目录不可变：长缓存；别名（v1、latest）短缓存
        CacheControl cache = version.matches("\\d+\\.\\d+\\.\\d+")
                ? CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable()
                : CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic();
        ResponseEntity.BodyBuilder b = ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(cache)
                .eTag("\"" + f.sha256() + "\"");
        if (path.endsWith(".zip")) {
            b.header("Content-Disposition", "attachment; filename=\"listing-skill.zip\"");
        }
        return b.body(f.content());
    }

    @GetMapping(value = "/.well-known/agent-skills.json", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> discovery() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic())
                .contentType(MediaType.APPLICATION_JSON)
                .body(skills.discoveryJson(baseUrl()));
    }

    @GetMapping(value = "/llms.txt")
    ResponseEntity<String> llms() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic())
                .contentType(new MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8))
                .body(skills.llmsTxt(baseUrl()));
    }

    private String baseUrl() {
        if (!configuredBaseUrl.isBlank()) {
            return configuredBaseUrl;
        }
        return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
    }
}
