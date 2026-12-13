package me.lendev.flow.common.exception;

/**
 * 编辑快照已过期，写入事务必须回滚。
 */
public class EditRevisionConflictException extends RuntimeException {
    public EditRevisionConflictException() {
        super("error.edit-revision.conflict");
    }
}
