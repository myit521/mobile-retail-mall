package com.sky.performance;

import com.sky.context.BaseContext;
import com.sky.dto.OrdersSubmitDTO;
import com.sky.dto.ShoppingCartDTO;
import com.sky.order.api.OrderApplicationService;
import com.sky.order.internal.messaging.OrderEventPublisher;
import com.sky.product.api.ShoppingCartService;
import com.sky.product.api.SkuCatalog;
import com.sky.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.server.standard.ServerEndpointExporter;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = "sky.outbox.enabled=false")
@ActiveProfiles("test")
class PerformanceSeedIT extends IntegrationTestBase {
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired SkuCatalog catalog;
    @Autowired ShoppingCartService cart;
    @Autowired OrderApplicationService orders;
    @MockBean OrderEventPublisher events;
    @MockBean ServerEndpointExporter serverEndpointExporter;
    private final List<String> runs = new ArrayList<>();

    @org.junit.jupiter.api.AfterEach
    void removeRunOwnedFixtures() {
        for (String run : runs) {
            String owner = "perf-"+run+"-%";
            jdbc.update("DELETE d FROM order_detail d JOIN orders o ON o.id=d.order_id JOIN user u ON u.id=o.user_id WHERE u.openid LIKE ?",owner);
            jdbc.update("DELETE s FROM stock_operation s JOIN orders o ON o.id=s.order_id JOIN user u ON u.id=o.user_id WHERE u.openid LIKE ?",owner);
            jdbc.update("DELETE o FROM orders o JOIN user u ON u.id=o.user_id WHERE u.openid LIKE ?",owner);
            jdbc.update("DELETE c FROM shopping_cart c JOIN user u ON u.id=c.user_id WHERE u.openid LIKE ?",owner);
            jdbc.update("DELETE l FROM stock_log l JOIN product p ON p.id=l.product_id WHERE p.name=? AND p.model=?","PERF-PRODUCT-"+run,run);
            jdbc.update("DELETE s FROM product_sku s JOIN product p ON p.id=s.product_id WHERE p.name=? AND p.model=?","PERF-PRODUCT-"+run,run);
            jdbc.update("DELETE FROM product WHERE name=? AND model=?","PERF-PRODUCT-"+run,run);
            jdbc.update("DELETE FROM category WHERE name=?","PERF-"+run);
            jdbc.update("DELETE FROM user WHERE openid LIKE ?",owner);
        }
    }

    @Test
    void seedRerunCreatesOnePurchasableDefaultSku() throws Exception {
        String run = "it" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        assertThat(run).matches("[a-zA-Z0-9-]{1,32}");
        List<List<Object>> output = seed(run);
        assertOutput(output);
        long user = ((Number) output.get(1).get(2)).longValue();
        long product = ((Number) output.get(1).get(4)).longValue();
        var initial = catalog.resolveForPurchase(product, null);
        jdbc.update("UPDATE product_sku SET stock=3, price=2.00, enabled=0 WHERE id=?", initial.getId());
        jdbc.update("UPDATE product SET stock=3, price=2.00 WHERE id=?", product);
        output = seed(run); assertOutput(output);
        var sku = catalog.resolveForPurchase(product, null);
        assertThat(sku.getId()).isEqualTo(initial.getId());
        assertThat(sku.getPrice()).isEqualByComparingTo("1.00");
        assertThat(sku.getStock()).isEqualTo(1000000);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_sku WHERE product_id=? AND is_default=1 AND enabled=1", Integer.class, product)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT SUM(stock) FROM product_sku WHERE product_id=?", Integer.class, product)).isEqualTo(1000000);
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?", Integer.class, product)).isEqualTo(1000000);
        BaseContext.setCurrentId(user);
        try {
            ShoppingCartDTO add = new ShoppingCartDTO(); add.setProductId(product); cart.add(add);
            assertThat(jdbc.queryForObject("SELECT sku_id FROM shopping_cart WHERE user_id=?", Long.class,user)).isEqualTo(sku.getId());
            OrdersSubmitDTO request = new OrdersSubmitDTO(); request.setAmount(BigDecimal.ONE); request.setPayMethod(1);
            request.setRemark("PERF:"+run+":smoke");
            assertThat(orders.submit(request).getOrderAmount()).isEqualByComparingTo("1.00");
            assertThat(jdbc.queryForMap("SELECT d.sku_id,d.amount,d.number FROM order_detail d JOIN orders o ON o.id=d.order_id WHERE o.user_id=?",user))
                    .containsEntry("sku_id",sku.getId()).containsEntry("amount",new BigDecimal("1.00")).containsEntry("number",1);
            assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,product)).isEqualTo(999999);
            assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=?",Integer.class,sku.getId())).isEqualTo(999999);
        } finally { BaseContext.clear(); }
    }

    private void assertOutput(List<List<Object>> rows) {
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0)).hasSize(4);
        assertThat(rows.get(0).get(0)).isEqualTo("VALIDATION");
        for(int i=1;i<4;i++) assertThat(((Number)rows.get(0).get(i)).intValue()).isEqualTo(i==3 ? 2 : 1);
        for(int i=1;i<3;i++) { assertThat(rows.get(i)).hasSize(5); assertThat(rows.get(i).get(0)).isEqualTo("WORKER"); }
    }

    private List<List<Object>> seed(String run) throws Exception {
        if (!runs.contains(run)) runs.add(run);
        Path script=Path.of("../performance/dataset/seed.sql");
        if(!Files.exists(script)) script=Path.of("sky-take-out/performance/dataset/seed.sql");
        List<List<Object>> output=new ArrayList<>();
        try(Connection connection=dataSource.getConnection(); Statement statement=connection.createStatement()) {
            statement.execute("SET @PERF_RUN_ID='"+run+"'"); statement.execute("SET @PERF_USERS=2");
            String sql=Files.readString(script).replaceAll("(?m)^--.*$", "");
            for(String command:sql.split(";")) {
                if(command.isBlank()) continue;
                if(statement.execute(command)) try(ResultSet rows=statement.getResultSet()) {
                    while(rows.next()) {
                        List<Object> values=new ArrayList<>();
                        for(int i=1;i<=rows.getMetaData().getColumnCount();i++) values.add(rows.getObject(i));
                        output.add(values);
                    }
                }
            }
        }
        return output;
    }
}
