package me.lendev.flow.common.mybatis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

/**
 * 对读查询的 ID 去重并限制每个 IN 的长度，结果按分块顺序拼接，块内排序由查询保证。
 */
public final class QueryBatches {
    private static final int SIZE = 500;

    private QueryBatches() {
    }

    public static <T> List<T> byId(Collection<Long> ids, Function<List<Long>, List<T>> query) {
        var keys = ids.stream().distinct().toList();
        var result = new ArrayList<T>();
        for (int from = 0; from < keys.size(); from += SIZE) {
            result.addAll(query.apply(keys.subList(from, Math.min(keys.size(), from + SIZE))));
        }
        return result;
    }
}
