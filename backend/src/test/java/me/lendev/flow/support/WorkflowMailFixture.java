package me.lendev.flow.support;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 在当前测试库配置待办邮件模板，供投递登记和队列测试共用。
 */
public record WorkflowMailFixture(long account, long template, String code) {

    public static WorkflowMailFixture enableTaskMail(JdbcTemplate jdbc) {
        String mailCode = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO sys_mail_account (code,name,provider,mailboxAddress,configJson,credentialCiphertext,
                    createdBy,createdAt,updatedBy,updatedAt)
                VALUES (?, 'Sender','GRAPH','send@example.com','{}','encrypted',1,CURRENT_TIMESTAMP,1,CURRENT_TIMESTAMP)
                """, mailCode);
        long account = jdbc.queryForObject("SELECT id FROM sys_mail_account WHERE code=?", Long.class, mailCode);
        jdbc.update("""
                INSERT INTO sys_mail_template (code,name,accountId,subjectTemplate,bodyTemplate,
                    createdBy,createdAt,updatedBy,updatedAt)
                VALUES (?, 'Notice',?,'Subject','Body',1,CURRENT_TIMESTAMP,1,CURRENT_TIMESTAMP)
                """, mailCode, account);
        long template = jdbc.queryForObject("SELECT id FROM sys_mail_template WHERE code=?", Long.class, mailCode);
        jdbc.update("UPDATE sys_notification_scene SET mail_template_id=? WHERE scene_code='workflow.task.assigned'", template);
        return new WorkflowMailFixture(account, template, mailCode);
    }
}
