package me.lendev.flow.calendar;

import static me.lendev.flow.calendar.TradingCalendarModels.*;
import static me.lendev.flow.calendar.TradingCalendarService.*;
import static me.lendev.flow.common.response.BizResponseCode.TRADING_CALENDAR_BASE_CLOSED;

import java.time.LocalDate;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.calendar.TradingCalendarRepository.MarketItem;
import me.lendev.flow.calendar.TradingCalendarRepository.StoredDay;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.exception.BizException;

/**
 * 按单次排期请求复用有界偏移扫描窗口，校验日历是否连续覆盖。
 */
@RequiredArgsConstructor
class TradingDayOffsets {
    private final TradingCalendarRepository repository;
    private final TradingCalendarPlanner planner;

    private static final int OFFSET_WINDOW = 128;
    private static final int MAX_SCHEDULE_SEARCH_DAYS = 3660;

    /**
     * 单向顺序扫描，保留当前窗口和交易日计数，供后续更远的偏移继续使用。
     */
    private final class OffsetScan {

        private final MarketItem market;
        private final LocalDate bound;
        private final boolean forward;
        private final int step;
        private LocalDate cursor;
        private LocalDate windowEnd;
        private Iterator<StoredDay> rows = Collections.emptyIterator();
        private long traded;

        private OffsetScan(MarketItem market, LocalDate base, LocalDate bound, boolean forward) {
            this.market = market;
            this.bound = bound;
            this.forward = forward;
            step = forward ? 1 : -1;
            cursor = base.plusDays(step);
            windowEnd = base;
        }

        private LocalDate find(int offset) {
            long target = Math.abs((long) offset);
            while (!beyond(cursor, bound, forward)) {
                if (beyond(cursor, windowEnd, forward)) {
                    windowEnd = offsetWindowEnd(cursor, bound, forward);
                    rows = scanWindow().iterator();
                }
                if (!rows.hasNext()) {
                    throw coverage(market, cursor);
                }
                var row = rows.next();
                if (!cursor.equals(row.date())) {
                    throw coverage(market, cursor);
                }
                cursor = cursor.plusDays(step);
                if (row.values().trading() && ++traded == target) {
                    return row.date();
                }
            }
            return null;
        }

        private List<StoredDay> scanWindow() {
            return forward ? repository.range(market.id(), cursor, windowEnd, true)
                    : repository.range(market.id(), windowEnd, cursor, false);
        }
    }

    /**
     * 从已覆盖的基准日期向前或向后按交易日计数，扫描遇到覆盖缺口即中止。
     *
     * @param code 市场编码
     * @param date 基准日期
     * @param n    交易日偏移量，正数向未来、负数向过去，零要求基准日为交易日
     * @return 目标交易日
     * @throws BizException 日期覆盖缺失，或零偏移的基准日休市
     */
    Offset offset(String code, LocalDate date, int n) {
        requireDate(date);
        MarketItem market = requireMarket(code);
        StoredDay base = requireDay(market, date);
        if (n == 0) {
            if (!base.values().trading()) {
                throw BizException.localized(TRADING_CALENDAR_BASE_CLOSED, "error.12002", market.market().code(), date);
            }
            return new Offset(date);
        }
        return new Offset(scanOffset(market, date, n, n > 0 ? MAX_DATE : MIN_DATE, false));
    }

    /**
     * 同一交易日历快照中计算待办日期，要求 T 已配置为交易日并限制搜索范围。
     *
     * @param code    市场编码
     * @param base    待办排期的交易日锚点 T
     * @param offsets 相对 T 的交易日偏移集合
     * @return 市场参数项 ID 和各偏移对应的交易日
     * @throws BadRequestException 偏移超出限制，或在搜索范围内无法确定目标
     * @throws BizException        交易日历存在覆盖缺口，或锚点休市
     */
    ScheduleOffsets scheduleOffsets(String code, LocalDate base, Set<Integer> offsets) {
        requireDate(base);
        MarketItem market = requireMarket(code);
        if (!requireDay(market, base).values().trading()) {
            throw BizException.localized(TRADING_CALENDAR_BASE_CLOSED, "error.12002", market.market().code(), base);
        }
        Map<Integer, LocalDate> dates = new TreeMap<>();
        var ordered = new TreeSet<>(offsets);
        if (!ordered.isEmpty()) {
            requireScheduleOffset(ordered.first());
        }
        var earlier = new OffsetScan(market, base, scheduleBound(base, false), false);
        for (int offset : ordered.headSet(0, false).descendingSet()) {
            dates.put(offset, requireScheduleResult(earlier.find(offset)));
        }
        if (ordered.contains(0)) {
            dates.put(0, base);
        }
        var later = new OffsetScan(market, base, scheduleBound(base, true), true);
        for (int offset : ordered.tailSet(0, false)) {
            requireScheduleOffset(offset);
            dates.put(offset, requireScheduleResult(later.find(offset)));
        }
        return new ScheduleOffsets(market.id(), Map.copyOf(dates));
    }

    /**
     * 从上一期锚点之后数交易日，已覆盖的锚点即使改为休市也可以继续计算。
     *
     * @param code     市场编码
     * @param previous 已处理的上一期锚点
     * @param interval 正数交易日间隔
     * @param until    最晚允许的锚点日期，为 {@code null} 时使用默认搜索上限
     * @return 下一期锚点，已到截止日期或完整覆盖至截止日期且不足一个间隔时返回 {@code null}
     */
    LocalDate nextRecurrenceBase(String code, LocalDate previous, int interval, LocalDate until) {
        requireDate(previous);
        requireScheduleOffset(interval);
        if (interval <= 0) {
            throw invalid("range");
        }
        if (until != null && !previous.isBefore(until)) {
            return null;
        }
        MarketItem market = requireMarket(code);
        requireDay(market, previous);
        return boundedOffset(market, previous, interval, until);
    }

    private static void requireScheduleOffset(int offset) {
        if (Math.abs((long) offset) > MAX_SCHEDULE_OFFSET) {
            throw invalid(LIMIT_ERROR);
        }
    }

    private LocalDate boundedOffset(MarketItem market, LocalDate date, int n, LocalDate until) {
        boolean forward = n > 0;
        LocalDate maximum = date.plusDays(forward ? MAX_SCHEDULE_SEARCH_DAYS : -MAX_SCHEDULE_SEARCH_DAYS);
        LocalDate domainEnd = forward ? MAX_DATE : MIN_DATE;
        LocalDate requestedEnd = until == null ? domainEnd : until;
        boolean bounded = forward ? maximum.isBefore(requestedEnd) : maximum.isAfter(requestedEnd);
        LocalDate result = scanOffset(market, date, n, bounded ? maximum : requestedEnd, true);
        return bounded || until == null ? requireScheduleResult(result) : result;
    }

    private static LocalDate scheduleBound(LocalDate base, boolean forward) {
        LocalDate maximum = base.plusDays(forward ? MAX_SCHEDULE_SEARCH_DAYS : -MAX_SCHEDULE_SEARCH_DAYS);
        LocalDate domainEnd = forward ? MAX_DATE : MIN_DATE;
        return beyond(maximum, domainEnd, forward) ? domainEnd : maximum;
    }

    private static LocalDate requireScheduleResult(LocalDate result) {
        if (result == null) {
            throw invalid(LIMIT_ERROR);
        }
        return result;
    }

    private LocalDate scanOffset(MarketItem market, LocalDate date, int n, LocalDate bound,
                                 boolean allowExhaustion) {
        var scan = new OffsetScan(market, date, bound, n > 0);
        LocalDate result = scan.find(n);
        if (result == null && !allowExhaustion) {
            throw coverage(market, scan.cursor);
        }
        return result;
    }

    private static boolean beyond(LocalDate date, LocalDate bound, boolean forward) {
        return forward ? date.isAfter(bound) : date.isBefore(bound);
    }

    private static LocalDate offsetWindowEnd(LocalDate date, LocalDate bound, boolean forward) {
        LocalDate end = date.plusDays(forward ? OFFSET_WINDOW - 1L : 1L - OFFSET_WINDOW);
        LocalDate domainEnd = forward ? MAX_DATE : MIN_DATE;
        if (beyond(end, domainEnd, forward)) {
            end = domainEnd;
        }
        return beyond(end, bound, forward) ? bound : end;
    }

    MarketItem requireMarket(String code) {
        return planner.requireMarkets(java.util.Collections.singletonList(code), false).getFirst();
    }

    StoredDay requireDay(MarketItem market, LocalDate date) {
        return repository.range(market.id(), date, date, true).stream().findFirst()
                .orElseThrow(() -> coverage(market, date));
    }
}
