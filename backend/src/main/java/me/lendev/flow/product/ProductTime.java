package me.lendev.flow.product;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 商品历史字段沿用系统本地时间，按数据库精度统一截断。
 */
@Component
@RequiredArgsConstructor
class ProductTime {
    private final Clock clock;

    LocalDateTime current() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneId.systemDefault()).truncatedTo(ChronoUnit.MILLIS);
    }
}
