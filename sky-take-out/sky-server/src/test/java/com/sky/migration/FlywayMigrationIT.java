package com.sky.migration;

import com.sky.support.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlywayMigrationIT extends IntegrationTestBase {

    private final List<String> databasesToDrop = new ArrayList<>();

    @AfterEach
    void dropTestDatabases() throws Exception {
        try (Connection connection = adminConnection();
             Statement statement = connection.createStatement()) {
            for (String database : databasesToDrop) {
                statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
            }
        }
    }

    @Test
    void migratesEmptyMySqlDatabaseToVersionTwelveAndRerunIsANoOp() throws Exception {
        String database = createDatabase();

        Flyway flyway = configuredFlyway(database);
        MigrateResult firstMigration = flyway.migrate();

        assertThat(firstMigration.success).isTrue();
        assertThat(firstMigration.migrationsExecuted).isEqualTo(12);
        assertThat(tableNames(database)).contains(
                "category", "employee", "id_segment", "memo", "order_detail", "orders",
                "payment_callback_log", "outbox_event", "message_consumption", "phone_model", "product", "product_location",
                "product_phone_model", "product_spec", "refund_request", "memo_reminder", "shopping_cart", "stock_alert",
                "stock_check_plan", "stock_check_record", "stock_log", "stock_operation", "user");
        assertThat(flyway.info().current().getVersion()).isEqualTo(MigrationVersion.fromVersion("12"));

        MigrateResult rerun = flyway.migrate();

        assertThat(rerun.success).isTrue();
        assertThat(rerun.migrationsExecuted).isZero();
        assertThat(flyway.info().applied())
                .extracting(MigrationInfo::getVersion)
                .containsExactly(MigrationVersion.fromVersion("1"), MigrationVersion.fromVersion("2"),
                        MigrationVersion.fromVersion("3"), MigrationVersion.fromVersion("4"), MigrationVersion.fromVersion("5"),
                        MigrationVersion.fromVersion("6"), MigrationVersion.fromVersion("7"), MigrationVersion.fromVersion("8"),
                        MigrationVersion.fromVersion("9"), MigrationVersion.fromVersion("10"), MigrationVersion.fromVersion("11"), MigrationVersion.fromVersion("12"));
        assertThat(migrationSuccess(database)).containsExactly(true, true, true, true, true, true, true, true, true, true, true, true);
    }

    @Test
    void baselinesPreloadedLegacySchemaAtVersionOneWithoutReplayingBaselineDdl() throws Exception {
        String database = createDatabase();
        try (Connection connection = connectionTo(database)) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/sky.sql"));
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT INTO memo (id, user_id, content) VALUES (1, 42, 'legacy memo')");
                statement.execute("INSERT INTO user (id) VALUES (1), (2)");
            }
        }

        Flyway flyway = configuredFlyway(database);
        MigrateResult migration = flyway.migrate();

        assertThat(migration.success).isTrue();
        assertThat(migration.migrationsExecuted).isEqualTo(11);
        assertThat(flyway.info().current().getVersion()).isEqualTo(MigrationVersion.fromVersion("12"));
        assertThat(tableNames(database)).contains(
                "category", "employee", "orders", "product", "stock_operation", "outbox_event", "message_consumption",
                "refund_request", "memo_reminder", "user");
        assertThat(migrationSuccess(database)).containsExactly(true, true, true, true, true, true, true, true, true, true, true, true);
        try (Connection connection = connectionTo(database);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT owner_type FROM memo WHERE id = 1")) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1)).isNull();
        }
        assertThat(rowCount(database, "SELECT COUNT(*) FROM user WHERE openid IS NULL")).isEqualTo(2);
    }

    @Test
    void duplicateLegacyIdentitiesBlockMigrationWithoutDeletingUsers() throws Exception {
        String database = createDatabase();
        migrateTo(database, "8");
        try (Connection connection = connectionTo(database); Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO user (openid) VALUES ('duplicate-openid'), ('duplicate-openid')");
        }
        assertThatThrownBy(() -> configuredFlyway(database).migrate())
                .isInstanceOf(org.flywaydb.core.api.FlywayException.class);
        assertThat(rowCount(database, "SELECT COUNT(*) FROM user WHERE openid='duplicate-openid'")).isEqualTo(2);
    }

    @Test
    void duplicateLegacyChecksBlockMigrationWithoutDeletingRecords() throws Exception {
        String database = createDatabase();
        migrateTo(database, "9");
        try (Connection connection = connectionTo(database); Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO stock_check_record "
                    + "(plan_id, product_id, system_stock, actual_stock, diff_quantity, status, create_time) "
                    + "VALUES (1, 1, 10, 12, 2, 0, NOW()), (1, 1, 10, 12, 2, 0, NOW())");
        }
        assertThatThrownBy(() -> configuredFlyway(database).migrate())
                .isInstanceOf(org.flywaydb.core.api.FlywayException.class);
        assertThat(rowCount(database, "SELECT COUNT(*) FROM stock_check_record WHERE plan_id=1 AND product_id=1"))
                .isEqualTo(2);
    }

    @Test
    void skuBackfillPreservesLegacyRows() throws Exception {
        String database = createDatabase();
        migrateTo(database, "10");
        try (Connection connection = connectionTo(database); Statement sql = connection.createStatement()) {
            sql.execute("INSERT INTO product(id,name,category_id,price,stock) VALUES(777,'sku migration',1,99.90,10),(778,'null stock',1,0,NULL),(779,'negative price',1,-1,0)");
            sql.execute("INSERT INTO product_spec(product_id,spec_name,spec_value,spec_stock) VALUES(777,'color','black',10),(777,'capacity','128GB',10)");
            sql.execute("INSERT INTO shopping_cart(id,user_id,product_id,spec_info,number,amount) VALUES(7701,1,777,'black',2,99.90),(7702,1,777,'128GB',1,88.80),(7703,1,9999,'orphan',1,1)");
            sql.execute("INSERT INTO order_detail(id,order_id,product_id,name,image,spec_info,number,amount) VALUES(7701,77,777,'old name','old image','old spec',2,88.80)");
            sql.execute("INSERT INTO stock_check_record(plan_id,product_id,system_stock,actual_stock,diff_quantity,status,create_time) VALUES(77,777,10,12,2,0,NOW()),(77,9999,4,5,1,0,NOW())");
            sql.execute("INSERT INTO stock_operation(order_id,action_key,outcome,create_time) VALUES(77,'ORDER_CLOSED','SUCCESS',NOW())");
        }
        assertThat(migrateTo(database, "11").migrationsExecuted).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM product_sku WHERE product_id=777")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT SUM(stock) FROM product_sku WHERE product_id=777")).isEqualTo(10);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM shopping_cart WHERE (id=7701 AND spec_info='black' AND number=2 AND amount=99.90) OR (id=7702 AND spec_info='128GB' AND number=1 AND amount=88.80)")).isEqualTo(2);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM shopping_cart WHERE id IN(7701,7702) AND sku_id IS NOT NULL")).isEqualTo(2);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM shopping_cart WHERE id=7703 AND sku_id IS NULL")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM order_detail WHERE id=7701 AND sku_id IS NULL AND name='old name' AND image='old image' AND spec_info='old spec' AND amount=88.80 AND number=2")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM stock_check_record WHERE product_id=9999 AND sku_id IS NULL AND status=0")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM stock_check_record WHERE product_id=777 AND sku_id IS NOT NULL AND status=0")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM stock_operation WHERE order_id=77 AND action_key='ORDER_CLOSED'")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM product p JOIN product_sku s ON p.id=s.product_id WHERE p.id=778 AND p.stock=0 AND s.stock=0 AND s.enabled=0")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM product_sku WHERE product_id=779 AND price=-1 AND enabled=0")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema='"+database+"' AND table_name='product_sku' AND constraint_name IN('ck_sku_stock','uk_sku_default','uk_sku_product_label')")).isEqualTo(3);
        assertThat(migrateTo(database, "11").migrationsExecuted).isZero();
        assertThat(rowCount(database,"SELECT SUM(stock) FROM product_sku WHERE product_id=777")).isEqualTo(10);
    }

    @Test
    void realMyBatisProjectionAndSkuMetadataPreserveStock() throws Exception {
        String database = createDatabase();
        configuredFlyway(database).migrate();
        try (Connection connection = connectionTo(database); Statement sql = connection.createStatement()) {
            sql.execute("INSERT INTO product(id,name,category_id,price,stock,status) VALUES(777,'projection',1,99.90,3,1)");
        }
        org.springframework.jdbc.datasource.DriverManagerDataSource source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                jdbcUrl(database), MYSQL.getUsername(), MYSQL.getPassword());
        org.mybatis.spring.SqlSessionFactoryBean factory = new org.mybatis.spring.SqlSessionFactoryBean();
        factory.setDataSource(source);
        org.apache.ibatis.session.Configuration config = new org.apache.ibatis.session.Configuration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(com.sky.product.internal.persistence.ProductMapper.class);
        config.addMapper(com.sky.product.internal.persistence.ProductSkuMapper.class);
        config.addMapper(com.sky.inventory.internal.persistence.StockLogMapper.class);
        factory.setConfiguration(config);
        factory.setMapperLocations(new ClassPathResource("mapper/ProductMapper.xml"), new ClassPathResource("mapper/ProductSkuMapper.xml"), new ClassPathResource("mapper/StockLogMapper.xml"));
        try (org.apache.ibatis.session.SqlSession session = factory.getObject().openSession(false)) {
            com.sky.product.internal.persistence.ProductMapper products = session.getMapper(com.sky.product.internal.persistence.ProductMapper.class);
            com.sky.product.internal.persistence.ProductSkuMapper skus = session.getMapper(com.sky.product.internal.persistence.ProductSkuMapper.class);
            assertThat(products.selectProductById(777L).getStatus()).isEqualTo(1);
            assertThat(products.selectProductById(777L).getPrice()).isEqualByComparingTo("99.90");
            assertThat(products.selectProductForUpdate(777L).getStatus()).isEqualTo(1);
            com.sky.entity.ProductSku sku = com.sky.entity.ProductSku.builder().productId(777L).label("default")
                    .price(new java.math.BigDecimal("99.90")).stock(3).enabled(1).isDefault(1).build();
            skus.insert(sku);
            assertThat(sku.getId()).isPositive();
            assertThat(skus.findByProductIdsForUpdate(List.of(777L))).hasSize(1);
            assertThat(skus.selectByIdForUpdate(sku.getId()).getStock()).isEqualTo(3);
            sku.setLabel("renamed"); sku.setPrice(new java.math.BigDecimal("129.90")); sku.setStock(999);
            skus.updateMetadata(sku);
            session.clearCache();
            assertThat(skus.selectById(sku.getId()).getStock()).isEqualTo(3);
            assertThat(skus.selectById(sku.getId()).getLabel()).isEqualTo("renamed");
            assertThat(skus.selectById(sku.getId()).getPrice()).isEqualByComparingTo("129.90");
            assertThat(skus.countReferences(List.of(777L))).isZero();
            products.updateSkuTotals(777L, sku.getPrice(), 3);
            session.commit();
        }
        try (org.apache.ibatis.session.SqlSession session = factory.getObject().openSession(false)) {
            com.sky.product.internal.persistence.ProductSkuMapper skus = session.getMapper(com.sky.product.internal.persistence.ProductSkuMapper.class);
            session.getConnection().setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            session.getConnection().setAutoCommit(false);
            assertThat(skus.findByProductIds(List.of(777L))).hasSize(1); // Establish repeatable-read snapshot.
            try (Connection connection = connectionTo(database); Statement sql = connection.createStatement()) {
                sql.execute("INSERT INTO product_sku(product_id,label,price,stock,enabled,is_default) VALUES(777,'new variant',2,0,1,0)");
            }
            session.getMapper(com.sky.product.internal.persistence.ProductMapper.class).selectProductForUpdate(777L);
            session.clearCache();
            assertThat(skus.findByProductIds(List.of(777L))).hasSize(1);
            assertThat(skus.findByProductIdsForUpdate(List.of(777L))).hasSize(2);
            session.getConnection().rollback();
        }
        org.mybatis.spring.SqlSessionTemplate managedSession = new org.mybatis.spring.SqlSessionTemplate(factory.getObject());
        com.sky.product.internal.application.ProductServiceImpl service = new com.sky.product.internal.application.ProductServiceImpl();
        org.springframework.test.util.ReflectionTestUtils.setField(service,"productMapper",managedSession.getMapper(com.sky.product.internal.persistence.ProductMapper.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"productSkuMapper",managedSession.getMapper(com.sky.product.internal.persistence.ProductSkuMapper.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"productSpecMapper",org.mockito.Mockito.mock(com.sky.product.internal.persistence.ProductSpecMapper.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"productPhoneModelMapper",org.mockito.Mockito.mock(com.sky.product.internal.persistence.ProductPhoneModelMapper.class));
        com.sky.inventory.internal.application.StockServiceImpl stock = new com.sky.inventory.internal.application.StockServiceImpl();
        com.sky.inventory.internal.persistence.StockLogMapper realLogs = managedSession.getMapper(com.sky.inventory.internal.persistence.StockLogMapper.class);
        com.sky.inventory.internal.persistence.StockLogMapper failingLogs = org.mockito.Mockito.mock(com.sky.inventory.internal.persistence.StockLogMapper.class, org.mockito.AdditionalAnswers.delegatesTo(realLogs));
        org.mockito.Mockito.doAnswer(call -> {
            com.sky.entity.StockLog log = call.getArgument(0);
            if(log.getChangeQuantity()==7) throw new IllegalStateException("injected second log failure");
            realLogs.insert(log); return null;
        }).when(failingLogs).insert(org.mockito.ArgumentMatchers.any());
        org.springframework.test.util.ReflectionTestUtils.setField(stock,"stockLogMapper",failingLogs);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"inventoryService",stock);
        com.sky.dto.ProductDTO dto = new com.sky.dto.ProductDTO();dto.setName("rollback creation");dto.setCategoryId(1L);
        List<com.sky.dto.ProductSkuDTO> inputs = new ArrayList<>();
        for(int quantity:List.of(3,7)) {
            com.sky.dto.ProductSkuDTO input = new com.sky.dto.ProductSkuDTO();input.setLabel("variant"+quantity);
            input.setPrice(java.math.BigDecimal.ONE);input.setEnabled(1);input.setInitialStock(quantity);inputs.add(input);
        }
        dto.setSkus(inputs);
        org.springframework.transaction.support.TransactionTemplate transaction = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> service.save(dto))).isInstanceOf(IllegalStateException.class)
                .hasMessage("injected second log failure");
        assertThat(rowCount(database,"SELECT COUNT(*) FROM product WHERE name='rollback creation'")).isZero();
        assertThat(rowCount(database,"SELECT COUNT(*) FROM product_sku WHERE product_id<>777")).isZero();
        assertThat(rowCount(database,"SELECT COUNT(*) FROM stock_log")).isZero();
        try (Connection connection = connectionTo(database); Statement sql = connection.createStatement()) {
            sql.execute("INSERT INTO shopping_cart(user_id,product_id,amount) VALUES(1,777,99.90)");
            assertThatThrownBy(() -> sql.execute("INSERT INTO product_sku(product_id,label,price,stock,enabled,is_default) VALUES(777,'second default',1,0,1,1)"))
                    .isInstanceOf(java.sql.SQLException.class);
            assertThatThrownBy(() -> sql.execute("UPDATE product_sku SET stock=-1 WHERE product_id=777"))
                    .isInstanceOf(java.sql.SQLException.class);
        }
        try (org.apache.ibatis.session.SqlSession session = factory.getObject().openSession(false)) {
            assertThat(session.getMapper(com.sky.product.internal.persistence.ProductSkuMapper.class).countReferences(List.of(777L))).isEqualTo(1);
        }
    }

    @Test
    void skuBackfillIgnoresAttributeStockAndRerunDoesNotDuplicate() throws Exception {
        String database = createDatabase();
        migrateTo(database, "10");
        try (Connection connection = connectionTo(database); Statement sql = connection.createStatement()) {
            sql.execute("INSERT INTO product(id,name,category_id,price,stock) VALUES(777,'sku migration',1,99.90,10)");
            sql.execute("INSERT INTO product_spec(product_id,spec_name,spec_value,spec_stock) VALUES(777,'颜色','黑色',10),(777,'容量','128GB',10)");
        }
        assertThat(migrateTo(database, "11").migrationsExecuted).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM product_sku WHERE product_id=777")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT stock FROM product_sku WHERE product_id=777 AND is_default=1")).isEqualTo(10);
        assertThat(migrateTo(database, "11").migrationsExecuted).isZero();
        assertThat(rowCount(database,"SELECT SUM(stock) FROM product_sku WHERE product_id=777")).isEqualTo(10);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void skuLabelsSwapWithoutChangingIdentityOrInventory(boolean reverse) throws Exception {
        verifySkuLabelEdit(reverse, true, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void newSkuReusesReleasedLabelRegardlessOfRequestOrder(boolean newFirst) throws Exception {
        verifySkuLabelEdit(newFirst, false, false);
    }

    @Test
    void stagedSkuLabelsRollBackWithFinalWriteFailure() throws Exception {
        verifySkuLabelEdit(false, true, true);
    }

    private void verifySkuLabelEdit(boolean reverse, boolean swap, boolean injectFailure) throws Exception {
        String database = createDatabase();
        configuredFlyway(database).migrate();
        try (Connection connection = connectionTo(database); Statement sql = connection.createStatement()) {
            sql.execute("INSERT INTO product(id,name,category_id,price,stock,status) VALUES(777,'rename labels',1,99.90,10,0)");
            sql.execute("INSERT INTO product_sku(id,product_id,label,price,stock,enabled,is_default) VALUES"
                    + "(770,777,'默认规格',0,0,0,1),(771,777,'black',99.90,3,1,0),(772,777,'white',129.90,7,1,0)");
        }
        org.springframework.jdbc.datasource.DriverManagerDataSource source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                jdbcUrl(database), MYSQL.getUsername(), MYSQL.getPassword());
        org.mybatis.spring.SqlSessionFactoryBean factory = new org.mybatis.spring.SqlSessionFactoryBean();
        factory.setDataSource(source);
        org.apache.ibatis.session.Configuration config = new org.apache.ibatis.session.Configuration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(com.sky.product.internal.persistence.ProductMapper.class);
        config.addMapper(com.sky.product.internal.persistence.ProductSkuMapper.class);
        factory.setConfiguration(config);
        factory.setMapperLocations(new ClassPathResource("mapper/ProductMapper.xml"), new ClassPathResource("mapper/ProductSkuMapper.xml"));
        org.mybatis.spring.SqlSessionTemplate session = new org.mybatis.spring.SqlSessionTemplate(factory.getObject());
        com.sky.product.internal.persistence.ProductSkuMapper realSkus = session.getMapper(com.sky.product.internal.persistence.ProductSkuMapper.class);
        com.sky.product.internal.persistence.ProductSkuMapper skuMapper = realSkus;
        if (injectFailure) {
            skuMapper = org.mockito.Mockito.mock(com.sky.product.internal.persistence.ProductSkuMapper.class, org.mockito.AdditionalAnswers.delegatesTo(realSkus));
            org.mockito.Mockito.doAnswer(call -> {
                com.sky.entity.ProductSku row = call.getArgument(0);
                if (row.getId().equals(772L)) throw new IllegalStateException("injected final label failure");
                realSkus.updateMetadata(row); return null;
            }).when(skuMapper).updateMetadata(org.mockito.ArgumentMatchers.any());
        }
        com.sky.product.internal.application.ProductServiceImpl service = new com.sky.product.internal.application.ProductServiceImpl();
        org.springframework.test.util.ReflectionTestUtils.setField(service, "productMapper", session.getMapper(com.sky.product.internal.persistence.ProductMapper.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "productSkuMapper", skuMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "productSpecMapper", org.mockito.Mockito.mock(com.sky.product.internal.persistence.ProductSpecMapper.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "productPhoneModelMapper", org.mockito.Mockito.mock(com.sky.product.internal.persistence.ProductPhoneModelMapper.class));
        com.sky.dto.ProductDTO dto = new com.sky.dto.ProductDTO(); dto.setId(777L);
        List<com.sky.dto.ProductSkuDTO> rows = new ArrayList<>();
        rows.add(skuLabelInput(770L, "默认规格", "0", 0));
        rows.add(skuLabelInput(771L, swap ? "white" : "renamed black", "99.90", 1));
        rows.add(skuLabelInput(772L, swap ? "black" : "white", "129.90", 1));
        if (!swap) rows.add(skuLabelInput(null, "black", "109.90", 1));
        if (reverse) java.util.Collections.reverse(rows);
        dto.setSkus(rows);
        org.springframework.transaction.support.TransactionTemplate transaction = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        if (injectFailure) {
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> service.update(dto)))
                    .isInstanceOf(IllegalStateException.class).hasMessage("injected final label failure");
        } else {
            transaction.executeWithoutResult(status -> service.update(dto));
        }
        List<com.sky.entity.ProductSku> saved = realSkus.findByProductIds(List.of(777L));
        assertThat(saved).extracting(com.sky.entity.ProductSku::getId).contains(770L, 771L, 772L);
        assertThat(saved).extracting(com.sky.entity.ProductSku::getLabel).doesNotHaveDuplicates();
        assertThat(saved.stream().filter(row -> row.getId().equals(770L)).findFirst().orElseThrow().getIsDefault()).isEqualTo(1);
        assertThat(saved.stream().filter(row -> row.getId().equals(771L)).findFirst().orElseThrow().getStock()).isEqualTo(3);
        assertThat(saved.stream().filter(row -> row.getId().equals(772L)).findFirst().orElseThrow().getStock()).isEqualTo(7);
        assertThat(rowCount(database,"SELECT stock FROM product WHERE id=777")).isEqualTo(10);
        if (injectFailure) {
            assertThat(saved).hasSize(3);
            assertThat(saved).extracting(com.sky.entity.ProductSku::getLabel).containsExactly("默认规格", "black", "white");
        } else {
            assertThat(saved.stream().filter(row -> row.getId().equals(771L)).findFirst().orElseThrow().getLabel()).isEqualTo(swap ? "white" : "renamed black");
            assertThat(saved.stream().filter(row -> row.getId().equals(772L)).findFirst().orElseThrow().getLabel()).isEqualTo(swap ? "black" : "white");
            assertThat(saved).hasSize(swap ? 3 : 4);
            if (!swap) assertThat(saved.stream().filter(row -> row.getLabel().equals("black")).findFirst().orElseThrow().getStock()).isZero();
        }
    }

    private com.sky.dto.ProductSkuDTO skuLabelInput(Long id, String label, String price, int enabled) {
        com.sky.dto.ProductSkuDTO row = new com.sky.dto.ProductSkuDTO();
        row.setId(id); row.setLabel(label); row.setPrice(new java.math.BigDecimal(price)); row.setEnabled(enabled);
        return row;
    }

    @Test
    void duplicateHistoricalOrderNumbersBlockV12WithoutDeletingRows() throws Exception {
        String database=createDatabase(); migrateTo(database,"11");
        try (Connection c=connectionTo(database); Statement sql=c.createStatement()) {
            sql.execute("INSERT INTO orders(id,number,status,user_id,amount,order_time) VALUES(8801,'duplicate-order',1,1,1.23,NOW()),(8802,'duplicate-order',1,2,4.56,NOW())");
        }
        assertThatThrownBy(() -> configuredFlyway(database).migrate()).isInstanceOf(org.flywaydb.core.api.FlywayException.class);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM orders WHERE (id=8801 AND number='duplicate-order' AND amount=1.23) OR (id=8802 AND number='duplicate-order' AND amount=4.56)")).isEqualTo(2);
        assertThat(rowCount(database,"SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema='"+database+"' AND table_name='shopping_cart' AND column_name='name'")).isEqualTo(32);
    }

    @Test
    void uniqueOrderNumbersRejectSecondInsert() throws Exception {
        String database=createDatabase(); configuredFlyway(database).migrate();
        try (Connection c=connectionTo(database); Statement sql=c.createStatement()) {
            sql.execute("INSERT INTO orders(number,status,user_id,amount,order_time) VALUES('unique-order',1,1,1.23,NOW())");
            assertThatThrownBy(() -> sql.execute("INSERT INTO orders(number,status,user_id,amount,order_time) VALUES('unique-order',1,2,4.56,NOW())"))
                    .isInstanceOf(java.sql.SQLIntegrityConstraintViolationException.class);
        }
    }

    @Test
    void v12PreservesHistoryAndStoresHundredCharacterSnapshots() throws Exception {
        String database=createDatabase(); migrateTo(database,"11");
        try (Connection c=connectionTo(database); Statement sql=c.createStatement()) {
            sql.execute("INSERT INTO shopping_cart(id,user_id,product_id,name,number,amount) VALUES(8801,1,1,'old cart',2,1.23)");
            sql.execute("INSERT INTO order_detail(id,order_id,product_id,name,number,amount) VALUES(8801,1,1,'old detail',3,4.56)");
        }
        configuredFlyway(database).migrate();
        assertThat(rowCount(database,"SELECT COUNT(*) FROM shopping_cart WHERE id=8801 AND name='old cart' AND number=2 AND amount=1.23 AND sku_id IS NULL")).isEqualTo(1);
        assertThat(rowCount(database,"SELECT COUNT(*) FROM order_detail WHERE id=8801 AND name='old detail' AND number=3 AND amount=4.56 AND sku_id IS NULL")).isEqualTo(1);
        for(String table:List.of("shopping_cart","order_detail")) {
            for(String name:List.of("a".repeat(33),"机".repeat(100))) {
                try(Connection c=connectionTo(database); var update=c.prepareStatement("UPDATE "+table+" SET name=? WHERE id=8801")) {
                    update.setString(1,name); assertThat(update.executeUpdate()).isEqualTo(1);
                    try(Statement sql=c.createStatement(); ResultSet rows=sql.executeQuery("SELECT name FROM "+table+" WHERE id=8801")) {
                        assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo(name);
                    }
                }
            }
        }
    }

    private MigrateResult migrateTo(String database, String version) {
        return Flyway.configure().dataSource(jdbcUrl(database), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration").target(version).load().migrate();
    }

    private int rowCount(String database, String query) throws Exception {
        try (Connection connection = connectionTo(database); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(query)) {
            assertThat(rows.next()).isTrue();
            return rows.getInt(1);
        }
    }

    private Flyway configuredFlyway(String database) {
        return Flyway.configure()
                .dataSource(jdbcUrl(database), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion(MigrationVersion.fromVersion("1"))
                .validateOnMigrate(true)
                .load();
    }

    private String createDatabase() throws Exception {
        String database = "flyway_it_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = adminConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + database + "`");
            statement.execute("GRANT ALL PRIVILEGES ON `" + database + "`.* TO '" + MYSQL.getUsername() + "'@'%'");
        }
        databasesToDrop.add(database);
        return database;
    }

    private List<String> tableNames(String database) throws Exception {
        List<String> tableNames = new ArrayList<>();
        try (Connection connection = connectionTo(database);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT table_name FROM information_schema.tables "
                     + "WHERE table_schema = '" + database + "' ORDER BY table_name")) {
            while (resultSet.next()) {
                tableNames.add(resultSet.getString(1));
            }
        }
        return tableNames;
    }

    private List<Boolean> migrationSuccess(String database) throws Exception {
        List<Boolean> success = new ArrayList<>();
        try (Connection connection = connectionTo(database);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT success FROM `flyway_schema_history` ORDER BY installed_rank")) {
            while (resultSet.next()) {
                success.add(resultSet.getBoolean(1));
            }
        }
        return success;
    }

    private Connection connectionTo(String database) throws Exception {
        return DriverManager.getConnection(jdbcUrl(database), MYSQL.getUsername(), MYSQL.getPassword());
    }

    private Connection adminConnection() throws Exception {
        return DriverManager.getConnection(jdbcUrl(""), "root", MYSQL.getPassword());
    }

    private String jdbcUrl(String database) {
        return "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/" + database;
    }
}
