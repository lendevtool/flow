package me.lendev.flow.product;

import java.util.List;

import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.jdbc.Sql;

/** 从草稿发布真实流程模板，不在 SQL 中复制流程引擎的内部快照。 */
@Sql("/db/fixture/product/configuration.sql")
public abstract class ProductConfigurationFixture extends ApiTestBase {
    protected static final String PASSWORD = "PclUat!2026";

    @Override
    protected List<String> fixtureLoginAccounts() {
        return List.of(ADMIN, "pcl_config", "pcl_operator", "pcl_qa", "pcl_finance", "pcl_owner", "pcl_viewer", "pcl_denied");
    }

    @BeforeEach
    void publishConfiguration() throws Exception {
        var manager = login("pcl_config", PASSWORD);
        data(postJson("/workbench/product-lifecycle-definitions/1/publish", manager, map("version", 0)));
    }
}
