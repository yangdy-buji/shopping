package com.yuanyuan.cs.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** cs_contact：站外请求方（访客、权利人）的联系方式密文，主键 case_no；email_hash 供检索与隐私请求。 */
@Mapper
public interface ContactMapper {

    @Insert("INSERT IGNORE INTO cs_contact (case_no, contact_cipher, email_hash, created_at)"
            + " VALUES (#{caseNo}, #{cipher}, #{emailHash}, #{now})")
    int insertIgnore(
            @Param("caseNo") String caseNo,
            @Param("cipher") byte[] cipher,
            @Param("emailHash") String emailHash,
            @Param("now") LocalDateTime now);

    @Select("SELECT contact_cipher FROM cs_contact WHERE case_no = #{caseNo}")
    byte[] cipherOf(@Param("caseNo") String caseNo);

    @Select("SELECT case_no FROM cs_contact WHERE email_hash = #{emailHash} ORDER BY created_at LIMIT 500")
    List<String> casesByEmailHash(@Param("emailHash") String emailHash);

    @Delete("DELETE FROM cs_contact WHERE case_no = #{caseNo}")
    int delete(@Param("caseNo") String caseNo);
}
