package me.lendev.flow.workbench.todo.mapper;

import lombok.Getter;
import lombok.Setter;

/**
 * 待办人员查询返回的用户 ID 与展示名。
 */
@Getter
@Setter
final class TodoPersonRow {

    private int id;
    private String name;
}
