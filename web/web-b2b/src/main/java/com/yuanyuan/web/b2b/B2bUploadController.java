package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.AttachmentApi;
import com.yuanyuan.b2b.api.AttachmentApi.UploadReceipt;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.ErrorBody;
import com.yuanyuan.common.web.GlobalExceptionHandler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

/**
 * 上传询盘附件。multipart 延迟解析（spring.servlet.multipart.resolve-lazily）：先判开关与限频再读请求体；超限的异常因此在本类里抛出，
 * 由本类映射成 413（ErrorCategory 没有 413）。
 */
@Tag(name = "b2b-inquiries")
@RestController
@RequestMapping("/api/b2b/v1")
@B2bFeature(B2bConfigController.INQUIRY_FLAG)
class B2bUploadController {

    static final B2bRateLimiter.Scene UPLOAD = new B2bRateLimiter.Scene(
            "upload", Duration.ofMinutes(10), "web.rate.b2b-upload.per-ip", 30, "web.rate.b2b-upload.per-subject", 30);

    static final int MAX_IN_MEMORY = 4;
    static final Duration MAX_WAIT = Duration.ofSeconds(3);
    static final long BUSY_RETRY_SECONDS = 5;

    private static final Logger log = LoggerFactory.getLogger(B2bUploadController.class);

    private final Semaphore inMemory = new Semaphore(MAX_IN_MEMORY, true);
    private final AttachmentApi attachments;
    private final B2bGuardApi guard;
    private final B2bRateLimiter limiter;
    private final B2bVisitor visitor;
    private final SysConfig config;
    private final ShopMessages messages;

    B2bUploadController(
            AttachmentApi attachments,
            B2bGuardApi guard,
            B2bRateLimiter limiter,
            B2bVisitor visitor,
            SysConfig config,
            ShopMessages messages) {
        this.attachments = attachments;
        this.guard = guard;
        this.limiter = limiter;
        this.visitor = visitor;
        this.config = config;
        this.messages = messages;
    }

    /** 只用于接口文档。 */
    record UploadForm(
            @Schema(type = "string", format = "binary", requiredMode = Schema.RequiredMode.REQUIRED)
            String file,

            @Schema(nullable = true, description = "Required unless signed in")
            String turnstileToken) {}

    record UploadedFile(String uploadToken, String fileName, long size) {

        @Override
        public String toString() {
            return "UploadedFile[size=" + size + "]";
        }
    }

    @Operation(
            summary = "上传一个附件（PDF、PNG、JPEG、WebP、XLSX、DOCX），返回提交询盘时带回的令牌",
            requestBody =
                    @RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                                            schema = @Schema(implementation = UploadForm.class))))
    @PostMapping("/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    UploadedFile upload(HttpServletRequest http) throws IOException {
        String ip = EdgeClient.ip(http);
        Long contactId = visitor.contactId(http);
        // 已登录按联系人计，匿名按 IP（同询盘）
        if (contactId == null) {
            limiter.check(UPLOAD, ip, null);
        } else {
            limiter.check(UPLOAD, null, B2bArguments.contactSubject(contactId));
        }
        MultipartHttpServletRequest form = WebUtils.getNativeRequest(http, MultipartHttpServletRequest.class);
        if (form == null) {
            throw B2bArguments.invalid("file");
        }
        MultipartFile file = single(form);
        if (file.getSize()
                > config.getLong(
                        B2bConfigController.UPLOAD_MAX_BYTES_CONFIG, B2bConfigController.UPLOAD_MAX_BYTES_DEFAULT)) {
            // 读进内存之前先挡
            throw new MaxUploadSizeExceededException(file.getSize());
        }
        if (contactId == null) {
            guard.requireHuman(form.getParameter("turnstileToken"), ip);
        }
        UploadReceipt r = store(file, ip);
        return new UploadedFile(r.uploadToken(), r.fileName(), r.size());
    }

    /** 整个文件要放进内存（按内容判类型、写对象存储），同时处理的个数有上限，免得几十个大文件把堆占满。 */
    private UploadReceipt store(MultipartFile file, String ip) throws IOException {
        if (!acquire()) {
            log.warn("b2b upload refused: {} uploads already in progress", MAX_IN_MEMORY);
            throw new BizException(
                    CommonError.COMMON_RATE_LIMITED,
                    CommonError.COMMON_RATE_LIMITED.defaultMessage(),
                    Map.of("retryAfterSeconds", BUSY_RETRY_SECONDS));
        }
        try {
            return attachments.upload(file.getOriginalFilename(), file.getBytes(), ip);
        } catch (BizException e) {
            if (B2bError.B2B_UPLOAD_TOO_LARGE.code().equals(e.code())) {
                throw new MaxUploadSizeExceededException(file.getSize(), e);
            }
            throw e;
        } finally {
            inMemory.release();
        }
    }

    private boolean acquire() {
        try {
            return inMemory.tryAcquire(MAX_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(CommonError.COMMON_UNAVAILABLE);
        }
    }

    private static MultipartFile single(MultipartHttpServletRequest form) {
        List<MultipartFile> files;
        try {
            files = form.getMultiFileMap().values().stream()
                    .flatMap(List::stream)
                    .toList();
        } catch (MaxUploadSizeExceededException e) {
            throw e;
        } catch (MultipartException e) {
            // 请求体不完整或格式不对
            throw B2bArguments.invalid("file");
        }
        if (files.size() != 1 || !"file".equals(files.getFirst().getName())) {
            throw B2bArguments.invalid("file");
        }
        return files.getFirst();
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorBody> tooLarge(Locale locale) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody(
                        B2bError.B2B_UPLOAD_TOO_LARGE.code(),
                        messages.text(
                                B2bError.B2B_UPLOAD_TOO_LARGE.code(),
                                List.of(),
                                B2bError.B2B_UPLOAD_TOO_LARGE.defaultMessage(),
                                locale),
                        null,
                        GlobalExceptionHandler.traceId()));
    }
}
