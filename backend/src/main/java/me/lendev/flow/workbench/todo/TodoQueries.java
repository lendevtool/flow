package me.lendev.flow.workbench.todo;

import static me.lendev.flow.workbench.todo.TodoModels.*;
import static me.lendev.flow.workbench.todo.TodoService.*;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.WorkbenchLinks;
import org.springframework.stereotype.Component;

/**
 * 待办可见性、月历和统计查询，批量加载个人维度及业务来源展示信息。
 */
@Component
@RequiredArgsConstructor
class TodoQueries {
    private final TodoRepository repository;
    private final TodoMutations mutations;
    private final TodoSchedule schedule;
    private final TodoPersonalDimensions personal;
    private final TodoPublicDimensions publicDimensions;
    private final List<TodoBusinessSource> businessSources;

    /**
     * 分页查询待办并附带各范围计数与个人标记。
     *
     * @param query  筛选与分页条件
     * @param viewer 当前登录人 ID，用于可见性与个人标记
     * @return 当前页记录、当前范围总数及全部范围计数
     */
    TodoPage list(TodoQuery query, int viewer) {
        LocalDate today = schedule.today();
        var textSlots = textSlots(query, definitionsForFilters(query, viewer));
        var counts = repository.counts(query, viewer, today, textSlots);
        var records = decorate(repository.page(query, viewer, today, textSlots), viewer);
        return new TodoPage(records, counts.get(query.scope()), counts);
    }

    /**
     * 日历视图查询，日期区间必须完整且跨度小于 42 天。
     *
     * @throws BadRequestException 区间缺失或跨度超限
     */
    List<CalendarTodo> calendar(TodoQuery query, int viewer) {
        if (query.from() == null || query.to() == null || ChronoUnit.DAYS.between(query.from(), query.to()) >= 42) {
            throw BadRequestException.localized("error.todo.calendar-range");
        }
        var textSlots = textSlots(query, definitionsForFilters(query, viewer));
        return repository.calendar(query, viewer, schedule.today(), textSlots);
    }

    /**
     * 按公共或个人维度槽位分组统计，按总数倒序返回。
     *
     * @param groupBy 形如 public:1 或 personal:2 的分组标识
     * @throws BadRequestException 分组标识不合法
     */
    List<Statistic> statistics(TodoQuery query, String groupBy, int viewer) {
        if (groupBy == null || !groupBy.matches("(public|personal):[1-5]")) {
            throw BadRequestException.localized("error.todo.query");
        }
        boolean privateGroup = groupBy.startsWith("personal");
        int slot = Character.digit(groupBy.charAt(groupBy.length() - 1), 10);
        var personalDefinitions = privateGroup ? personal.list(viewer) : definitionsForFilters(query, viewer);
        Map<String, String> names = privateGroup
                ? personalDefinitions.stream().filter(item -> item.slot() == slot).findFirst()
                .map(item -> item.options().stream().collect(Collectors.toMap(
                        PersonalOption::key, PersonalOption::name)))
                .orElseGet(Map::of)
                : publicDimensions.list().stream().filter(item -> item.slot() == slot).findFirst()
                .map(item -> item.options().stream().collect(java.util.stream.Collectors.toMap(
                        option -> Long.toString(option.id()), TodoPublicDimensions.Option::name)))
                .orElseGet(Map::of);
        return repository.statistics(query, viewer, schedule.today(), privateGroup, slot,
                        textSlots(query, personalDefinitions)).stream()
                .map(row -> new Statistic(row.key(), row.key() == null ? "未填写" : names.getOrDefault(row.key(), row.key()),
                        row.total(), row.open(), row.done(), row.overdue()))
                .sorted(Comparator.comparingLong(Statistic::total).reversed().thenComparing(Statistic::name)).toList();
    }

    Set<Long> visibleIds(List<Long> ids, int viewer) {
        return repository.visibleIds(ids, viewer);
    }

    /**
     * 查询待办详情，附带个人标记、可用操作与业务跳转链接。
     *
     * @throws TodoNotFoundException 待办不存在或当前人不是负责人/发起人
     */
    Todo detail(long id, int viewer) {
        var todo = mutations.get(id);
        requireVisible(todo, viewer);
        var tags = personal.values(viewer, List.of(id)).getOrDefault(id, Map.of());
        return decorate(todo, tags, viewer, true);
    }

    /**
     * 校验负责人仍为有效账号并取得姓名快照。
     */
    Person requireActiveUser(int id) {
        return mutations.activeUser(id);
    }

    /**
     * 取得已存在账号的姓名快照。
     */
    Person requireUser(int id) {
        return repository.person(id, false, false).orElseThrow(TodoNotFoundException::new);
    }

    List<Person> assignees() {
        return repository.people();
    }

    Todo withCurrentViewer(Todo todo, int viewer) {
        return decorate(List.of(todo), viewer).getFirst();
    }

    private List<PersonalDimension> definitionsForFilters(TodoQuery query, int viewer) {
        return query.personalFilters().isEmpty() ? List.of() : personal.list(viewer);
    }

    private static Set<Integer> textSlots(TodoQuery query, List<PersonalDimension> definitions) {
        return definitions.stream().filter(field -> field.options().isEmpty()
                        && query.personalFilters().containsKey(field.slot()))
                .map(PersonalDimension::slot).collect(Collectors.toSet());
    }

    private List<Todo> decorate(List<Todo> todos, int viewer) {
        var tags = personal.values(viewer, todos.stream().map(Todo::id).toList());
        return todos.stream().map(todo -> decorate(todo, tags.getOrDefault(todo.id(), Map.of()), viewer, false))
                .toList();
    }

    private Todo decorate(Todo todo, Map<Integer, String> tags, int viewer, boolean includeLink) {
        var registration = businessSources.stream().filter(item -> item.module().equals(todo.sourceModule()))
                .findFirst().orElse(null);
        String label = registration == null ? todo.sourceModule() : registration.displayName();
        String url = null;
        if (includeLink && isRoleWorkflow(todo)) {
            url = WorkbenchLinks.task(todo.businessId(), todo.id());
        }
        if (includeLink && registration != null) {
            var source = new Source(todo.sourceModule(), todo.businessType(), todo.businessId(), todo.ownerUserId());
            String path = registration.openPath(source, viewer);
            if (path != null && path.startsWith("/") && !path.startsWith("//") && path.indexOf('\\') < 0
                    && path.codePoints().noneMatch(Character::isISOControl)) {
                url = path;
            }
        }
        return todo.forViewer(tags, allowed(todo, viewer), label, url);
    }
}
