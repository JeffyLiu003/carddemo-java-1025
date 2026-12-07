package com.carddemo.marketing.application;

import com.carddemo.marketing.domain.model.Campaign;
import com.carddemo.marketing.domain.model.RewardGrant;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 返现记录视图：附带活动编码与适用等级编码，便于前台直接展示标签。
 */
public record RewardView(
        String rewardId,
        String campaignId,
        String campaignCode,
        List<String> eligibleProductCodes,
        String transactionId,
        String accountId,
        String cardNumber,
        String customerId,
        BigDecimal transactionAmount,
        BigDecimal cashbackAmount,
        String status,
        String failureReason,
        LocalDateTime createdAt,
        LocalDateTime grantedAt) {

    public static RewardView of(RewardGrant grant, Campaign campaign) {
        return new RewardView(
                grant.getRewardId(),
                grant.getCampaignId(),
                campaign == null ? null : campaign.getCode(),
                campaign == null ? List.of() : campaign.productCodes(),
                grant.getTransactionId(),
                grant.getAccountId(),
                grant.getCardNumber(),
                grant.getCustomerId(),
                grant.getTransactionAmount(),
                grant.getCashbackAmount(),
                grant.getStatus().name(),
                grant.getFailureReason(),
                grant.getCreatedAt(),
                grant.getGrantedAt());
    }
}
