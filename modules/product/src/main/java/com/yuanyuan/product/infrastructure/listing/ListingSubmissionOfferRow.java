package com.yuanyuan.product.infrastructure.listing;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("listing_submission_offer")
public class ListingSubmissionOfferRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String submissionNo;
    public Long sellerId;
    public String externalRef;
    public String sellerSku;
    public Long offerId;
    public Long productId;
    public String matchResult;
    public Long editSuggestionId;
    public LocalDateTime createdAt;
}
