package com.sky.order;

import com.sky.context.BaseContext;
import com.sky.constant.CacheConstant;
import com.sky.dto.StockAdjustDTO;
import com.sky.inventory.api.InventoryService;
import com.sky.dto.OrdersSubmitDTO;
import com.sky.dto.OrderPreviewDTO;
import com.sky.exception.BaseException;
import com.sky.dto.ShoppingCartDTO;
import com.sky.exception.OrderBusinessException;
import com.sky.entity.OrderDetail;
import com.sky.mapper.ReportMapper;
import com.sky.order.api.OrderApplicationService;
import com.sky.order.internal.messaging.OrderEventPublisher;
import com.sky.product.api.ShoppingCartService;
import com.sky.support.IntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.server.standard.ServerEndpointExporter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(properties = "sky.outbox.enabled=false")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OrderSubmissionConcurrencyIT extends IntegrationTestBase {
    private static final long USER_ID = 99001L;
    private static final long OTHER_USER_ID = 99003L;
    private static final long PRODUCT_ID = 99001L;

    @Autowired private OrderApplicationService orders;
    @Autowired private ShoppingCartService cart;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ReportMapper reports;
    @Autowired private InventoryService inventory;
    @Autowired private com.sky.product.internal.persistence.ShoppingCartMapper cartMapper;
    @Autowired private com.sky.order.internal.persistence.OrderDetailMapper detailMapper;
    @Autowired private CacheManager cacheManager;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockBean private OrderEventPublisher events;
    @MockBean private ServerEndpointExporter serverEndpointExporter;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM order_detail WHERE order_id IN (SELECT id FROM orders WHERE user_id IN (?, ?))", USER_ID, OTHER_USER_ID);
        jdbc.update("DELETE FROM stock_operation WHERE order_id IN (SELECT id FROM orders WHERE user_id IN (?, ?))",USER_ID,OTHER_USER_ID);
        jdbc.update("DELETE FROM orders WHERE user_id IN (?, ?)", USER_ID,OTHER_USER_ID);
        jdbc.update("DELETE FROM stock_log WHERE product_id = ?", PRODUCT_ID);
        jdbc.update("DELETE FROM shopping_cart WHERE user_id = ?", USER_ID);
        jdbc.update("DELETE FROM shopping_cart WHERE user_id = ?", OTHER_USER_ID);
        jdbc.update("DELETE FROM user WHERE id = ?", OTHER_USER_ID);
        jdbc.update("INSERT INTO user (id, openid) VALUES (?, 'other-cart-user')", OTHER_USER_ID);
        jdbc.update("DELETE FROM product_sku WHERE product_id=?", PRODUCT_ID);
        jdbc.update("DELETE FROM product WHERE id = ?", PRODUCT_ID);
        jdbc.update("DELETE FROM user WHERE id = ?", USER_ID);
        jdbc.update("INSERT INTO user (id, openid) VALUES (?, 'concurrent-cart-user')", USER_ID);
        jdbc.update("INSERT INTO product (id, name, category_id, price, stock, status) "
                + "VALUES (?, 'concurrent-cart-product', 1, 2.50, 10, 1)", PRODUCT_ID);
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(199001,?,'默认规格',2.50,10,1,1)", PRODUCT_ID);
        jdbc.update("INSERT INTO shopping_cart (sku_id, user_id, product_id, number, amount, create_time) "
                + "VALUES (199001, ?, ?, 1, 2.50, NOW())", USER_ID, PRODUCT_ID);
    }

    @Test
    void longCurrentNameSurvivesCartAndOrderSnapshot() {
        String cartName = "机".repeat(33);
        String currentName = "新".repeat(100);
        jdbc.update("DELETE FROM shopping_cart WHERE user_id=?", USER_ID);
        jdbc.update("UPDATE product SET name=? WHERE id=?", cartName, PRODUCT_ID);
        asUser(() -> {
            ShoppingCartDTO item = new ShoppingCartDTO(); item.setProductId(PRODUCT_ID);
            cart.add(item);
            assertThat(jdbc.queryForObject("SELECT name FROM shopping_cart WHERE user_id=?", String.class, USER_ID)).isEqualTo(cartName);
            jdbc.update("UPDATE product SET name=? WHERE id=?", currentName, PRODUCT_ID);
            orders.submit(request());
        });
        assertThat(jdbc.queryForObject("SELECT d.name FROM order_detail d JOIN orders o ON o.id=d.order_id WHERE o.user_id=?", String.class, USER_ID)).isEqualTo(currentName);
        assertSubmittedOnce();
    }

    @Test
    void stockChangeClearsRedisProductListsAfterCommit() {
        var cache = cacheManager.getCache(CacheConstant.PRODUCT_CACHE);
        cache.put("category:stock-cache-test", 0);
        cache.put("phoneModel:stock-cache-test", 0);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            StockAdjustDTO adjustment = new StockAdjustDTO();
            adjustment.setProductId(PRODUCT_ID);
            adjustment.setQuantity(5);
            inventory.adjustStock(adjustment);
            assertThat(cache.get("category:stock-cache-test", Integer.class)).isZero();
            assertThat(cache.get("phoneModel:stock-cache-test", Integer.class)).isZero();
        });
        assertThat(cache.get("category:stock-cache-test")).isNull();
        assertThat(cache.get("phoneModel:stock-cache-test")).isNull();
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?", Integer.class, PRODUCT_ID))
                .isEqualTo(15);
    }

    @Test
    void rolledBackStockChangePreservesRedisProductLists() {
        var cache = cacheManager.getCache(CacheConstant.PRODUCT_CACHE);
        cache.put("category:stock-cache-test", 0);
        cache.put("phoneModel:stock-cache-test", 0);
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                StockAdjustDTO adjustment = new StockAdjustDTO();
                adjustment.setProductId(PRODUCT_ID);
                adjustment.setQuantity(5);
                inventory.adjustStock(adjustment);
                status.setRollbackOnly();
            });
            assertThat(cache.get("category:stock-cache-test", Integer.class)).isZero();
            assertThat(cache.get("phoneModel:stock-cache-test", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?", Integer.class, PRODUCT_ID))
                    .isEqualTo(10);
        } finally {
            cache.invalidate();
        }
    }

    @Test
    void overlappingSubmissionsConsumeTheCartAndDeductStockOnlyOnce() throws Exception {
        runDuringSubmission(() -> assertThatThrownBy(() -> orders.submit(request()))
                .isInstanceOf(OrderBusinessException.class));

        assertSubmittedOnce();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM shopping_cart WHERE user_id = ?",
                Integer.class, USER_ID)).isZero();
    }

    @Test
    void cartAdditionDuringSubmissionSurvivesAfterTheOrderCommits() throws Exception {
        ShoppingCartDTO item = new ShoppingCartDTO();
        item.setProductId(PRODUCT_ID);
        runDuringSubmission(() -> cart.add(item));

        assertSubmittedOnce();
        assertThat(jdbc.queryForObject("SELECT SUM(number) FROM shopping_cart WHERE user_id = ?",
                Integer.class, USER_ID)).isEqualTo(1);
    }

    @Test
    void repetitionRestoresItemsEvenWhenItsTransactionSnapshotPredatesSubmissionCommit() throws Exception {
        jdbc.update("INSERT INTO orders (id, number, user_id, status, pay_status, order_time, amount) "
                + "VALUES (99002, 'historical-cart-order', ?, 5, 1, NOW(), 5.00)", USER_ID);
        jdbc.update("INSERT INTO order_detail (order_id, product_id, number, amount) VALUES (99002, ?, 2, 2.50)", PRODUCT_ID);
        CountDownLatch snapshotRead = new CountDownLatch(1);
        runDuringSubmission(() -> new TransactionTemplate(transactionManager).execute(status -> {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM shopping_cart WHERE user_id = ?",
                    Integer.class, USER_ID)).isEqualTo(1);
            snapshotRead.countDown();
            orders.repetition(99002L);
            return null;
        }), snapshotRead);

        assertThat(jdbc.queryForObject("SELECT SUM(number) FROM shopping_cart WHERE user_id = ?",
                Integer.class, USER_ID)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, PRODUCT_ID))
                .isEqualTo(9);
    }

    @Test
    void refreshedCartUsesChangedProductPriceAndCanBeSubmitted() {
        jdbc.update("UPDATE product_sku SET price = 3.00 WHERE id = 199001");
        asUser(() -> {
            assertThat(cart.list().get(0).getAmount()).isEqualByComparingTo("3.00");
            OrdersSubmitDTO refreshed = request();
            refreshed.setAmount(cart.list().get(0).getAmount());
            assertThat(orders.submit(refreshed).getOrderAmount()).isEqualByComparingTo("3.00");
        });
        assertSubmittedOnce();
    }

    @Test
    void historicalItemsDisplayCurrentPricesAfterRestoration() {
        jdbc.update("DELETE FROM shopping_cart WHERE user_id = ?", USER_ID);
        jdbc.update("UPDATE product_sku SET price = 3.00 WHERE id = 199001");
        asUser(() -> {
            cart.restore(List.of(OrderDetail.builder().productId(PRODUCT_ID).number(2)
                    .amount(new BigDecimal("2.50")).build()));
            assertThat(cart.list().get(0).getAmount()).isEqualByComparingTo("3.00");
            assertThat(cart.list().get(0).getNumber()).isEqualTo(2);
        });
    }

    @Test
    void defaultSpecificationAdditionDoesNotChangeAnotherSpecification() {
        jdbc.update("UPDATE product_sku SET stock=0 WHERE id=199001");
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(199002,?,'color:black',2.50,5,1,0),(199003,?,'color:white',2.50,5,1,0)", PRODUCT_ID, PRODUCT_ID);
        jdbc.update("UPDATE shopping_cart SET sku_id=199002,spec_info='color:black' WHERE user_id=?", USER_ID);
        asUser(() -> {
            ShoppingCartDTO item = new ShoppingCartDTO();
            item.setProductId(PRODUCT_ID); item.setSkuId(199003L);
            cart.add(item);
            assertThat(cart.list()).hasSize(2);
        });
        assertThat(jdbc.queryForObject("SELECT number FROM shopping_cart WHERE user_id=? AND spec_info='color:black'",
                Integer.class, USER_ID)).isEqualTo(1);
    }

    @Test
    void defaultSpecificationRemovalDoesNotDeleteAnotherSpecification() {
        jdbc.update("UPDATE product_sku SET stock=0 WHERE id=199001");
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(199002,?,'color:black',2.50,5,1,0),(199003,?,'color:white',2.50,5,1,0)", PRODUCT_ID, PRODUCT_ID);
        jdbc.update("UPDATE shopping_cart SET sku_id=199002,spec_info='color:black' WHERE user_id=?", USER_ID);
        asUser(() -> {
            ShoppingCartDTO item = new ShoppingCartDTO();
            item.setProductId(PRODUCT_ID); item.setSkuId(199003L);
            cart.sub(item);
            assertThat(cart.list()).hasSize(1);
        });
    }

    @Test
    void defaultSpecificationRestorationDoesNotMergeIntoAnotherSpecification() {
        jdbc.update("UPDATE product_sku SET stock=0 WHERE id=199001");
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(199002,?,'color:black',2.50,5,1,0),(199003,?,'color:white',2.50,5,1,0)", PRODUCT_ID, PRODUCT_ID);
        jdbc.update("UPDATE shopping_cart SET sku_id=199002,spec_info='color:black' WHERE user_id=?", USER_ID);
        asUser(() -> {
            cart.restore(List.of(OrderDetail.builder().productId(PRODUCT_ID).skuId(199003L).number(2)
                    .amount(new BigDecimal("2.50")).build()));
            assertThat(cart.list()).hasSize(2);
        });
        assertThat(jdbc.queryForObject("SELECT number FROM shopping_cart WHERE user_id=? AND spec_info='color:black'",
                Integer.class, USER_ID)).isEqualTo(1);
    }

    @Test
    void emptyAndNullDefaultSpecificationsReferToTheSameCartItem() {
        asUser(() -> {
            ShoppingCartDTO item = new ShoppingCartDTO();
            item.setProductId(PRODUCT_ID);
            item.setSpecInfo("");
            cart.add(item);
            assertThat(cart.list()).hasSize(1);
            assertThat(cart.list().get(0).getNumber()).isEqualTo(2);
        });
    }

    @Test
    void productSalesAmountIncludesQuantityForCompletedOrders() {
        jdbc.update("INSERT INTO orders (id, number, user_id, status, pay_status, order_time, amount) "
                + "VALUES (99002, 'sales-quantity-order', ?, 5, 1, NOW(), 300.00)", USER_ID);
        jdbc.update("INSERT INTO order_detail (order_id, product_id, name, number, amount) "
                + "VALUES (99002, ?, 'concurrent-cart-product', 3, 100.00)", PRODUCT_ID);
        var sales = reports.selectProductSalesRanking(null, null, 100).stream()
                .filter(item -> Long.valueOf(PRODUCT_ID).equals(item.getProductId())).findFirst().orElseThrow();
        assertThat(sales.getSalesCount()).isEqualTo(3);
        assertThat(sales.getSalesAmount()).isEqualByComparingTo("300.00");
    }

    @Test
    void selectedSubmitLeavesUnselectedRow() {
        Long selected=selectedId(); addUnselected();
        asUser(() -> orders.submit(selectedRequest(selected)));
        assertSubmittedOnce(); assertRemainingBlue();
        assertThat(jdbc.queryForObject("SELECT SUM(number) FROM order_detail WHERE order_id IN (SELECT id FROM orders WHERE user_id=?)",
                Integer.class,USER_ID)).isEqualTo(1);
    }

    @Test
    void duplicateSelectedSkuSubmitCreatesOneOrder() throws Exception {
        Long selected=selectedId(); addUnselected();
        runDuringSelectedSubmission(selectedRequest(selected), () -> assertThatThrownBy(() -> orders.submit(selectedRequest(selected)))
                .isInstanceOf(BaseException.class));
        assertSubmittedOnce(); assertRemainingBlue();
        assertThat(jdbc.queryForObject("SELECT SUM(number) FROM order_detail WHERE order_id IN (SELECT id FROM orders WHERE user_id=?)",
                Integer.class,USER_ID)).isEqualTo(1);
    }

    @Test
    void concurrentSelectedDeleteWaitsThenReportsMissingRow() throws Exception {
        Long selected=selectedId(); addUnselected();
        runDuringSelectedSubmission(selectedRequest(selected), () -> assertThatThrownBy(() -> cart.removeById(selected))
                .isInstanceOf(BaseException.class));
        assertSubmittedOnce(); assertRemainingBlue();
    }

    @Test
    void foreignAndMixedSelectionsCannotReadBuyOrPartiallyDelete() {
        Long owned=selectedId();
        jdbc.update("INSERT INTO shopping_cart (user_id,product_id,number,amount,create_time) VALUES (?,?,1,2.50,NOW())",
                OTHER_USER_ID,PRODUCT_ID);
        Long foreign=jdbc.queryForObject("SELECT id FROM shopping_cart WHERE user_id=?",Long.class,OTHER_USER_ID);
        asUser(() -> {
            assertThatThrownBy(() -> cart.removeById(foreign)).isInstanceOf(BaseException.class);
            for (List<Long> ids : List.of(List.of(foreign),List.of(owned,foreign),List.of(owned,99999999L))) {
                var preview=new OrderPreviewDTO();preview.setCartIds(ids);
                assertThatThrownBy(() -> orders.preview(preview)).isInstanceOf(BaseException.class);
                var request=request();request.setCartIds(ids);
                assertThatThrownBy(() -> orders.submit(request)).isInstanceOf(BaseException.class);
                assertThatThrownBy(() -> cart.cleanSelected(ids)).isInstanceOf(BaseException.class);
            }
        });
        assertUntouched(10,1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM shopping_cart WHERE user_id=?",Integer.class,OTHER_USER_ID)).isEqualTo(1);
    }

    @Test
    void previewThenPriceChangeRejectsOldAmount() { assertPreviewChangeRejected("UPDATE product_sku SET price=3.00 WHERE id=?",199001L); }
    @Test
    void previewThenOfflineChangeRejectsSubmission() { assertPreviewChangeRejected("UPDATE product SET status=0 WHERE id=?",PRODUCT_ID); }
    @Test
    void previewThenStockChangeRejectsSubmission() { assertPreviewChangeRejected("UPDATE product_sku SET stock=0 WHERE id=?",199001L); }
    @Test
    void previewThenQuantityChangeRejectsOldAmount() { assertPreviewChangeRejected("UPDATE shopping_cart SET number=2 WHERE id=?",selectedId()); }

    private void assertPreviewChangeRejected(String change,long id) {
        Long selected=selectedId();
        asUser(() -> {
            var preview=new OrderPreviewDTO(); preview.setCartIds(List.of(selected));
            var priced=orders.preview(preview);assertThat(priced.getAmount()).isEqualByComparingTo("2.50");
            jdbc.update(change,id);
            if (change.contains("stock=0")) jdbc.update("UPDATE product SET stock=0 WHERE id=?", PRODUCT_ID);
            assertThatThrownBy(() -> orders.submit(selectedRequest(selected))).isInstanceOf(BaseException.class);
        });
        assertUntouched(change.contains("stock=0") ? 0 : 10,1);
    }

    @Test
    void legacyDuplicateRowsOfSameSkuAggregateAndCheckoutTogether() {
        jdbc.update("UPDATE shopping_cart SET number=2 WHERE user_id=?",USER_ID); addUnselected();
        jdbc.update("UPDATE product SET stock=5 WHERE id=?",PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock=5 WHERE id=199001");
        var ids=jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=? ORDER BY id",Long.class,USER_ID);
        asUser(() -> {
            var preview=new OrderPreviewDTO(); preview.setCartIds(ids);
            assertThat(orders.preview(preview).getTotalCount()).isEqualTo(4L);
            var request=request();request.setCartIds(ids);request.setAmount(new BigDecimal("10.00"));orders.submit(request);
        });
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,PRODUCT_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT SUM(number) FROM order_detail WHERE order_id IN (SELECT id FROM orders WHERE user_id=?)",
                Integer.class,USER_ID)).isEqualTo(4);
    }

    @Test
    void combinedSpecificationStockShortageRejectsWithoutWrites() {
        jdbc.update("UPDATE shopping_cart SET number=2 WHERE user_id=?",USER_ID);addUnselected();
        jdbc.update("UPDATE product SET stock=3 WHERE id=?",PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock=3 WHERE id=199001");
        var ids=jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=?",Long.class,USER_ID);
        asUser(() -> {
            var preview=new OrderPreviewDTO(); preview.setCartIds(ids);
            assertThatThrownBy(() -> orders.preview(preview)).isInstanceOf(OrderBusinessException.class);
            var request=request();request.setCartIds(ids);request.setAmount(new BigDecimal("10.00"));
            assertThatThrownBy(() -> orders.submit(request)).isInstanceOf(OrderBusinessException.class);
        });
        assertUntouched(3,2);
    }

    @Test
    void timeoutPublisherFailureRollsBackOrderStockAndSelectedCart() {
        Long selected=selectedId();addUnselected();
        org.mockito.Mockito.doThrow(new IllegalStateException("publisher failed")).when(events).publishOrderTimeout(anyString());
        asUser(() -> assertThatThrownBy(() -> orders.submit(selectedRequest(selected))).isInstanceOf(IllegalStateException.class));
        assertUntouched(10,2);
    }


    @Test
    void cartSkuFilterUsesIdentityAndHistoricalSnapshotIsStored() {
        Long selected = selectedId();
        var filter = com.sky.entity.ShoppingCart.builder().userId(USER_ID).productId(PRODUCT_ID).skuId(199001L).build();
        assertThat(cartMapper.selectlist(filter)).extracting("id").containsExactly(selected);
        asUser(() -> orders.submit(selectedRequest(selected)));
        Long orderId = jdbc.queryForObject("SELECT id FROM orders WHERE user_id=?", Long.class,USER_ID);
        jdbc.update("UPDATE product_sku SET price=99.90,label='edited' WHERE id=199001");
        for (var rows : List.of(detailMapper.selectByOrderId(orderId),detailMapper.selectByOrderIds(List.of(orderId)))) {
            assertThat(rows).hasSize(1); assertThat(rows.get(0).getSkuId()).isEqualTo(199001L);
            assertThat(rows.get(0).getSpecInfo()).isEqualTo("默认规格"); assertThat(rows.get(0).getAmount()).isEqualByComparingTo("2.50");
        }
    }

    @Test
    void submitAfterParentWaitPersistsCurrentMetadataAndSkuDespiteOldSnapshot() throws Exception {
        jdbc.update("UPDATE product SET name='old-name',image='old-image' WHERE id=?", PRODUCT_ID);
        Long selected = selectedId();
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch oldSnapshot = new CountDownLatch(1);
        try {
            Future<?> submission = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.queryForObject("SELECT id FROM product WHERE id=? FOR UPDATE",Long.class,PRODUCT_ID);
                Future<?> pending = executor.submit(() -> asUser(() -> new TransactionTemplate(transactionManager).executeWithoutResult(submitStatus -> {
                    assertThat(jdbc.queryForObject("SELECT name FROM product WHERE id=?",String.class,PRODUCT_ID)).isEqualTo("old-name");
                    assertThat(jdbc.queryForObject("SELECT image FROM product WHERE id=?",String.class,PRODUCT_ID)).isEqualTo("old-image");
                    oldSnapshot.countDown();
                    var request = selectedRequest(selected);
                    request.setAmount(new BigDecimal("3.00"));
                    assertThat(orders.submit(request).getOrderAmount()).isEqualByComparingTo("3.00");
                })));
                try {
                    assertThat(oldSnapshot.await(10,TimeUnit.SECONDS)).isTrue();
                    awaitParentLockWait();
                } catch (Exception ex) { throw new IllegalStateException(ex); }
                assertThat(pending.isDone()).isFalse();
                jdbc.update("UPDATE product SET name='committed-name',image='committed-image' WHERE id=?", PRODUCT_ID);
                jdbc.update("UPDATE product_sku SET label='committed-label',price=3.00 WHERE id=199001");
                return pending;
            });
            submission.get(10,TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5,TimeUnit.SECONDS)).isTrue();
        }
        var saved = jdbc.queryForMap("SELECT name,image,sku_id,spec_info,amount FROM order_detail WHERE product_id=?",PRODUCT_ID);
        assertThat(saved.get("name")).isEqualTo("committed-name");
        assertThat(saved.get("image")).isEqualTo("committed-image");
        assertThat(((Number)saved.get("sku_id")).longValue()).isEqualTo(199001L);
        assertThat(saved.get("spec_info")).isEqualTo("committed-label");
        assertThat((BigDecimal)saved.get("amount")).isEqualByComparingTo("3.00");
    }
    private void awaitParentLockWait() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(),"root",MYSQL.getPassword());
             var statement = connection.createStatement()) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                try (var result = statement.executeQuery("SELECT COUNT(*) FROM performance_schema.data_lock_waits w "
                        + "JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID "
                        + "WHERE l.OBJECT_SCHEMA='sky_test' AND l.OBJECT_NAME='product' AND l.LOCK_DATA='99001'")) {
                    result.next();
                    if (result.getInt(1)>0) return;
                }
                Thread.sleep(20);
            }
            throw new AssertionError("Submission did not wait for the parent product lock");
        }
    }
    @Test
    void submitWaitsForParentAndUsesCommittedSkuQuote() throws Exception {
        submitWhileParentLocked("UPDATE product_sku SET price=3.00 WHERE id=199001",new BigDecimal("3.00"),true);
        assertThat(jdbc.queryForObject("SELECT amount FROM order_detail WHERE product_id=?",BigDecimal.class,PRODUCT_ID)).isEqualByComparingTo("3.00");
    }
    @Test
    void submitWaitsForParentAndRejectsChangedAmount() throws Exception {
        submitWhileParentLocked("UPDATE product_sku SET price=3.00 WHERE id=199001",new BigDecimal("2.50"),false);
        assertUntouched(10,1);
    }
    @Test
    void submitWaitsForParentAndRejectsDisabledSku() throws Exception {
        submitWhileParentLocked("UPDATE product_sku SET enabled=0 WHERE id=199001",new BigDecimal("2.50"),false);
        assertUntouched(10,1);
    }
    private void submitWhileParentLocked(String mutation,BigDecimal amount,boolean succeeds) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<?> future = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.queryForObject("SELECT id FROM product WHERE id=? FOR UPDATE",Long.class,PRODUCT_ID);
                Future<?> pending = executor.submit(() -> asUser(() -> {
                    started.countDown(); var request = selectedRequest(selectedId()); request.setAmount(amount);
                    if (succeeds) assertThat(orders.submit(request).getOrderAmount()).isEqualByComparingTo(amount);
                    else assertThatThrownBy(() -> orders.submit(request)).isInstanceOf(BaseException.class);
                }));
                try { assertThat(started.await(10,TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException ex) { throw new IllegalStateException(ex); }
                assertThatThrownBy(() -> pending.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                jdbc.update(mutation);
                return pending;
            });
            future.get(10,TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(5,TimeUnit.SECONDS)).isTrue(); }
    }

    @Test
    void repricingAfterSubmitLocksWaitsAndCannotChangeSnapshot() throws Exception {
        runDuringSubmission(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT id FROM product WHERE id=? FOR UPDATE",Long.class,PRODUCT_ID);
            jdbc.update("UPDATE product_sku SET price=3.00,label='edited' WHERE id=199001");
        }));
        assertThat(jdbc.queryForObject("SELECT amount FROM order_detail WHERE product_id=?",BigDecimal.class,PRODUCT_ID)).isEqualByComparingTo("2.50");
        assertThat(jdbc.queryForObject("SELECT spec_info FROM order_detail WHERE product_id=?",String.class,PRODUCT_ID)).isEqualTo("默认规格");
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=199001",Integer.class)).isEqualTo(9);
    }

    @Test
    void twoUsersCompeteForLastSkuAndLoserKeepsSelectedCart() throws Exception {
        jdbc.update("UPDATE product SET stock=1 WHERE id=?", PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock=1 WHERE id=199001");
        jdbc.update("INSERT INTO shopping_cart(user_id,product_id,sku_id,number,amount,create_time) VALUES(?,?,199001,1,2.50,NOW())",OTHER_USER_ID,PRODUCT_ID);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var futures = new java.util.ArrayList<Future<Boolean>>();
            for (long userId : List.of(USER_ID,OTHER_USER_ID)) futures.add(executor.submit(() -> {
                BaseContext.setCurrentId(userId);
                try {
                    Long cartId = jdbc.queryForObject("SELECT id FROM shopping_cart WHERE user_id=?",Long.class,userId);
                    barrier.await(10,TimeUnit.SECONDS);
                    try { orders.submit(selectedRequest(cartId)); return true; } catch (BaseException ex) { return false; }
                } finally { BaseContext.clear(); }
            }));
            assertThat(List.of(futures.get(0).get(10,TimeUnit.SECONDS),futures.get(1).get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(5,TimeUnit.SECONDS)).isTrue(); }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id IN(?,?)",Integer.class,USER_ID,OTHER_USER_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM shopping_cart WHERE user_id IN(?,?)",Integer.class,USER_ID,OTHER_USER_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=199001",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,PRODUCT_ID)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE sku_id=199001",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_operation WHERE order_id IN(SELECT id FROM orders WHERE user_id IN(?,?))",Integer.class,USER_ID,OTHER_USER_ID)).isZero();
    }

    @Test
    void failedSecondSkuRollsBackWholeOrderAndBothChosenRows() throws Exception {
        jdbc.update("UPDATE product_sku SET stock=0 WHERE id=199001");
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(199002,?,'red',2.50,5,1,0),(199003,?,'blue',2.50,5,1,0)",PRODUCT_ID,PRODUCT_ID);
        jdbc.update("UPDATE shopping_cart SET sku_id=199002 WHERE user_id=?",USER_ID);
        Long selected = selectedId();
        jdbc.update("INSERT INTO shopping_cart(user_id,product_id,sku_id,number,amount,create_time) VALUES(?,?,199003,1,2.50,NOW())",USER_ID,PRODUCT_ID);
        var ids = jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=? ORDER BY id",Long.class,USER_ID);
        Object service = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(inventory);
        var actual = (com.sky.inventory.internal.persistence.InventorySkuMapper)org.springframework.test.util.ReflectionTestUtils.getField(service,"skuMapper");
        var failing = org.mockito.Mockito.mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class,org.mockito.AdditionalAnswers.delegatesTo(actual));
        org.mockito.Mockito.doThrow(new IllegalStateException("second sku failed")).when(failing).adjustIfAvailable(199003L,-1);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"skuMapper",failing);
        int markersBefore = jdbc.queryForObject("SELECT COUNT(*) FROM stock_operation",Integer.class);
        try {
            asUser(() -> {
                var request = request(); request.setCartIds(ids); request.setAmount(new BigDecimal("5.00"));
                assertThatThrownBy(() -> orders.submit(request)).isInstanceOf(IllegalStateException.class);
            });
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(service,"skuMapper",actual); }
        assertUntouched(10,2);
        assertThat(jdbc.queryForList("SELECT stock FROM product_sku WHERE id IN(199002,199003) ORDER BY id",Integer.class)).containsExactly(5,5);
        assertThat(jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=? ORDER BY id",Long.class,USER_ID)).containsExactlyElementsOf(ids);
        assertThat(ids).contains(selected);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_operation",Integer.class)).isEqualTo(markersBefore);
    }

    @Test
    void legacyReorderCannotChooseDefaultWhenVariantsExist() {
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(199002,?,'red',2.50,0,1,0)",PRODUCT_ID);
        asUser(() -> {
            for (Long skuId : java.util.Arrays.asList(null,199001L)) {
                assertThatThrownBy(() -> cart.restore(List.of(OrderDetail.builder().productId(PRODUCT_ID).skuId(skuId).number(1).build())))
                        .isInstanceOf(BaseException.class);
            }
        });
        assertThat(jdbc.queryForObject("SELECT SUM(number) FROM shopping_cart WHERE user_id=?",Integer.class,USER_ID)).isEqualTo(1);
    }


    @Test
    void previewAndSubmitRejectSkuTotalBeyondDecimalLimit() {
        jdbc.update("UPDATE product_sku SET price=60000000.00 WHERE id=199001");
        jdbc.update("UPDATE shopping_cart SET number=2 WHERE user_id=?",USER_ID);
        asUser(() -> {
            var preview = new OrderPreviewDTO(); preview.setCartIds(List.of(selectedId()));
            assertThatThrownBy(() -> orders.preview(preview)).isInstanceOf(BaseException.class).hasMessageContaining("订单金额超出范围");
            var request = selectedRequest(selectedId()); request.setAmount(new BigDecimal("120000000.00"));
            assertThatThrownBy(() -> orders.submit(request)).isInstanceOf(BaseException.class).hasMessageContaining("订单金额超出范围");
        });
        assertUntouched(10,1);
    }


    @Test
    void rejectsAggregateQuantityBeyondClosureAuditRangeBeforeWrites() {
        int quantity = 1100000000;
        jdbc.update("UPDATE product SET stock=? WHERE id=?",quantity,PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET price=0.01,stock=? WHERE id=199001",quantity);
        jdbc.update("UPDATE shopping_cart SET number=? WHERE user_id=?",quantity,USER_ID);
        jdbc.update("INSERT INTO product(id,name,category_id,price,stock,status) VALUES(99002,'other high quantity',1,0.01,?,1)",quantity);
        jdbc.update("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES(199004,99002,'default',0.01,?,1,1)",quantity);
        jdbc.update("INSERT INTO shopping_cart(user_id,product_id,sku_id,number,amount,create_time) VALUES(?,99002,199004,?,0.01,NOW())",USER_ID,quantity);
        var ids = jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=? ORDER BY id",Long.class,USER_ID);
        int markers = jdbc.queryForObject("SELECT COUNT(*) FROM stock_operation",Integer.class);
        try {
            asUser(() -> {
                var preview = new OrderPreviewDTO(); preview.setCartIds(ids);
                assertThatThrownBy(() -> orders.preview(preview)).isInstanceOf(BaseException.class).hasMessageContaining("订单商品总数量超出范围");
                var request = request(); request.setCartIds(ids); request.setAmount(new BigDecimal("22000000.00"));
                assertThatThrownBy(() -> orders.submit(request)).isInstanceOf(BaseException.class).hasMessageContaining("订单商品总数量超出范围");
            });
            assertUntouched(quantity,2);
            assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=99002",Integer.class)).isEqualTo(quantity);
            assertThat(jdbc.queryForList("SELECT stock FROM product_sku WHERE id IN(199001,199004) ORDER BY id",Integer.class)).containsExactly(quantity,quantity);
            assertThat(jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=? ORDER BY id",Long.class,USER_ID)).containsExactlyElementsOf(ids);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_operation",Integer.class)).isEqualTo(markers);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_detail WHERE product_id=99002",Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE product_id=99002",Integer.class)).isZero();
        } finally {
            jdbc.update("DELETE FROM shopping_cart WHERE product_id=99002");
            jdbc.update("DELETE FROM product_sku WHERE product_id=99002");
            jdbc.update("DELETE FROM product WHERE id=99002");
        }
    }


    @Test
    void selectedSubsetOfDuplicateSkuRowsCanCheckout() {
        jdbc.update("UPDATE shopping_cart SET number=2 WHERE user_id=?",USER_ID); addUnselected();
        jdbc.update("UPDATE product SET stock=3 WHERE id=?",PRODUCT_ID);
        jdbc.update("UPDATE product_sku SET stock=3 WHERE id=199001");
        var ids = jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=? ORDER BY id",Long.class,USER_ID);
        asUser(() -> {
            assertThat(cart.listWithAvailability()).extracting("purchasable").containsExactly(true,true);
            var both = new OrderPreviewDTO(); both.setCartIds(ids);
            assertThatThrownBy(() -> orders.preview(both)).isInstanceOf(BaseException.class);
            var bothRequest = request(); bothRequest.setCartIds(ids); bothRequest.setAmount(new BigDecimal("10.00"));
            assertThatThrownBy(() -> orders.submit(bothRequest)).isInstanceOf(BaseException.class);
            assertUntouched(3,2);
            var one = new OrderPreviewDTO(); one.setCartIds(List.of(ids.get(0)));
            assertThat(orders.preview(one).getAmount()).isEqualByComparingTo("5.00");
            var oneRequest = selectedRequest(ids.get(0)); oneRequest.setAmount(new BigDecimal("5.00"));
            assertThat(orders.submit(oneRequest).getOrderAmount()).isEqualByComparingTo("5.00");
        });
        assertThat(jdbc.queryForObject("SELECT stock FROM product_sku WHERE id=199001",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,PRODUCT_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT SUM(number) FROM order_detail WHERE product_id=?",Integer.class,PRODUCT_ID)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT id FROM shopping_cart WHERE user_id=?",Long.class,USER_ID)).containsExactly(ids.get(1));
    }

    private Long selectedId() {return jdbc.queryForObject("SELECT id FROM shopping_cart WHERE user_id=?",Long.class,USER_ID);}
    private OrdersSubmitDTO selectedRequest(Long selected) {var dto=request();dto.setCartIds(List.of(selected));return dto;}
    private void addUnselected() {
        jdbc.update("INSERT INTO shopping_cart (sku_id,user_id,product_id,spec_info,number,amount,create_time) VALUES (199001,?,?,'color:blue',2,2.50,NOW())",USER_ID,PRODUCT_ID);
    }
    private void assertRemainingBlue() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM shopping_cart WHERE user_id=?",Integer.class,USER_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT spec_info FROM shopping_cart WHERE user_id=?",String.class,USER_ID)).isEqualTo("color:blue");
    }
    private void assertUntouched(int stock,int rows) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id=?",Integer.class,USER_ID)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_detail WHERE product_id=?",Integer.class,PRODUCT_ID)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE product_id=?",Integer.class,PRODUCT_ID)).isZero();
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,PRODUCT_ID)).isEqualTo(stock);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM shopping_cart WHERE user_id=?",Integer.class,USER_ID)).isEqualTo(rows);
    }
    private void runDuringSelectedSubmission(OrdersSubmitDTO request,Runnable action) throws Exception {
        CountDownLatch started=new CountDownLatch(1);
        runDuringSubmission(() -> {started.countDown();action.run();},started,request);
    }

    private void runDuringSubmission(Runnable competingAction) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        runDuringSubmission(() -> {
            started.countDown();
            competingAction.run();
        }, started);
    }

    private void runDuringSubmission(Runnable competingAction, CountDownLatch competitorStarted) throws Exception {
        runDuringSubmission(competingAction,competitorStarted,request());
    }

    private void runDuringSubmission(Runnable competingAction, CountDownLatch competitorStarted, OrdersSubmitDTO firstRequest) throws Exception {
        CountDownLatch beforeCommit = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        doAnswer(invocation -> {
            beforeCommit.countDown();
            assertThat(releaseCommit.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(events).publishOrderTimeout(anyString());
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> asUser(() -> orders.submit(firstRequest)));
            assertThat(beforeCommit.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> second = executor.submit(() -> asUser(competingAction));
            assertThat(competitorStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> second.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            releaseCommit.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            releaseCommit.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void asUser(Runnable action) {
        BaseContext.setCurrentId(USER_ID);
        try {
            action.run();
        } finally {
            BaseContext.clear();
        }
    }

    private OrdersSubmitDTO request() {
        OrdersSubmitDTO request = new OrdersSubmitDTO();
        request.setAmount(new BigDecimal("2.50"));
        request.setPayMethod(1);
        return request;
    }

    private void assertSubmittedOnce() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = ?", Integer.class, USER_ID))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, PRODUCT_ID))
                .isEqualTo(9);
    }
}
