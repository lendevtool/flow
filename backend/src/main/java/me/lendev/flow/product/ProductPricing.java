package me.lendev.flow.product;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 相邻价格区间共用同一边界，数据库以毫秒保存生效时间。
 */
final class ProductPricing {
    private ProductPricing() {
    }

    static LocalDateTime nextStart(LocalDateTime previous, LocalDateTime proposed) {
        return proposed.isAfter(previous) ? proposed : previous.plus(1, ChronoUnit.MILLIS);
    }
}
