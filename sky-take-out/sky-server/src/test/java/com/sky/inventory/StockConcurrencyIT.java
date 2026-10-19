package com.sky.inventory;

import com.sky.entity.OrderDetail;
import com.sky.entity.Product;
import com.sky.dto.StockAdjustDTO;
import com.sky.dto.StockCheckRecordDTO;
import com.sky.entity.StockCheckRecord;
import com.sky.exception.BaseException;
import com.sky.inventory.api.InventoryService;
import com.sky.inventory.internal.application.StockServiceImpl;
import com.sky.inventory.internal.persistence.InventoryProductMapper;
import com.sky.inventory.internal.persistence.StockLogMapper;
import com.sky.inventory.internal.persistence.StockCheckRecordMapper;
import com.sky.inventory.internal.persistence.StockCheckPlanMapper;
import com.sky.support.IntegrationTestBase;
import com.sky.observability.BusinessMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class StockConcurrencyIT extends IntegrationTestBase {
    private static final long LAST_ITEM_PRODUCT_ID = 97001L;
    private static final long RELEASE_PRODUCT_ID = 97002L;

    private InventoryProductMapper productMapper;
    private com.sky.inventory.internal.persistence.InventorySkuMapper skuMapper;
    private com.sky.product.internal.persistence.ProductMapper catalogMapper;
    private StockCheckRecordMapper checkRecords;
    private InventoryService inventoryService;
    private StockServiceImpl stockService;
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM stock_log WHERE order_id BETWEEN 97001 AND 97010 OR product_id IN (?, ?)",
                LAST_ITEM_PRODUCT_ID, RELEASE_PRODUCT_ID);
        jdbc.update("DELETE FROM stock_alert WHERE product_id IN (?, ?)", LAST_ITEM_PRODUCT_ID, RELEASE_PRODUCT_ID);
        jdbc.update("DELETE FROM stock_check_record WHERE product_id IN (?, ?)", LAST_ITEM_PRODUCT_ID, RELEASE_PRODUCT_ID);
        jdbc.update("DELETE FROM stock_check_plan WHERE id = 97001");
        jdbc.update("INSERT INTO stock_check_plan (id, plan_name, status, create_user, create_time) "
                + "VALUES (97001, 'duplicate-check-test', 0, 1, NOW())");
        jdbc.update("DELETE FROM stock_operation WHERE order_id BETWEEN 97001 AND 97010");
        jdbc.update("DELETE FROM product_sku WHERE product_id IN (?, ?)", LAST_ITEM_PRODUCT_ID, RELEASE_PRODUCT_ID);
        jdbc.update("DELETE FROM product WHERE id IN (?, ?)", LAST_ITEM_PRODUCT_ID, RELEASE_PRODUCT_ID);
        jdbc.update("INSERT INTO product (id, name, category_id, price, stock) VALUES (?, ?, 1, 1.00, 1)",
                LAST_ITEM_PRODUCT_ID, "last-item");
        jdbc.update("INSERT INTO product (id, name, category_id, price, stock) VALUES (?, ?, 1, 1.00, 0)",
                RELEASE_PRODUCT_ID, "released-item");

        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(197001,?,'默认规格',1.00,1,1,1),(197002,?,'默认规格',1.00,0,1,1)", LAST_ITEM_PRODUCT_ID, RELEASE_PRODUCT_ID);
        jdbc.update("UPDATE product SET status=1 WHERE id IN (?,?)", LAST_ITEM_PRODUCT_ID, RELEASE_PRODUCT_ID);
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(InventoryProductMapper.class);
        configuration.addMapper(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
        configuration.addMapper(com.sky.product.internal.persistence.ProductMapper.class);
        configuration.addMapper(StockCheckRecordMapper.class);
        configuration.addMapper(StockCheckPlanMapper.class);
        factory.setConfiguration(configuration);
        factory.setMapperLocations(new ClassPathResource("mapper/StockLogMapper.xml"),
                new ClassPathResource("mapper/StockAlertMapper.xml"),
                new ClassPathResource("mapper/ProductMapper.xml"),
                new ClassPathResource("mapper/StockCheckPlanMapper.xml"),
                new ClassPathResource("mapper/StockCheckRecordMapper.xml"));
        SqlSessionFactory sessionFactory = factory.getObject();
        SqlSessionTemplate session = new SqlSessionTemplate(sessionFactory);
        skuMapper = session.getMapper(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
        productMapper = session.getMapper(InventoryProductMapper.class);
        catalogMapper = session.getMapper(com.sky.product.internal.persistence.ProductMapper.class);
        checkRecords = session.getMapper(StockCheckRecordMapper.class);
        StockLogMapper stockLogMapper = session.getMapper(StockLogMapper.class);

        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(20);

        stockService = new StockServiceImpl();
        ReflectionTestUtils.setField(stockService, "productMapper", productMapper);
        ReflectionTestUtils.setField(stockService, "skuMapper", skuMapper);
        ReflectionTestUtils.setField(stockService, "stockLogMapper", stockLogMapper);
        ReflectionTestUtils.setField(stockService, "stockAlertMapper", session.getMapper(com.sky.inventory.internal.persistence.StockAlertMapper.class));
        ReflectionTestUtils.setField(stockService, "stockCheckRecordMapper", checkRecords);
        ReflectionTestUtils.setField(stockService, "stockCheckPlanMapper", session.getMapper(StockCheckPlanMapper.class));
        meterRegistry = new SimpleMeterRegistry();
        ReflectionTestUtils.setField(stockService, "metrics", new BusinessMetrics(meterRegistry));
        ProxyFactory proxyFactory = new ProxyFactory(stockService);
        proxyFactory.addAdvice(new TransactionInterceptor(
                transactionManager, new AnnotationTransactionAttributeSource()));
        inventoryService = (InventoryService) proxyFactory.getProxy();
    }

    @Test
    void transferPreservesTotalAndRollsBackTogether() {
        jdbc.update("UPDATE product_sku SET stock=10 WHERE id=197001");
        jdbc.update("UPDATE product SET stock=10 WHERE id=?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(197003,?,'黑色 / 128GB',99.90,0,1,0)", LAST_ITEM_PRODUCT_ID);
        com.sky.dto.StockTransferDTO dto = new com.sky.dto.StockTransferDTO();
        dto.setProductId(LAST_ITEM_PRODUCT_ID); dto.setFromSkuId(197001L); dto.setToSkuId(197003L);
        dto.setQuantity(4); dto.setRemark("allocate legacy stock");
        inventoryService.transferStock(dto);
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=197001", Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=197003", Integer.class)).isEqualTo(4);
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE sku_id IN(197001,197003)", Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            inventoryService.transferStock(dto); throw new IllegalStateException("simulate failure after writes");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=197001", Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=197003", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE sku_id IN(197001,197003)", Integer.class)).isEqualTo(2);
    }

    @Test
    void legacyNullSkuReturnsToDisabledDefaultOnce() {
        jdbc.update("UPDATE product_sku SET enabled=0 WHERE id=197002");
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(197004,?,'蓝色 / 256GB',129.90,0,1,0)", RELEASE_PRODUCT_ID);
        OrderDetail legacy = OrderDetail.builder().productId(RELEASE_PRODUCT_ID).number(2).build();
        inventoryService.returnStock(97002L, List.of(legacy)); inventoryService.returnStock(97002L, List.of(legacy));
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=197002", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=197004", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE order_id=97002", Integer.class)).isEqualTo(1);
        assertThat(operationCount(97002L)).isEqualTo(1);
        assertThatThrownBy(() -> inventoryService.returnStock(97003L, List.of(OrderDetail.builder()
                .productId(RELEASE_PRODUCT_ID).skuId(999999L).number(1).build()))).isInstanceOf(BaseException.class);
        assertThat(operationCount(97003L)).isZero();
        assertThat(skuStock(197002L)).isEqualTo(2);
    }

    @Test
    void allNullIdentityLegacyReturnRecordsZeroActualQuantity() {
        var orphan = OrderDetail.builder().number(2).build();
        org.assertj.core.api.Assertions.assertThatCode(() -> inventoryService.returnStock(97003L, List.of(orphan)))
                .doesNotThrowAnyException();
        org.assertj.core.api.Assertions.assertThatCode(() -> inventoryService.returnStock(97003L, List.of(orphan)))
                .doesNotThrowAnyException();
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(1);
        assertThat(stockOf(RELEASE_PRODUCT_ID)).isZero();
        assertThat(operationCount(97003L)).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT quantity, outcome FROM stock_operation WHERE order_id=97003 AND action_key='ORDER_CLOSED'"))
                .containsEntry("quantity", 0).containsEntry("outcome", "APPLIED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE order_id=97003", Integer.class)).isZero();
    }

    @Test
    void mixedOrphanReturnDoesNotRelaxExplicitSkuValidation() {
        for (Long productId : java.util.Arrays.asList(null, 97999L, RELEASE_PRODUCT_ID)) {
            var orphan = OrderDetail.builder().number(2).build();
            var valid = OrderDetail.builder().productId(RELEASE_PRODUCT_ID).number(2).build();
            var invalid = OrderDetail.builder().productId(productId).skuId(197001L).number(1).build();
            assertThatThrownBy(() -> inventoryService.returnStock(97003L, List.of(orphan, valid, invalid)))
                    .isInstanceOf(BaseException.class);
            assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(1);
            assertThat(stockOf(RELEASE_PRODUCT_ID)).isZero();
            assertThat(skuStock(197001L)).isEqualTo(1);
            assertThat(skuStock(197002L)).isZero();
            assertThat(operationCount(97003L)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE order_id=97003", Integer.class)).isZero();
        }
        org.assertj.core.api.Assertions.assertThatCode(() -> inventoryService.returnStock(97003L, List.of(OrderDetail.builder().number(2).build(),
                OrderDetail.builder().productId(RELEASE_PRODUCT_ID).number(2).build()))).doesNotThrowAnyException();
        assertThat(stockOf(RELEASE_PRODUCT_ID)).isEqualTo(2);
        assertThat(skuStock(197002L)).isEqualTo(2);
        assertThat(operationCount(97003L)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT quantity FROM stock_operation WHERE order_id=97003 AND action_key='ORDER_CLOSED'", Integer.class)).isEqualTo(2);
    }

    @Test
    void productEditWithStaleStockPreservesCommittedInventory() {
        Product staleEdit = Product.builder().id(LAST_ITEM_PRODUCT_ID).name("renamed-item").stock(1).build();
        jdbc.update("UPDATE product SET stock = 8 WHERE id = ?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock = 8 WHERE product_id = ?", LAST_ITEM_PRODUCT_ID);

        catalogMapper.updateProduct(staleEdit);

        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT name FROM product WHERE id = ?", String.class,
                LAST_ITEM_PRODUCT_ID)).isEqualTo("renamed-item");
    }

    @Test
    void deductionAuditContinuesCommittedAdjustmentChain() throws Exception {
        assertConcurrentAuditChain(false);
    }

    @Test
    void returnAuditContinuesCommittedAdjustmentChain() throws Exception {
        assertConcurrentAuditChain(true);
    }

    private void assertConcurrentAuditChain(boolean returning) throws Exception {
        jdbc.update("UPDATE product SET stock = 10 WHERE id = ?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock = 10 WHERE product_id = ?", LAST_ITEM_PRODUCT_ID);
        CountDownLatch readingStock = new CountDownLatch(1);
        InventoryProductMapper racingProducts = mock(InventoryProductMapper.class, delegatesTo(productMapper));
        doAnswer(invocation -> {
            Product snapshot = productMapper.selectProductById(LAST_ITEM_PRODUCT_ID);
            readingStock.countDown();
            return snapshot;
        }).when(racingProducts).selectProductById(LAST_ITEM_PRODUCT_ID);
        doAnswer(invocation -> {
            readingStock.countDown();
            return productMapper.selectProductForUpdate(LAST_ITEM_PRODUCT_ID);
        }).when(racingProducts).selectProductForUpdate(LAST_ITEM_PRODUCT_ID);
        ReflectionTestUtils.setField(stockService, "productMapper", racingProducts);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> operation = transaction.execute(status -> {
                productMapper.selectProductForUpdate(LAST_ITEM_PRODUCT_ID);
                Future<?> attempt = executor.submit(() -> transaction.execute(workerStatus -> {
                    if (returning) {
                        stockService.returnStock(97008L, List.of(detail(LAST_ITEM_PRODUCT_ID, 3)));
                    } else {
                        stockService.deductStock(97008L, List.of(detail(LAST_ITEM_PRODUCT_ID, 3)));
                    }
                    return null;
                }));
                await(readingStock);
                StockAdjustDTO adjustment = new StockAdjustDTO();
                adjustment.setProductId(LAST_ITEM_PRODUCT_ID);
                adjustment.setQuantity(5);
                stockService.adjustStock(adjustment);
                return attempt;
            });
            operation.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        int finalStock = returning ? 18 : 12;
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(finalStock);
        List<int[]> chain = jdbc.query("SELECT before_stock, after_stock, change_quantity FROM stock_log "
                        + "WHERE product_id = ? ORDER BY id", (rs, row) -> new int[] {
                        rs.getInt("before_stock"), rs.getInt("after_stock"), rs.getInt("change_quantity") },
                LAST_ITEM_PRODUCT_ID);
        assertThat(chain).hasSize(2);
        assertThat(chain.get(0)).containsExactly(10, 15, 5);
        assertThat(chain.get(1)).containsExactly(15, finalStock, returning ? 3 : -3);
    }

    @Test
    void lastSkuUnitAndMultilineRollback() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> attempts = List.of(
                    executor.submit(() -> deductAfterRelease(97005L, ready, start)),
                    executor.submit(() -> deductAfterRelease(97006L, ready, start)));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Integer> affectedRows = new ArrayList<>();
            for (Future<Integer> attempt : attempts) {
                affectedRows.add(attempt.get(10, TimeUnit.SECONDS));
            }
            assertThat(affectedRows).containsExactlyInAnyOrder(1, 0);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isZero();
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isNotNegative();
        assertThat(meterRegistry.get("sky.stock.failures").tag("operation", "deduct")
                .counter().count()).isEqualTo(1);
    }

    @Test
    void skuClosureIsExactlyOnce() throws Exception {
        long orderId = 97001L;
        OrderDetail detail = detail(RELEASE_PRODUCT_ID, 1);
        CountDownLatch ready = new CountDownLatch(3);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(3);
        try {
            List<Future<?>> attempts = List.of(
                    executor.submit(() -> releaseAfterSignal(orderId, detail, ready, start)),
                    executor.submit(() -> releaseAfterSignal(orderId, detail, ready, start)),
                    executor.submit(() -> releaseAfterSignal(orderId, detail, ready, start)));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> attempt : attempts) {
                attempt.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(stockOf(RELEASE_PRODUCT_ID)).isEqualTo(1);
        assertThat(skuStock(197002L)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT before_stock FROM stock_log WHERE order_id=?",Integer.class,orderId)).isZero();
        assertThat(jdbc.queryForObject("SELECT after_stock FROM stock_log WHERE order_id=?",Integer.class,orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sku_id FROM stock_log WHERE order_id=?",Long.class,orderId)).isEqualTo(197002L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_operation WHERE order_id = ? AND action_key = 'ORDER_CLOSED'",
                Integer.class, orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT quantity FROM stock_operation WHERE order_id = ? AND action_key = 'ORDER_CLOSED'",
                Integer.class, orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT outcome FROM stock_operation WHERE order_id = ? AND action_key = 'ORDER_CLOSED'",
                String.class, orderId)).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_log WHERE order_id = ? AND change_type = 3",
                Integer.class, orderId)).isEqualTo(1);
    }

    @Test
    void failedReleaseRollsBackGuardSoTheSameActionCanBeRetried() {
        long orderId = 97002L;
        jdbc.update("UPDATE product SET stock = ? WHERE id = ?", Integer.MAX_VALUE, RELEASE_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock=? WHERE id=197002", Integer.MAX_VALUE);

        assertThatThrownBy(() -> inventoryService.returnStock(
                orderId, List.of(detail(RELEASE_PRODUCT_ID, 1))))
                .isInstanceOf(RuntimeException.class);
        assertThat(stockOf(RELEASE_PRODUCT_ID)).isEqualTo(Integer.MAX_VALUE);
        assertThat(operationCount(orderId)).isZero();

        jdbc.update("UPDATE product SET stock = 0 WHERE id = ?", RELEASE_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock = 0 WHERE product_id = ?", RELEASE_PRODUCT_ID);
        inventoryService.returnStock(orderId, List.of(detail(RELEASE_PRODUCT_ID, 1)));
        assertThat(stockOf(RELEASE_PRODUCT_ID)).isEqualTo(1);
        assertThat(operationCount(orderId)).isEqualTo(1);
    }

    @Test
    void aggregateReleaseQuantityExcludesMissingProductsThatAreSkipped() {
        long orderId = 97003L;
        inventoryService.returnStock(orderId, List.of(
                detail(RELEASE_PRODUCT_ID, 2), detail(97999L, 7)));

        assertThat(stockOf(RELEASE_PRODUCT_ID)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT quantity FROM stock_operation WHERE order_id = ? AND action_key = 'ORDER_CLOSED'",
                Integer.class, orderId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_log WHERE order_id = ? AND change_type = 3",
                Integer.class, orderId)).isEqualTo(1);
    }

    @Test
    void nonPositiveQuantitiesCannotIncreaseOrReleaseStock() {
        assertThatThrownBy(() -> inventoryService.deductStock(97004L, List.of(detail(LAST_ITEM_PRODUCT_ID, -1)))).isInstanceOf(BaseException.class);
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(1);
        assertThatThrownBy(() -> inventoryService.returnStock(
                97004L, List.of(detail(RELEASE_PRODUCT_ID, 0))))
                .isInstanceOf(BaseException.class);
        assertThat(stockOf(RELEASE_PRODUCT_ID)).isZero();
        assertThat(operationCount(97004L)).isZero();
    }

    @Test
    void repeatedCheckSubmissionIsRejectedBeforeAndAfterConfirmation() {
        jdbc.update("UPDATE product SET stock = 10 WHERE id = ?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock = 10 WHERE product_id = ?", LAST_ITEM_PRODUCT_ID);
        StockCheckRecordDTO request = checkRequest();
        transaction.execute(status -> { stockService.submitCheckRecord(request); return null; });
        assertThatThrownBy(() -> transaction.execute(status -> {
            stockService.submitCheckRecord(request);
            return null;
        })).isInstanceOf(BaseException.class);
        long recordId = jdbc.queryForObject("SELECT id FROM stock_check_record WHERE plan_id=97001 AND product_id=?",
                Long.class, LAST_ITEM_PRODUCT_ID);
        transaction.execute(status -> { stockService.confirmCheckRecord(recordId); return null; });
        assertThatThrownBy(() -> transaction.execute(status -> {
            stockService.submitCheckRecord(request);
            return null;
        })).isInstanceOf(BaseException.class);
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(12);
    }

    @Test
    void concurrentCheckSubmissionsCreateOneDifferenceRecord() throws Exception {
        jdbc.update("UPDATE product SET stock = 10 WHERE id = ?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock = 10 WHERE product_id = ?", LAST_ITEM_PRODUCT_ID);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Boolean> submit = () -> {
                ready.countDown();
                await(start);
                try {
                    transaction.execute(status -> { stockService.submitCheckRecord(checkRequest()); return null; });
                    return true;
                } catch (BaseException duplicate) {
                    return false;
                }
            };
            Future<Boolean> first = executor.submit(submit);
            Future<Boolean> second = executor.submit(submit);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_check_record WHERE plan_id=97001 AND product_id=?",
                Integer.class, LAST_ITEM_PRODUCT_ID)).isEqualTo(1);
    }

    private StockCheckRecordDTO checkRequest() {
        StockCheckRecordDTO request = new StockCheckRecordDTO();
        request.setPlanId(97001L);
        request.setProductId(LAST_ITEM_PRODUCT_ID);
        request.setActualStock(12);
        return request;
    }

    @Test
    void manualAdjustmentAndOrderDeductionBothSurviveConcurrentCommit() throws Exception {
        jdbc.update("UPDATE product SET stock = 10 WHERE id = ?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock = 10 WHERE product_id = ?", LAST_ITEM_PRODUCT_ID);
        StockAdjustDTO adjustment = new StockAdjustDTO();
        adjustment.setProductId(LAST_ITEM_PRODUCT_ID);
        adjustment.setQuantity(5);
        adjustment.setRemark("concurrent adjustment");
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> adjusted = executor.submit(() -> transaction.execute(status -> {
                ready.countDown();
                await(start);
                stockService.adjustStock(adjustment);
                return null;
            }));
            Future<?> deducted = executor.submit(() -> transaction.execute(status -> {
                ready.countDown();
                await(start);
                stockService.deductStock(97007L, List.of(detail(LAST_ITEM_PRODUCT_ID, 3)));
                return null;
            }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            adjusted.get(10, TimeUnit.SECONDS);
            deducted.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE product_id = ?",
                Integer.class, LAST_ITEM_PRODUCT_ID)).isEqualTo(2);
    }

    @Test
    void simultaneousConfirmationsApplyCheckDifferenceAndAuditOnlyOnce() throws Exception {
        jdbc.update("UPDATE product SET stock = 8 WHERE id = ?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock = 8 WHERE product_id = ?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("INSERT INTO stock_check_record "
                + "(id, plan_id, product_id, sku_id, system_stock, actual_stock, diff_quantity, status, create_time) "
                + "VALUES (97001, 97001, ?, 197001, 10, 13, 3, 0, NOW())", LAST_ITEM_PRODUCT_ID);
        CyclicBarrier bothReadPending = new CyclicBarrier(2);
        StockCheckRecordMapper racingRecords = mock(StockCheckRecordMapper.class, delegatesTo(checkRecords));
        doAnswer(invocation -> {
            StockCheckRecord record = checkRecords.selectById(97001L);
            bothReadPending.await(10, TimeUnit.SECONDS);
            return record;
        }).when(racingRecords).selectById(97001L);
        ReflectionTestUtils.setField(stockService, "stockCheckRecordMapper", racingRecords);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = executor.submit(this::confirmRecord);
            Future<Boolean> second = executor.submit(this::confirmRecord);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(11);
        assertThat(checkRecords.selectById(97001L).getStatus()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE product_id = ? AND change_type = 5",
                Integer.class, LAST_ITEM_PRODUCT_ID)).isEqualTo(1);
    }

    @Test
    void databaseRejectsNegativeInventoryAndCheckValues() {
        assertThatThrownBy(() -> jdbc.update("UPDATE product SET stock = -1 WHERE id = ?", LAST_ITEM_PRODUCT_ID))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasMessageContaining("chk_product_stock_nonnegative");
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO stock_check_record "
                + "(id, plan_id, product_id, sku_id, system_stock, actual_stock, diff_quantity, status, create_time) "
                + "VALUES (97001, 97001, ?, 197001, 1, -1, -2, 0, NOW())", LAST_ITEM_PRODUCT_ID))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasMessageContaining("chk_check_actual_stock_nonnegative");
    }

    private boolean confirmRecord() {
        try {
            transaction.execute(status -> {
                stockService.confirmCheckRecord(97001L);
                return null;
            });
            return true;
        } catch (BaseException alreadyConfirmed) {
            return false;
        }
    }

    private int deductAfterRelease(long orderId, CountDownLatch ready, CountDownLatch start) {
        return transaction.execute(status -> {
            ready.countDown();
            await(start);
            try {
                stockService.deductStock(orderId, List.of(detail(LAST_ITEM_PRODUCT_ID, 1)));
                return 1;
            } catch (BaseException exception) {
                return 0;
            }
        });
    }

    private void releaseAfterSignal(long orderId, OrderDetail detail, CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        await(start);
        inventoryService.returnStock(orderId, List.of(detail));
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for concurrent test start");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for concurrent test start", exception);
        }
    }

    private OrderDetail detail(long productId, int quantity) {
        return OrderDetail.builder().productId(productId).skuId(productId == LAST_ITEM_PRODUCT_ID ? Long.valueOf(197001L) : productId == RELEASE_PRODUCT_ID ? Long.valueOf(197002L) : null).specInfo("默认规格").amount(java.math.BigDecimal.ONE).number(quantity).build();
    }


    @Test
    void transferSecondWriteFailureRollsBackSourceAndAudit() {
        jdbc.update("UPDATE product_sku SET stock=10 WHERE id=197001");
        jdbc.update("UPDATE product SET stock=10 WHERE id=?", LAST_ITEM_PRODUCT_ID);
        insertVariant(197003L, LAST_ITEM_PRODUCT_ID, 0);
        var failing = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class, delegatesTo(skuMapper));
        org.mockito.Mockito.doThrow(new IllegalStateException("destination write failed"))
                .when(failing).adjustIfAvailable(197003L, 4);
        ReflectionTestUtils.setField(stockService, "skuMapper", failing);
        assertThatThrownBy(() -> inventoryService.transferStock(transfer(4))).isInstanceOf(IllegalStateException.class);
        assertThat(skuStock(197001L)).isEqualTo(10);
        assertThat(skuStock(197003L)).isZero();
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE product_id=?", Integer.class, LAST_ITEM_PRODUCT_ID)).isZero();
    }

    @Test
    void multilineDeductionFailureRollsBackEarlierSkuAndLog() {
        insertVariant(197003L, LAST_ITEM_PRODUCT_ID, 2);
        insertVariant(197004L, RELEASE_PRODUCT_ID, 2);
        jdbc.update("UPDATE product SET stock=3 WHERE id=?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product SET stock=2 WHERE id=?", RELEASE_PRODUCT_ID);
        var failing = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class, delegatesTo(skuMapper));
        org.mockito.Mockito.doThrow(new IllegalStateException("second sku failed"))
                .when(failing).adjustIfAvailable(197004L, -1);
        ReflectionTestUtils.setField(stockService, "skuMapper", failing);
        assertThatThrownBy(() -> inventoryService.deductStock(97009L, List.of(
                variantDetail(LAST_ITEM_PRODUCT_ID, 197003L), variantDetail(RELEASE_PRODUCT_ID, 197004L))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(skuStock(197003L)).isEqualTo(2);
        assertThat(skuStock(197004L)).isEqualTo(2);
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(3);
        assertThat(stockOf(RELEASE_PRODUCT_ID)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE order_id=97009", Integer.class)).isZero();
        assertThat(operationCount(97009L)).isZero();
    }

    @Test
    void oppositeInputOrderLocksParentsAndSkusConsistently() throws Exception {
        insertVariant(197003L, LAST_ITEM_PRODUCT_ID, 2);
        insertVariant(197004L, RELEASE_PRODUCT_ID, 2);
        jdbc.update("UPDATE product SET stock=3 WHERE id=?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product SET stock=2 WHERE id=?", RELEASE_PRODUCT_ID);
        var first = variantDetail(LAST_ITEM_PRODUCT_ID, 197003L);
        var second = variantDetail(RELEASE_PRODUCT_ID, 197004L);
        race(() -> inventoryService.deductStock(97009L, List.of(first, second)),
                () -> inventoryService.deductStock(97010L, List.of(second, first)));
        assertThat(skuStock(197003L)).isZero(); assertThat(skuStock(197004L)).isZero();
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(1); assertThat(stockOf(RELEASE_PRODUCT_ID)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE order_id IN(97009,97010)", Integer.class)).isEqualTo(4);
        assertThat(operationCount(97009L) + operationCount(97010L)).isZero();
    }

    @Test
    void checksAndAlertsArePerSku() {
        insertVariant(197003L, LAST_ITEM_PRODUCT_ID, 2);
        jdbc.update("UPDATE product SET stock=3,alert_threshold=5 WHERE id=?", LAST_ITEM_PRODUCT_ID);
        var first = checkRequest(); first.setSkuId(197001L); first.setActualStock(2);
        var second = checkRequest(); second.setSkuId(197003L); second.setActualStock(3);
        inventoryService.submitCheckRecord(first); inventoryService.submitCheckRecord(second);
        assertThatThrownBy(() -> inventoryService.submitCheckRecord(second)).isInstanceOf(BaseException.class);
        var ids = jdbc.queryForList("SELECT id FROM stock_check_record WHERE product_id=? ORDER BY sku_id", Long.class, LAST_ITEM_PRODUCT_ID);
        assertThat(ids).hasSize(2);
        inventoryService.confirmCheckRecord(ids.get(0)); inventoryService.confirmCheckRecord(ids.get(1));
        assertThatThrownBy(() -> inventoryService.confirmCheckRecord(ids.get(1))).isInstanceOf(BaseException.class);
        assertThat(skuStock(197001L)).isEqualTo(2); assertThat(skuStock(197003L)).isEqualTo(3);
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(5);
        var logFilter = new com.sky.dto.StockLogPageQueryDTO(); logFilter.setProductId(LAST_ITEM_PRODUCT_ID); logFilter.setSkuId(197003L);
        var logs = (StockLogMapper) ReflectionTestUtils.getField(stockService, "stockLogMapper");
        assertThat(logs.selectPage(logFilter)).hasSize(1);
        assertThat(logs.selectPage(logFilter).get(0).getSkuLabel()).isEqualTo("variant");
        assertThat(logs.selectPage(logFilter).get(0).getSkuId()).isEqualTo(197003L);
        jdbc.update("INSERT INTO stock_check_record(plan_id,product_id,system_stock,actual_stock,diff_quantity,status,create_time) VALUES(97001,999999,0,1,1,0,NOW())");
        Long orphan = jdbc.queryForObject("SELECT id FROM stock_check_record WHERE product_id=999999", Long.class);
        try { assertThatThrownBy(() -> inventoryService.confirmCheckRecord(orphan)).isInstanceOf(BaseException.class); }
        finally { jdbc.update("DELETE FROM stock_check_record WHERE id=?", orphan); }
        var task = new com.sky.inventory.internal.task.StockAlertTask();
        ReflectionTestUtils.setField(task, "skuMapper", skuMapper);
        ReflectionTestUtils.setField(task, "productMapper", productMapper);
        ReflectionTestUtils.setField(task, "stockAlertMapper", ReflectionTestUtils.getField(stockService, "stockAlertMapper"));
        task.checkLowStock(); task.checkLowStock();
        var alertFilter = new com.sky.dto.StockAlertPageQueryDTO(); alertFilter.setProductId(LAST_ITEM_PRODUCT_ID); alertFilter.setSkuId(197003L);
        var alerts = (com.sky.inventory.internal.persistence.StockAlertMapper) ReflectionTestUtils.getField(stockService, "stockAlertMapper");
        assertThat(alerts.selectPage(alertFilter)).hasSize(1);
        assertThat(alerts.selectPage(alertFilter).get(0).getSkuLabel()).isEqualTo("variant");
        assertThat(alerts.selectPage(alertFilter).get(0).getSkuId()).isEqualTo(197003L);
        assertThat(jdbc.queryForList("SELECT sku_id FROM stock_alert WHERE product_id=? ORDER BY sku_id", Long.class, LAST_ITEM_PRODUCT_ID))
                .containsExactly(197001L, 197003L);
        jdbc.update("DELETE FROM stock_alert WHERE product_id=?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET enabled=0 WHERE id=197003");
        task.checkLowStock();
        assertThat(jdbc.queryForList("SELECT sku_id FROM stock_alert WHERE product_id=?", Long.class, LAST_ITEM_PRODUCT_ID)).containsExactly(197001L);
        jdbc.update("DELETE FROM stock_alert WHERE product_id=?", LAST_ITEM_PRODUCT_ID);
        jdbc.update("UPDATE product SET status=0 WHERE id=?", LAST_ITEM_PRODUCT_ID);
        task.checkLowStock();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_alert WHERE product_id=?", Integer.class, LAST_ITEM_PRODUCT_ID)).isZero();
    }

    @Test
    void overlappingTransferAdjustmentAndCheckPreserveTotals() throws Exception {
        jdbc.update("UPDATE product_sku SET stock=10 WHERE id=197001");
        insertVariant(197003L, LAST_ITEM_PRODUCT_ID, 0);
        jdbc.update("UPDATE product SET stock=10 WHERE id=?", LAST_ITEM_PRODUCT_ID);
        var check = checkRequest(); check.setSkuId(197003L); check.setActualStock(2);
        inventoryService.submitCheckRecord(check);
        Long id = jdbc.queryForObject("SELECT id FROM stock_check_record WHERE sku_id=197003", Long.class);
        var adjust = new StockAdjustDTO(); adjust.setProductId(LAST_ITEM_PRODUCT_ID); adjust.setSkuId(197001L); adjust.setQuantity(3);
        race(() -> inventoryService.transferStock(transfer(4)), () -> inventoryService.adjustStock(adjust), () -> inventoryService.confirmCheckRecord(id));
        assertThat(skuStock(197001L)).isEqualTo(9); assertThat(skuStock(197003L)).isEqualTo(6);
        assertThat(stockOf(LAST_ITEM_PRODUCT_ID)).isEqualTo(15);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE product_id=?", Integer.class, LAST_ITEM_PRODUCT_ID)).isEqualTo(4);
    }

    private void race(Runnable... actions) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(actions.length);
        ExecutorService executor = Executors.newFixedThreadPool(actions.length);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Runnable action : actions) futures.add(executor.submit(() -> {
                try { barrier.await(10, TimeUnit.SECONDS); action.run(); }
                catch (Exception ex) { throw new IllegalStateException(ex); }
            }));
            for (Future<?> future : futures) future.get(10, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue(); }
    }
    private void insertVariant(long skuId, long productId, int stock) {
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(?,?,'variant',1.00,?,1,0)", skuId, productId, stock);
    }
    private OrderDetail variantDetail(long productId, long skuId) {
        return OrderDetail.builder().productId(productId).skuId(skuId).number(1).amount(java.math.BigDecimal.ONE).specInfo("variant").build();
    }
    private int skuStock(long skuId) { return jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=?", Integer.class, skuId); }
    private com.sky.dto.StockTransferDTO transfer(int quantity) {
        var dto = new com.sky.dto.StockTransferDTO(); dto.setProductId(LAST_ITEM_PRODUCT_ID);
        dto.setFromSkuId(197001L); dto.setToSkuId(197003L); dto.setQuantity(quantity); return dto;
    }

    private int stockOf(long productId) {
        return jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, productId);
    }

    private int operationCount(long orderId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_operation WHERE order_id = ? AND action_key = 'ORDER_CLOSED'",
                Integer.class, orderId);
    }
}
