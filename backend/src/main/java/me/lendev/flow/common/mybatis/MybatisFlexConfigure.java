package me.lendev.flow.common.mybatis;

import javax.sql.DataSource;

import com.mybatisflex.core.FlexConsts;
import com.mybatisflex.core.datasource.FlexDataSource;
import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DbTypeUtil;
import com.mybatisflex.spring.boot.MyBatisFlexCustomizer;
import com.mybatisflex.spring.boot.SqlSessionFactoryBeanCustomizer;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.IsolationLevelDataSourceAdapter;

/**
 * 配置 MyBatis-Flex Mapper 扫描和数据源启动校验。
 */
@Configuration
@MapperScan({"me.lendev.flow.pms.mapper", "me.lendev.flow.param.mapper",
        "me.lendev.flow.calendar.mapper", "me.lendev.flow.field.mapper",
        "me.lendev.flow.workbench.flow.mapper", "me.lendev.flow.workbench.todo.mapper",
        "me.lendev.flow.workbench.series.mapper", "me.lendev.flow.audit.query.mapper",
        "me.lendev.flow.audit.store.mapper", "me.lendev.flow.common.auth.mfa.mapper", "me.lendev.flow.policy.mapper",
        "me.lendev.flow.document.mapper", "me.lendev.flow.docgen.mapper", "me.lendev.flow.institution.mapper", "me.lendev.flow.mail.mapper", "me.lendev.flow.pms.notificationgroup.mapper",
        "me.lendev.flow.pms.inapp.mapper", "me.lendev.flow.pms.workflownotification.mapper", "me.lendev.flow.openapi.mapper",
        "me.lendev.flow.product.mapper"})
public class MybatisFlexConfigure {

    /**
     * 启动时校验数据库配置。
     *
     * <p>在 MyBatis-Flex 缓存 {@code null} 方言之前拒绝未解析的占位符，
     * 让配置缺失以明确的错误信息快速失败，而不是运行期出现难排查的 SQL 异常。</p>
     *
     * @param properties Spring Boot 数据源配置
     * @return MyBatis-Flex 定制器
     */
    @Bean
    public MyBatisFlexCustomizer validateDatabaseConfiguration(DataSourceProperties properties) {
        return config -> {
            String url = properties.getUrl();
            if (missing(url)) {
                throw new IllegalStateException("数据库地址未配置：请设置 backend/loc.env 的 DB_URL 或对应环境变量");
            }
            DbType type = url.startsWith("jdbc:") ? DbTypeUtil.parseDbType(url) : null;
            if (type == null) {
                throw new IllegalStateException("数据库地址无法识别：DB_URL 必须是有效的 jdbc: 连接地址");
            }
            if (type == DbType.MYSQL) {
                if (missing(properties.getUsername())) {
                    throw new IllegalStateException("MySQL 用户名未配置：请设置 DB_USERNAME");
                }
                if (missing(properties.getPassword())) {
                    throw new IllegalStateException("MySQL 密码未配置：请设置 DB_PASSWORD");
                }
            }
        };
    }

    /**
     * Flex 1.11.8 开启事务时仅登记事务 ID，实际连接在首条 SQL 前才从连接池取得。
     * 将 Spring 的隔离级别应用在 Flex 缓存连接之前，避免锁定读和快照读看到不同配置版本。
     * 没有声明隔离级别的事务沿用连接池默认值，连接归还时由 Hikari 恢复连接状态。
     */
    @Bean
    public SqlSessionFactoryBeanCustomizer mysqlTransactionIsolation(DataSource source, DataSourceProperties properties) {
        return factory -> {
            if (!missing(properties.getUrl()) && DbTypeUtil.parseDbType(properties.getUrl()) == DbType.MYSQL) {
                var adapter = new IsolationLevelDataSourceAdapter() {
                    @Override
                    protected Boolean getCurrentReadOnlyFlag() {
                        // 本次仅落实隔离级别，保留原有只读提示的语义。
                        return null;
                    }
                };
                adapter.setTargetDataSource(source);
                factory.setDataSource(new FlexDataSource(FlexConsts.NAME, adapter, DbType.MYSQL, false));
            }
        };
    }

    // 值为空或仍包含 "${" 说明环境变量未注入、占位符未被解析，视为缺失
    private static boolean missing(String value) {
        return value == null || value.isBlank() || value.contains("${");
    }
}

