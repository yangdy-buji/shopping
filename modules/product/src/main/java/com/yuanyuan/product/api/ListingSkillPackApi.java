package com.yuanyuan.product.api;

/**
 * 发品技能包（Agent Skill）的公开内容：web-open 以 /skills/listing/… 提供（一期 dev 由应用直接托管；上线后为对象存储 + CDN）。
 * 内容中的 {@code <platform-domain>} 占位由调用方传入的公网根地址替换。
 */
public interface ListingSkillPackApi {

    /** 当前稳定版本号，如 1.2.0。 */
    String currentVersion();

    /**
     * 技能包内的文件或整包。
     *
     * @param version 主版本别名 v1、latest，或当前固定版本号（如 1.2.0）；其他版本抛 LISTING_SKILL_FILE_NOT_FOUND
     * @param path 包内相对路径（SKILL.md、reference/fields.md…），以及 listing-skill.zip、listing-skill.zip.sha256、CHANGELOG.md
     * @param baseUrl 公网根地址，如 https://open.example.com（不带末尾斜杠）
     */
    SkillFile file(String version, String path, String baseUrl);

    /** /.well-known/agent-skills.json */
    String discoveryJson(String baseUrl);

    /** /llms.txt */
    String llmsTxt(String baseUrl);

    record SkillFile(String path, String contentType, byte[] content, String sha256) {}
}
