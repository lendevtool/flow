package me.lendev.flow.calendar;

import static me.lendev.flow.calendar.TradingCalendarModels.*;
import static me.lendev.flow.calendar.TradingCalendarRepository.compact;
import static me.lendev.flow.common.response.BizResponseCode.TRADING_CALENDAR_COVERAGE_MISSING;

import java.time.LocalDate;
import java.time.Year;
import java.util.List;
import java.util.Map;
import java.util.Set;

import cn.dev33.satoken.stp.StpUtil;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditOperation;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.audit.Audited;
import me.lendev.flow.calendar.TradingCalendarRepository.MarketItem;
import me.lendev.flow.calendar.TradingCalendarRepository.StoredDay;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.exception.BizException;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 按市场管理日历覆盖与交易状态，确认写入在同一事务内重建预览、检查令牌并审计。
 */
@Service
@Slf4j
public class TradingCalendarService {
    static final int MIN_YEAR = 1000;
    static final int MAX_YEAR = 9999;
    static final LocalDate MIN_DATE = LocalDate.of(MIN_YEAR, 1, 1);
    static final LocalDate MAX_DATE = LocalDate.of(MAX_YEAR, 12, 31);
    public static final int MAX_SCHEDULE_OFFSET = 366;
    static final String LIMIT_ERROR = "limit";
    private final TradingCalendarRepository repository;
    private final TradingCalendarPlanner tradingCalendarPlanner;
    private final TradingDayOffsets tradingDayOffsets;

    /**
     * 装配交易日偏移计算和日历变更预览。
     */
    public TradingCalendarService(TradingCalendarRepository repository, MessageSource messages) {
        this.repository = repository;
        this.tradingCalendarPlanner = new TradingCalendarPlanner(repository, messages);
        this.tradingDayOffsets = new TradingDayOffsets(repository, tradingCalendarPlanner);
    }

    /**
     * 列出可用市场。
     */
    public List<Market> markets() {
        return repository.markets().stream().map(MarketItem::market).toList();
    }

    /**
     * 返回指定年份已配置的记录，未覆盖日期不补齐。
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Day> year(int year, List<String> marketCodes) {
        Year calendarYear = yearOf(year);
        return requireMarkets(marketCodes, false).stream().flatMap(market ->
                repository.range(market.id(), calendarYear.atDay(1), calendarYear.atMonth(12).atEndOfMonth(), true)
                        .stream().map(row -> day(market, row))).toList();
    }

    /**
     * 查询指定市场的日期状态；未覆盖的日期返回业务错误。
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Day status(String code, LocalDate date) {
        requireDate(date);
        var market = tradingDayOffsets.requireMarket(code);
        return day(market, tradingDayOffsets.requireDay(market, date));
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
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Offset offset(String code, LocalDate date, int n) {
        return tradingDayOffsets.offset(code, date, n);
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
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            noRollbackFor = {BadRequestException.class, BizException.class})
    public ScheduleOffsets scheduleOffsets(String code, LocalDate base, Set<Integer> offsets) {
        return tradingDayOffsets.scheduleOffsets(code, base, offsets);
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
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            noRollbackFor = {BadRequestException.class, BizException.class})
    public LocalDate nextRecurrenceBase(String code, LocalDate previous, int interval, LocalDate until) {
        return tradingDayOffsets.nextRecurrenceBase(code, previous, interval, until);
    }

    /**
     * 给出市场标识以及同一快照下计算的各个偏移日期。
     */
    public record ScheduleOffsets(long marketItemId, Map<Integer, LocalDate> dates) {
    }

    /**
     * 预览按周一至周五为交易日补齐指定年度覆盖，供确认时校验计划是否过期。
     *
     * @param request 初始化年份和市场范围
     * @return 新增、变更和未变更数量以及确认指纹
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Preview previewInitialize(Initialize request) {
        return tradingCalendarPlanner.initializePlan(request, false).preview();
    }

    /**
     * 只写入缺失的日期；已配置日期（含例外和补班）保持原样。
     *
     * @param request 初始化范围和预览返回的确认指纹
     * @return 加锁重建后的写入计划
     * @throws TradingCalendarConflictException 当前计划与预览不一致
     */
    @Audited(AuditOperation.TRADING_CALENDAR_INITIALIZE)
    @Transactional(rollbackFor = Exception.class)
    public TradingCalendarPlan applyInitialize(Initialize request) {
        return apply(Source.INIT, tradingCalendarPlanner.initializePlan(request, true), request.fingerprint());
    }

    /**
     * 预览手工设置的影响，包括日期范围内的交易状态与节假日变更。
     *
     * @param request 市场、日期和变更方式
     * @return 变更统计和确认指纹
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Preview previewBatch(Batch request) {
        return tradingCalendarPlanner.batchPlan(request, false).preview();
    }

    /**
     * 确认批量修改或单日设置；已存在日期的备注不受手工设置影响。
     *
     * @param request 批量设置内容和预览返回的确认指纹
     * @return 加锁重建后的写入计划
     * @throws TradingCalendarConflictException 当前计划与预览不一致
     */
    @Audited(AuditOperation.TRADING_CALENDAR_BATCH)
    @Transactional(rollbackFor = Exception.class)
    public TradingCalendarPlan applyBatch(Batch request) {
        return apply(Source.MANUAL, tradingCalendarPlanner.batchPlan(request, true), request.fingerprint());
    }

    /**
     * 校验已解析的表格并生成导入预览，存在行错误时不生成确认指纹。
     *
     * @param parsed 在事务外解析出的表格记录与行错误
     * @return 导入统计、行错误及可用的确认指纹
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Preview previewImport(TradingCalendarExcel.Parsed parsed) {
        return tradingCalendarPlanner.importPlan(parsed, false).preview();
    }

    /**
     * 导入已在事务外解析的表格；任何错误行都阻止整批写入。
     *
     * @param parsed      表格记录和解析错误
     * @param fingerprint 预览时返回的确认指纹
     * @return 加锁重建后的写入计划
     * @throws BadRequestException              存在错误行或缺少确认指纹
     * @throws TradingCalendarConflictException 当前计划与预览不一致
     */
    @Audited(AuditOperation.TRADING_CALENDAR_IMPORT)
    @Transactional(rollbackFor = Exception.class)
    public TradingCalendarPlan applyImport(TradingCalendarExcel.Parsed parsed, String fingerprint) {
        TradingCalendarPlan plan = tradingCalendarPlanner.importPlan(parsed, true);
        if (!plan.preview().errors().isEmpty()) {
            log.info("交易日历导入确认被拒绝，requestId={} rowCount={} issueCount={}",
                    AuditParticipants.currentRequestId(), parsed.rows().size(), plan.preview().errors().size());
            throw invalid("import-rejected");
        }
        return apply(Source.EXCEL, plan, fingerprint);
    }

    private TradingCalendarPlan apply(Source source, TradingCalendarPlan plan, String fingerprint) {
        var preview = plan.preview();
        if (fingerprint == null || fingerprint.isBlank()) {
            throw invalid("preview-required");
        }
        if (!fingerprint.equals(preview.fingerprint())) {
            log.info("交易日历预览已过期，requestId={} source={} targetCount={}",
                    AuditParticipants.currentRequestId(), source, plan.deltas().size());
            throw new TradingCalendarConflictException();
        }
        if (preview.added() + preview.changed() > 0) {
            repository.apply(plan.deltas(), StpUtil.getLoginIdAsLong());
        }
        log.info("交易日历确认处理完成，requestId={} source={} added={} changed={} unchanged={}",
                AuditParticipants.currentRequestId(), source, preview.added(), preview.changed(), preview.unchanged());
        return plan;
    }

    List<MarketItem> requireMarkets(List<String> codes, boolean lock) {
        return tradingCalendarPlanner.requireMarkets(codes, lock);
    }

    static Day day(MarketItem market, StoredDay row) {
        return new Day(market.market().code(), row.date(), compact(row.date()), row.values().trading(),
                row.values().holiday(), row.values().source(), row.values().remark());
    }

    static Year yearOf(int year) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw invalid("year");
        }
        return Year.of(year);
    }

    static void requireDate(LocalDate date) {
        if (date == null || date.isBefore(MIN_DATE) || date.isAfter(MAX_DATE)) {
            throw invalid("date");
        }
    }

    static BizException coverage(MarketItem market, LocalDate missingDate) {
        return BizException.localized(TRADING_CALENDAR_COVERAGE_MISSING, "error.12001", market.market().code(), missingDate);
    }

    static BadRequestException invalid(String key, Object... arguments) {
        return BadRequestException.localized("error.trading-calendar." + key, arguments);
    }
}
