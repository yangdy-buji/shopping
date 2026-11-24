package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.product.api.ProductMediaApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bUploadRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** B2B 展示图上传：产品库的上传接口要 product:offer，业务员没有，这里按 b2b:listing 放行，签发逻辑同一个。 */
@Tag(name = "admin-b2b-media")
@RestController
@RequestMapping("/api/admin/v1/b2b/media")
class B2bMediaController {

    private final ProductMediaApi media;

    B2bMediaController(ProductMediaApi media) {
        this.media = media;
    }

    @Operation(operationId = "b2bCreateImageUpload", summary = "签发展示图预签名上传地址（浏览器直传，PUT 时带相同 Content-Type）")
    @PostMapping("/uploads")
    @RequirePermission(Permissions.B2B_LISTING)
    ProductMediaApi.UploadTicket upload(@Valid @RequestBody B2bUploadRequest req) {
        return media.createImageUpload(req.fileName(), req.contentType(), req.sizeBytes());
    }
}
