package me.lendev.flow.calendar;

import static me.lendev.flow.calendar.TradingCalendarModels.*;
import static me.lendev.flow.calendar.TradingCalendarService.*;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Year;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.calendar.TradingCalendarRepository.Delta;
import me.lendev.flow.calendar.TradingCalendarRepository.MarketItem;
import me.lendev.flow.calendar.TradingCalendarRepository.StoredDay;
import me.lendev.flow.calendar.TradingCalendarRepository.Values;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

/**
 * 构造初始化、批量维护和导入的差异计划，供预览及锁定后复核共用。
 */
@RequiredArgsConstructor
class TradingCalendarPlanner {
    private final TradingCalendarRepository repository;
    private final MessageSource messages;

    private static final int MAX_MARKETS = 32;
    private static final int MAX_DATES = 3660;
    private static final int MAX_PAIRS = 10_000;

    TradingCalendarPlan initializePlan(Initialize request, boolean lock) {
        Year year = yearOf(request.year());
        List<LocalDate> dates = year.atDay(1).datesUntil(year.atDay(year.length()).plusDays(1)).toList();
        return plan(Source.INIT, forMarkets(requireMarkets(request.marketCodes(), lock), dates,
                date -> new Values(date.getDayOfWeek().compareTo(DayOfWeek.FRIDAY) <= 0,
                        null, Source.INIT, null)), lock, HolidayMode.KEEP);
    }

    TradingCalendarPlan batchPlan(Batch request, boolean lock) {
        List<LocalDate> dates = batchDates(request);
        HolidayMode holidayMode = request.holidayMode() == null ? HolidayMode.KEEP : request.holidayMode();
        String holiday = request.holidayName() == null ? null : request.holidayName().strip();
        if (holidayMode == HolidayMode.SET && (holiday == null || holiday.isEmpty() || holiday.length() > 100)) {
            throw invalid("holiday");
        }
        if (request.isTradingDay() == null) {
            throw invalid("status");
        }
        return plan(Source.MANUAL, forMarkets(requireMarkets(request.marketCodes(), lock), dates,
                date -> new Values(request.isTradingDay(), holiday, Source.MANUAL, null)), lock, holidayMode);
    }

    TradingCalendarPlan importPlan(TradingCalendarExcel.Parsed parsed, boolean lock) {
        List<Issue> issues = new ArrayList<>();
        parsed.errors().forEach(issue -> issues.add(new Issue(issue.row(), issue.message())));
        if (parsed.rows().isEmpty() && issues.isEmpty()) {
            issues.add(new Issue(0, localized("empty")));
        }
        if (parsed.rows().size() > MAX_PAIRS) {
            return TradingCalendarPlan.invalid(List.of(new Issue(0, localized(LIMIT_ERROR))));
        }
        if (parsed.rows().isEmpty()) {
            return TradingCalendarPlan.invalid(issues);
        }
        Map<String, MarketItem> markets = marketIndex(lock);
        Map<Long, MarketTargets> targets = new TreeMap<>();
        for (var row : parsed.rows()) {
            addImportRow(markets, targets, issues, row);
        }
        return plan(Source.EXCEL, List.copyOf(targets.values()), lock, HolidayMode.KEEP).withIssues(issues);
    }

    private void addImportRow(Map<String, MarketItem> markets, Map<Long, MarketTargets> targets,
                              List<Issue> issues, TradingCalendarExcel.Row row) {
        MarketItem market = markets.get(normalizedCode(row.marketCode()));
        if (market == null) {
            issues.add(new Issue(row.row(), localized("market", row.marketCode())));
            return;
        }
        var target = targets.computeIfAbsent(market.id(), ignored -> new MarketTargets(market, new TreeMap<>()));
        if (target.dates().putIfAbsent(row.date(),
                new Values(row.isTradingDay(), row.holidayName(), Source.EXCEL, row.remark())) != null) {
            issues.add(new Issue(row.row(), localized("duplicate")));
        }
    }

    private TradingCalendarPlan plan(Source source, List<MarketTargets> targets, boolean lock, HolidayMode holidayMode) {
        List<Delta> deltas = new ArrayList<>();
        for (MarketTargets target : targets) {
            Map<LocalDate, StoredDay> existing = new LinkedHashMap<>();
            repository.selected(target.market().id(), List.copyOf(target.dates().keySet()), lock)
                    .forEach(row -> existing.put(row.date(), row));
            target.dates().forEach((date, wanted) -> {
                StoredDay before = existing.get(date);
                deltas.add(new Delta(target.market(), date, before, resolve(before, wanted, holidayMode)));
            });
        }
        return TradingCalendarPlan.of(source, deltas);
    }

    private static Values resolve(StoredDay before, Values wanted, HolidayMode holidayMode) {
        Values old = before == null ? null : before.values();
        return switch (wanted.source()) {
            case INIT -> old == null ? wanted : old;
            case EXCEL -> preserveSourceIfUnchanged(old, wanted);
            case MANUAL -> {
                String holiday = switch (holidayMode) {
                    case KEEP -> old == null ? null : old.holiday();
                    case SET -> wanted.holiday();
                    case CLEAR -> null;
                };
                yield preserveSourceIfUnchanged(old, new Values(wanted.trading(), holiday, Source.MANUAL,
                        old == null ? null : old.remark()));
            }
        };
    }

    private static Values preserveSourceIfUnchanged(Values before, Values wanted) {
        return before != null && before.trading() == wanted.trading()
                && Objects.equals(before.holiday(), wanted.holiday()) && Objects.equals(before.remark(), wanted.remark())
                ? before : wanted;
    }

    private static List<MarketTargets> forMarkets(List<MarketItem> markets, List<LocalDate> dates,
                                                  java.util.function.Function<LocalDate, Values> values) {
        if ((long) markets.size() * dates.size() > MAX_PAIRS) {
            throw invalid(LIMIT_ERROR);
        }
        Map<LocalDate, Values> byDate = new LinkedHashMap<>();
        dates.forEach(date -> byDate.put(date, values.apply(date)));
        return markets.stream().map(market -> new MarketTargets(market, byDate)).toList();
    }

    private static List<LocalDate> batchDates(Batch request) {
        var dates = new TreeSet<LocalDate>();
        if (request.dates() != null) {
            request.dates().forEach(date -> {
                requireDate(date);
                dates.add(date);
            });
        }
        if (request.startDate() != null || request.endDate() != null) {
            requireDate(request.startDate());
            requireDate(request.endDate());
            long distance = ChronoUnit.DAYS.between(request.startDate(), request.endDate());
            if (distance < 0) {
                throw invalid("range");
            }
            if (distance >= MAX_DATES) {
                throw invalid(LIMIT_ERROR);
            }
            request.startDate().datesUntil(request.endDate().plusDays(1)).forEach(dates::add);
        }
        if (dates.isEmpty()) {
            throw invalid("empty");
        }
        if (dates.size() > MAX_DATES) {
            throw invalid(LIMIT_ERROR);
        }
        return List.copyOf(dates);
    }

    private Map<String, MarketItem> marketIndex(boolean lock) {
        Map<String, MarketItem> result = new LinkedHashMap<>();
        var items = lock ? repository.lockMarkets() : repository.markets();
        items.forEach(item -> result.put(normalizedCode(item.market().code()), item));
        return result;
    }

    List<MarketItem> requireMarkets(List<String> codes, boolean lock) {
        if (codes == null || codes.isEmpty() || codes.size() > MAX_MARKETS) {
            throw invalid("market-selection");
        }
        var markets = marketIndex(lock);
        var selected = new TreeMap<Long, MarketItem>();
        for (String code : codes) {
            MarketItem market = markets.get(normalizedCode(code));
            if (market == null) {
                throw invalid("market", code);
            }
            selected.put(market.id(), market);
        }
        return List.copyOf(selected.values());
    }

    private static String normalizedCode(String code) {
        return code == null ? "" : code.strip().toUpperCase(Locale.ROOT);
    }

    private String localized(String key, Object... arguments) {
        return messages.getMessage("error.trading-calendar." + key, arguments, LocaleContextHolder.getLocale());
    }

    private record MarketTargets(MarketItem market, Map<LocalDate, Values> dates) {
    }
}
