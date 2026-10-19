package com.sky.order;

import com.sky.context.BaseContext;
import com.sky.entity.Orders;
import com.sky.exception.BaseException;
import com.sky.inventory.internal.application.StockServiceImpl;
import com.sky.inventory.internal.persistence.InventoryProductMapper;
import com.sky.inventory.internal.persistence.InventorySkuMapper;
import com.sky.exception.OrderBusinessException;
import com.sky.inventory.api.InventoryService;
import com.sky.order.internal.application.OrderServiceImpl;
import com.sky.order.internal.persistence.OrderDetailMapper;
import com.sky.order.internal.persistence.OrderMapper;
import com.sky.payment.internal.refund.RefundRequestMapper;
import com.sky.payment.internal.refund.RefundService;
import com.sky.support.IntegrationTestBase;
import com.sky.utils.WeChatPayUtil;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderConditionalUpdateIT extends IntegrationTestBase {
    private OrderMapper mapper;
    private RefundRequestMapper refunds;
    private OrderDetailMapper details;
    private InventoryService realInventory;
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM refund_request WHERE order_id IN (90001, 90002)");
        jdbc.update("DELETE FROM orders WHERE id IN (90001, 90002)");
        jdbc.update("INSERT INTO orders (id, number, status, user_id, order_time, pay_status, amount) "
                + "VALUES (90001, 'transition-race', 2, 10, NOW(), 1, 12.50), "
                + "(90002, 'foreign-owner', 2, 11, NOW(), 1, 12.50)");
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(RefundRequestMapper.class);
        configuration.addMapper(InventoryProductMapper.class);
        configuration.addMapper(InventorySkuMapper.class);
        factory.setConfiguration(configuration);
        factory.setMapperLocations(new ClassPathResource("mapper/OrderMapper.xml"),
                new ClassPathResource("mapper/OrderDetailMapper.xml"),
                new ClassPathResource("mapper/StockLogMapper.xml"));
        SqlSessionFactory sessionFactory = factory.getObject();
        mapper = new SqlSessionTemplate(sessionFactory).getMapper(OrderMapper.class);
        refunds = new SqlSessionTemplate(sessionFactory).getMapper(RefundRequestMapper.class);
        SqlSessionTemplate session = new SqlSessionTemplate(sessionFactory);
        details = session.getMapper(OrderDetailMapper.class);
        var stock = new StockServiceImpl();
        ReflectionTestUtils.setField(stock, "productMapper", session.getMapper(InventoryProductMapper.class));
        ReflectionTestUtils.setField(stock, "skuMapper", session.getMapper(InventorySkuMapper.class));
        ReflectionTestUtils.setField(stock, "stockLogMapper", session.getMapper(com.sky.inventory.internal.persistence.StockLogMapper.class));
        realInventory = stock;
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transaction.setTimeout(20);
    }

    @Test
    void twoSynchronizedCancelTransactionsHaveOneWinnerAndIdempotentLoser() throws Exception {
        CyclicBarrier bothReadPending = new CyclicBarrier(2);
        List<Integer> affectedRows = new CopyOnWriteArrayList<>();
        OrderMapper racingMapper = mock(OrderMapper.class, delegatesTo(mapper));
        doAnswer(invocation -> {
            Orders order = mapper.selectByIdAndUserId(90001L, 10L);
            bothReadPending.await(10, TimeUnit.SECONDS);
            return order;
        }).when(racingMapper).selectByIdAndUserId(90001L, 10L);
        doAnswer(invocation -> {
            int changed = mapper.transition(invocation.getArgument(0), invocation.getArgument(1),
                    invocation.getArgument(2), invocation.getArgument(3), invocation.getArgument(4));
            affectedRows.add(changed);
            return changed;
        }).when(racingMapper).transition(eq(90001L), eq(10L), eq(2), eq(6), any());
        InventoryService inventory = mock(InventoryService.class);
        WeChatPayUtil payment = mock(WeChatPayUtil.class);
        doAnswer(invocation -> {
            return "{\"out_refund_no\":\"R90001\",\"out_trade_no\":\"transition-race\",\"status\":\"PROCESSING\"}";
        }).when(payment).refund(eq("transition-race"), eq("R90001"), any(), any());
        OrderServiceImpl service = service(racingMapper, inventory, payment);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(() -> cancel(service));
            Future<Integer> second = executor.submit(() -> cancel(service));
            assertThat(first.get(25, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(second.get(25, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(affectedRows).containsExactlyInAnyOrder(1, 0);
        Orders cancelled = mapper.selectbyId(90001L);
        assertThat(cancelled.getStatus()).isEqualTo(6);
        assertThat(cancelled.getPayStatus()).isEqualTo(1);
        assertThat(cancelled.getCancelTime()).isNotNull();
        assertThat(cancelled.getCancelReason()).isEqualTo("用户取消订单");
        assertThat(jdbc.queryForObject("SELECT status FROM refund_request WHERE order_id=90001", String.class)).isEqualTo("PROCESSING");
        verify(payment, times(1)).refund(eq("transition-race"), eq("R90001"), any(), any());
        verify(inventory, times(1)).returnStock(eq(90001L), anyList());
        verify(racingMapper, times(1)).selectForUpdate(90001L, 10L);
    }

    @Test
    void foreignOwnedOrderCannotChangeOrBeReportedAsIdempotent() {
        LocalDateTime changedAt = LocalDateTime.of(2026, 9, 7, 12, 0);
        assertThat(transaction.<Integer>execute(status -> mapper.transition(90002L, 10L, 2, 6, changedAt))).isZero();
        Orders foreign = mapper.selectbyId(90002L);
        assertThat(foreign.getStatus()).isEqualTo(2);
        assertThat(foreign.getPayStatus()).isEqualTo(1);
        assertThat(foreign.getCancelTime()).isNull();
        InventoryService inventory = mock(InventoryService.class);
        WeChatPayUtil payment = mock(WeChatPayUtil.class);
        OrderServiceImpl service = service(mapper, inventory, payment);
        BaseContext.setCurrentId(10L);
        try {
            assertThatThrownBy(() -> transaction.execute(status -> service.userCancel(90002L)))
                    .isInstanceOf(OrderBusinessException.class);
            jdbc.update("UPDATE orders SET status = 6 WHERE id = 90002");
            assertThat(transaction.<Orders>execute(status -> mapper.selectForUpdate(90002L, 10L))).isNull();
            assertThatThrownBy(() -> transaction.execute(status -> service.userCancel(90002L)))
                    .isInstanceOf(OrderBusinessException.class);
        } finally {
            BaseContext.clear();
        }
        verifyNoInteractions(inventory, payment);
    }

    @Test
    void staleExpectedStatusCannotOverwriteAndAdminTransitionRecordsTime() {
        LocalDateTime changedAt = LocalDateTime.of(2026, 9, 7, 12, 0);
        assertThat(transaction.<Integer>execute(status -> mapper.transition(90001L, null, 1, 6, changedAt))).isZero();
        assertThat(mapper.selectbyId(90001L).getStatus()).isEqualTo(2);
        assertThat(transaction.<Integer>execute(status -> mapper.transition(90001L, null, 2, 6, changedAt))).isEqualTo(1);
        assertThat(mapper.selectbyId(90001L).getCancelTime()).isEqualTo(changedAt);
    }

    @AfterEach
    void cleanLegacyClosureFixture() {
        BaseContext.clear();
        jdbc.update("DELETE FROM order_detail WHERE order_id IN (90003,90004)");
        jdbc.update("DELETE FROM stock_log WHERE order_id IN (90003,90004)");
        jdbc.update("DELETE FROM stock_operation WHERE order_id IN (90003,90004)");
        jdbc.update("DELETE FROM orders WHERE id IN (90003,90004)");
        jdbc.update("DELETE FROM product_sku WHERE id IN (199001,199002)");
        jdbc.update("DELETE FROM product WHERE id IN (99001,99002)");
    }

    @Test
    void legacyNullIdentityCancellationClosesAndReturnsValidStockOnce() {
        prepareLegacyClosure(90003L);
        insertDetail(90003L, null, null, 4);
        insertDetail(90003L, 999999L, null, 5);
        insertDetail(90003L, 99001L, null, 2);
        insertDetail(90003L, 99001L, 199002L, 1);
        var payment = mock(WeChatPayUtil.class);
        var service = realClosureService(payment);
        BaseContext.setCurrentId(10L);
        assertThat(org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> transaction.execute(status -> service.userCancel(90003L))).getCode()).isEqualTo(1);
        assertThat(mapper.selectbyId(90003L).getStatus()).isEqualTo(6);
        assertThat(mapper.selectbyId(90003L).getCancelTime()).isNotNull();
        assertClosureStockAndAudit();
        transaction.executeWithoutResult(status -> realInventory.returnStock(90003L, details.selectByOrderId(90003L)));
        assertClosureStockAndAudit();
        assertThatThrownBy(() -> transaction.execute(status -> service.userCancel(90003L)))
                .isInstanceOf(OrderBusinessException.class);
        assertClosureStockAndAudit();
        verifyNoInteractions(payment);
    }

    @Test
    void legacyOrphanCancellationWithExplicitSkuMismatchRollsBack() {
        prepareLegacyClosure(90004L);
        var payment = mock(WeChatPayUtil.class);
        var service = realClosureService(payment);
        BaseContext.setCurrentId(10L);
        for (Long parentId : java.util.Arrays.asList(null, 999999L, 99002L)) {
            jdbc.update("DELETE FROM order_detail WHERE order_id=90004");
            insertDetail(90004L, null, null, 4);
            insertDetail(90004L, 99001L, null, 2);
            insertDetail(90004L, parentId, 199002L, 1);
            assertThatThrownBy(() -> transaction.execute(status -> service.userCancel(90004L)))
                    .isInstanceOf(BaseException.class);
            assertThat(mapper.selectbyId(90004L).getStatus()).isEqualTo(1);
            assertThat(mapper.selectbyId(90004L).getCancelTime()).isNull();
            assertThat(mapper.selectbyId(90004L).getCancelReason()).isNull();
            assertThat(jdbc.queryForList("SELECT stock FROM product_sku WHERE id IN (199001,199002) ORDER BY id", Integer.class))
                    .containsExactly(4, 5);
            assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=99001", Integer.class)).isEqualTo(9);
            assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=99002", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE order_id=90004", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_operation WHERE order_id=90004", Integer.class)).isZero();
        }
        verifyNoInteractions(payment);
    }

    private void prepareLegacyClosure(long orderId) {
        cleanLegacyClosureFixture();
        jdbc.update("INSERT INTO orders(id,number,status,user_id,order_time,pay_status,amount) VALUES(?, ?, 1,10,NOW(),0,3.00)",
                orderId, "legacy-closure-" + orderId);
        jdbc.update("INSERT INTO product(id,name,category_id,price,stock,status) VALUES(99001,'legacy',1,1.00,9,1),(99002,'wrong-parent',1,1.00,0,1)");
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) "
                + "VALUES(199001,99001,'default',1.00,4,0,1),(199002,99001,'variant',1.00,5,1,0)");
    }

    private void insertDetail(long orderId, Long productId, Long skuId, int number) {
        jdbc.update("INSERT INTO order_detail(order_id,product_id,sku_id,name,number,amount) VALUES(?,?,?,'saved-name',?,1.00)",
                orderId, productId, skuId, number);
    }

    private OrderServiceImpl realClosureService(WeChatPayUtil payment) {
        var service = service(mapper, realInventory, payment);
        ReflectionTestUtils.setField(service, "orderDetailMapper", details);
        return service;
    }

    private void assertClosureStockAndAudit() {
        assertThat(jdbc.queryForList("SELECT stock FROM product_sku WHERE id IN (199001,199002) ORDER BY id", Integer.class))
                .containsExactly(6, 6);
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=99001", Integer.class)).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_operation WHERE order_id=90003 AND action_key='ORDER_CLOSED'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT quantity,outcome FROM stock_operation WHERE order_id=90003 AND action_key='ORDER_CLOSED'"))
                .containsEntry("quantity", 3).containsEntry("outcome", "APPLIED");
        var logs = jdbc.query("SELECT sku_id,product_id,change_quantity,before_stock,after_stock,change_type FROM stock_log WHERE order_id=90003 ORDER BY sku_id",
                (rs, row) -> new long[] { rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6) });
        assertThat(logs).hasSize(2);
        assertThat(logs.get(0)).containsExactly(199001L, 99001L, 2L, 4L, 6L, 3L);
        assertThat(logs.get(1)).containsExactly(199002L, 99001L, 1L, 5L, 6L, 3L);
    }

    private Integer cancel(OrderServiceImpl service) {
        BaseContext.setCurrentId(10L);
        try {
            return transaction.execute(status -> service.userCancel(90001L).getCode());
        } finally {
            BaseContext.clear();
        }
    }

    private OrderServiceImpl service(OrderMapper orderMapper, InventoryService inventory, WeChatPayUtil payment) {
        OrderServiceImpl service = new OrderServiceImpl();
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "orderDetailMapper", mock(OrderDetailMapper.class));
        ReflectionTestUtils.setField(service, "inventoryService", inventory);
        ReflectionTestUtils.setField(service, "weChatPayUtil", payment);
        ReflectionTestUtils.setField(service, "refundService", new RefundService(refunds, payment, null));
        return service;
    }
}
