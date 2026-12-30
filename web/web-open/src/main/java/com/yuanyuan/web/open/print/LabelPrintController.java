package com.yuanyuan.web.open.print;

import com.yuanyuan.fulfillment.api.LabelPrintApi;
import com.yuanyuan.fulfillment.api.LabelPrintApi.PrintJob;
import com.yuanyuan.web.open.auth.ApiKeyInterceptor;
import com.yuanyuan.web.open.auth.OpenAccess;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 面单打印助手接口 /open/print/v1（cn-#165，scripts/print-agent）：只给自己仓库的电脑用，不进公开的接口文档。
 * 面单含收件地址：Key 只要 label:print 一个 scope，且只能读自己领取过、还没出库的面单。
 */
@Hidden
@RestController
@RequestMapping("/open/print/v1")
@OpenAccess(scopes = LabelPrintApi.SCOPE)
class LabelPrintController {

    private final LabelPrintApi queue;

    LabelPrintController(LabelPrintApi queue) {
        this.queue = queue;
    }

    /** 领取下一张；没有时 204。 */
    @PostMapping("/claim")
    ResponseEntity<PrintJob> claim(HttpServletRequest http) {
        return queue.claimNext(seller(http))
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping(path = "/labels/{packageNo}", produces = MediaType.APPLICATION_PDF_VALUE)
    ResponseEntity<byte[]> label(@PathVariable String packageNo, HttpServletRequest http) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_PDF)
                .body(queue.label(seller(http), packageNo));
    }

    @PostMapping("/labels/{packageNo}/printed")
    ResponseEntity<Void> printed(@PathVariable String packageNo, HttpServletRequest http) {
        queue.printed(seller(http), packageNo);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/labels/{packageNo}/failed")
    ResponseEntity<Void> failed(@PathVariable String packageNo, HttpServletRequest http) {
        queue.failed(seller(http), packageNo);
        return ResponseEntity.noContent().build();
    }

    private static long seller(HttpServletRequest http) {
        return ApiKeyInterceptor.principal(http).sellerId();
    }
}
