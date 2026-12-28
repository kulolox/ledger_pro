package com.example.back_end.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 离线同步批量更新请求：将 N 次串行 PUT 合并为 1 次批量事务更新。
 */
public record BatchUpdateRequest(@NotEmpty @Size(max = 500) @Valid List<BatchUpdateItem> items) {

    public record BatchUpdateItem(
            @NotNull Long id,
            Long book_id,
            Integer type,
            @Positive(message = "交易金额必须大于0") @Max(value = 2000000000L, message = "交易金额超出上限(单笔最大 2000 万元)")
                    Integer amount,
            Long account_id,
            Long to_account_id,
            Long category_id,
            @Size(max = 500) String remark,
            String trans_time) {}
}
