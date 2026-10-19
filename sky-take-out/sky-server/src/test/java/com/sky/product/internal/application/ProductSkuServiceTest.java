package com.sky.product.internal.application;

import com.sky.dto.*;
import com.sky.entity.*;
import com.sky.exception.BaseException;
import com.sky.inventory.api.InventoryService;
import com.sky.product.internal.persistence.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductSkuServiceTest {
    ProductServiceImpl service;
    ProductMapper products;
    ProductSkuMapper skus;
    InventoryService inventory;
    long nextSkuId;
    @BeforeEach void setup() {
        service=new ProductServiceImpl(); products=mock(ProductMapper.class); skus=mock(ProductSkuMapper.class); inventory=mock(InventoryService.class);
        ReflectionTestUtils.setField(service,"productMapper",products);
        ReflectionTestUtils.setField(service,"productSkuMapper",skus);
        ReflectionTestUtils.setField(service,"inventoryService",inventory);
        ReflectionTestUtils.setField(service,"productSpecMapper",mock(ProductSpecMapper.class));
        ReflectionTestUtils.setField(service,"productPhoneModelMapper",mock(ProductPhoneModelMapper.class));
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(0).price(new BigDecimal("99.90")).stock(10).build());
        doAnswer(a->{Product p=a.getArgument(0);p.setId(7L);return null;}).when(products).insertProduct(any());
        doAnswer(a->{ProductSku s=a.getArgument(0);if(s.getId()==null)s.setId(++nextSkuId);return null;}).when(skus).insert(any());
    }
    ProductSkuDTO row(Long id,String label,String price,Integer stock) {
        ProductSkuDTO r=new ProductSkuDTO();r.setId(id);r.setLabel(label);r.setPrice(new BigDecimal(price));r.setEnabled(1);r.setInitialStock(stock);return r;
    }
    ProductSku existing(long id,int def,int stock,String price) {
        return ProductSku.builder().id(id).productId(7L).label(def==1?"默认规格":"sku"+id).price(new BigDecimal(price)).stock(stock).enabled(def==1?0:1).isDefault(def).build();
    }
    ProductDTO dto(List<ProductSkuDTO> rows) {ProductDTO d=new ProductDTO();d.setId(7L);d.setName("item");d.setStock(999);d.setPrice(new BigDecimal("1"));d.setSkus(rows);return d;}
    @Test void createsIndependentPricesAndInitialLogs() {
        service.save(dto(List.of(row(null,"black / 128GB","99.90",3),row(null,"white / 256GB","129.90",7))));
        ArgumentCaptor<ProductSku> rows=ArgumentCaptor.forClass(ProductSku.class);verify(skus,times(3)).insert(rows.capture());
        assertThat(rows.getAllValues()).extracting(ProductSku::getStock).containsExactly(0,3,7);
        assertThat(rows.getAllValues()).extracting(ProductSku::getPrice).contains(new BigDecimal("99.90"),new BigDecimal("129.90"));
        ArgumentCaptor<Product> saved=ArgumentCaptor.forClass(Product.class);verify(products).insertProduct(saved.capture());
        assertThat(saved.getValue().getStock()).isEqualTo(10);assertThat(saved.getValue().getPrice()).isEqualByComparingTo("99.90");
        verify(inventory).initializeSkuStockLogs(rows.getAllValues());
    }
    @Test void separatePricesAndStableIds() {
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(existing(70,1,0,"0"),existing(71,0,3,"99.90"),existing(72,0,7,"129.90")));
        ProductSkuDTO def=row(70L,"默认规格","0",null);def.setEnabled(0);
        service.update(dto(List.of(def,row(71L,"black renamed","99.90",null),row(72L,"white","129.90",null))));
        ArgumentCaptor<ProductSku> rows=ArgumentCaptor.forClass(ProductSku.class);verify(skus,times(3)).updateMetadata(rows.capture());
        assertThat(rows.getAllValues()).extracting(ProductSku::getId).containsExactly(70L,71L,72L);
        assertThat(rows.getAllValues()).extracting(ProductSku::getStock).containsExactly(0,3,7);
        ArgumentCaptor<Product> saved=ArgumentCaptor.forClass(Product.class);verify(products).updateProduct(saved.capture());assertThat(saved.getValue().getStock()).isNull();assertThat(saved.getValue().getPrice()).isEqualByComparingTo("99.90");
    }
    @Test void rejectsInvalidOrForeignRowsAtomically() {
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(existing(70,1,10,"99.90")));
        for(List<ProductSkuDTO> rows:List.of(List.of(row(99L,"foreign","1",null)),List.of(row(70L,"black","1",null),row(null," black ","2",0)),List.of(row(70L,"default","1",null),row(70L,"other","2",null)),Collections.<ProductSkuDTO>emptyList())) {
            assertThatThrownBy(()->service.update(dto(rows))).isInstanceOf(BaseException.class);
        }
        verify(products,never()).updateProduct(any());verify(skus,never()).insert(any());verify(skus,never()).updateMetadata(any());
    }
    @ParameterizedTest @ValueSource(strings={"-0.01","0.001","100000000.00","0"}) void rejectsBadPricesBeforeWrites(String price) {
        assertThatThrownBy(()->service.save(dto(List.of(row(null,"black",price,0))))).isInstanceOf(BaseException.class);verify(products,never()).insertProduct(any());
    }
    @ParameterizedTest @ValueSource(strings={"","   ","xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"}) void rejectsBadLabelsBeforeWrites(String label) {
        assertThatThrownBy(()->service.save(dto(List.of(row(null,label,"1",0))))).isInstanceOf(BaseException.class);verify(products,never()).insertProduct(any());
    }
    @Test void acceptsDisabledZeroAndMaximumPriceWithZeroStock() {
        ProductSkuDTO zero=row(null,"disabled","0",0);zero.setEnabled(0);
        service.save(dto(List.of(zero,row(null,"max","99999999.99",0))));
        verify(skus,times(3)).insert(any());
    }
    @Test void rejectsInitialStockOnExistingAndStartsNewVariantAtZero() {
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(existing(70,1,10,"99.90")));
        assertThatThrownBy(()->service.update(dto(List.of(row(70L,"default","99.90",0))))).isInstanceOf(BaseException.class);
        assertThatThrownBy(()->service.update(dto(List.of(row(70L,"default","99.90",null),row(null,"variant","2",1))))).isInstanceOf(BaseException.class);
        service.update(dto(List.of(row(70L,"default","99.90",null),row(null,"variant","2",null))));
        ArgumentCaptor<ProductSku> created=ArgumentCaptor.forClass(ProductSku.class);verify(skus).insert(created.capture());assertThat(created.getValue().getStock()).isZero();
        ArgumentCaptor<ProductSku> updated=ArgumentCaptor.forClass(ProductSku.class);verify(skus).updateMetadata(updated.capture());assertThat(updated.getValue().getId()).isEqualTo(70L);assertThat(updated.getValue().getEnabled()).isZero();assertThat(updated.getValue().getStock()).isEqualTo(10);
    }
    @Test void disablePreservesIdentityAndBlocksDelete() {
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(existing(70,1,0,"1"),existing(71,0,0,"2")));
        ProductSkuDTO def=row(70L,"default","1",null), variant=row(71L,"disabled","2",null);variant.setEnabled(0);
        service.update(dto(List.of(def,variant)));
        ArgumentCaptor<ProductSku> rows=ArgumentCaptor.forClass(ProductSku.class);verify(skus,times(2)).updateMetadata(rows.capture());assertThat(rows.getAllValues()).extracting(ProductSku::getId).containsExactly(70L,71L);assertThat(rows.getAllValues().get(1).getEnabled()).isZero();
        when(skus.countReferences(List.of(7L))).thenReturn(1L);assertThatThrownBy(()->service.delete(List.of(7L))).isInstanceOf(BaseException.class);
        when(skus.countReferences(List.of(7L))).thenReturn(0L);when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(existing(70,1,1,"1")));
        assertThatThrownBy(()->service.delete(List.of(7L))).isInstanceOf(BaseException.class);verify(products,never()).deleteByIds(any());
    }
    @Test void rejectsOverflowAndInvalidCreationIdentity() {
        assertThatThrownBy(()->service.save(dto(List.of(row(null,"a","1",Integer.MAX_VALUE),row(null,"b","1",1))))).isInstanceOf(BaseException.class);
        assertThatThrownBy(()->service.save(dto(List.of(row(70L,"a","1",0))))).isInstanceOf(BaseException.class);
        assertThatThrownBy(()->service.save(dto(List.of(row(null,"a","1",-1))))).isInstanceOf(BaseException.class);
        verify(products,never()).insertProduct(any());
    }
    @Test void legacyDefaultPriceUpdatesButExplicitTopPriceIsIgnored() {
        ProductSku def=existing(70,1,10,"99.90");def.setEnabled(1);
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(def));
        ProductDTO input=dto(null);input.setPrice(new BigDecimal("119.90"));service.update(input);
        verify(products).updateSkuTotals(7L,new BigDecimal("119.90"),10);
        clearInvocations(products,skus);
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(existing(70,1,3,"99.90"),existing(71,0,7,"129.90")));
        service.update(dto(null));verify(products).updateSkuTotals(7L,new BigDecimal("129.90"),10);
    }
    @Test void metadataCacheInvalidatesTransactionAwareListsAfterCommit() throws Exception {
        var cache = transactionAwareCache(new org.springframework.cache.concurrent.ConcurrentMapCache(com.sky.constant.CacheConstant.PRODUCT_CACHE));
        cache.put("category:1", "old SKU price");
        cache.put("phoneModel:2", "old SKU price");
        transaction().executeWithoutResult(status -> {
            service.startOrStop(0,7L);
            assertThat(cache.get("category:1",String.class)).isEqualTo("old SKU price");
            assertThat(cache.get("phoneModel:2",String.class)).isEqualTo("old SKU price");
        });
        assertThat(cache.get("category:1")).isNull();
        assertThat(cache.get("phoneModel:2")).isNull();
    }
    @Test void metadataRollbackPreservesTransactionAwareLists() throws Exception {
        var cache = transactionAwareCache(new org.springframework.cache.concurrent.ConcurrentMapCache(com.sky.constant.CacheConstant.PRODUCT_CACHE));
        cache.put("category:1", "old SKU price");
        cache.put("phoneModel:2", "old SKU price");
        transaction().executeWithoutResult(status -> {
            service.startOrStop(0,7L);
            status.setRollbackOnly();
        });
        assertThat(cache.get("category:1",String.class)).isEqualTo("old SKU price");
        assertThat(cache.get("phoneModel:2",String.class)).isEqualTo("old SKU price");
    }
    @Test void metadataCommitSucceedsWhenCacheInvalidationFails() throws Exception {
        var target = spy(new org.springframework.cache.concurrent.ConcurrentMapCache(com.sky.constant.CacheConstant.PRODUCT_CACHE));
        var cache = transactionAwareCache(target);
        cache.put("category:1", "old SKU price");
        doThrow(new IllegalStateException("cache unavailable")).when(target).invalidate();
        var transaction = transaction();
        assertThatCode(() -> transaction.executeWithoutResult(status -> service.startOrStop(0,7L))).doesNotThrowAnyException();
        assertThat(cache.get("category:1",String.class)).isEqualTo("old SKU price");
    }
    @Test void metadataCommitSucceedsWhenCacheLookupFails() throws Exception {
        var manager = mock(org.springframework.cache.CacheManager.class);
        when(manager.getCache(com.sky.constant.CacheConstant.PRODUCT_CACHE)).thenThrow(new IllegalStateException("cache unavailable"));
        ReflectionTestUtils.setField(service,"cacheManager",manager);
        var transaction = transaction();
        assertThatCode(() -> transaction.executeWithoutResult(status -> service.startOrStop(0,7L))).doesNotThrowAnyException();
    }
    private org.springframework.cache.Cache transactionAwareCache(org.springframework.cache.Cache target) {
        var cache = new org.springframework.cache.transaction.TransactionAwareCacheDecorator(target);
        var manager = new org.springframework.cache.support.SimpleCacheManager();
        manager.setCaches(List.of(cache));
        manager.afterPropertiesSet();
        ReflectionTestUtils.setField(service,"cacheManager",manager);
        return cache;
    }
    private org.springframework.transaction.support.TransactionTemplate transaction() throws Exception {
        var source = mock(javax.sql.DataSource.class);
        var connection = mock(java.sql.Connection.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        return new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
    }
    @Test void enrichesCatalogPathsWithOneSkuBatchPerResponse() {
        ReflectionTestUtils.setField(service,"phoneModelMapper",mock(PhoneModelMapper.class));
        Product product=Product.builder().id(7L).status(1).build();
        com.sky.vo.ProductVO view=com.sky.vo.ProductVO.builder().id(7L).build();
        when(products.selectById(7L)).thenReturn(view);
        when(products.selectByCategoryId(1L)).thenReturn(List.of(product));
        when(products.selectByPhoneModelId(1L)).thenReturn(List.of(product));
        when(products.searchByKeyword("item")).thenReturn(List.of(view));
        when(skus.findByProductIds(List.of(7L))).thenReturn(List.of(existing(70,1,3,"1"),existing(71,0,7,"2")));
        assertThat(service.getById(7L).getSkus()).hasSize(2);
        assertThat(service.listWithFlavor(Product.builder().categoryId(1L).build()).get(0).isRequiresSkuChoice()).isTrue();
        assertThat(service.listByPhoneModelId(1L).get(0).getSkus()).hasSize(2);
        assertThat(service.search("item").get(0).getSkus()).hasSize(2);
        verify(skus,times(4)).findByProductIds(List.of(7L));
    }
    @Test void initializationLogsRequireTransactionAndPreserveIdentity() {
        com.sky.inventory.internal.application.StockServiceImpl stock=new com.sky.inventory.internal.application.StockServiceImpl();
        com.sky.inventory.internal.persistence.StockLogMapper logs=mock(com.sky.inventory.internal.persistence.StockLogMapper.class);
        ReflectionTestUtils.setField(stock,"stockLogMapper",logs);
        ProductSku positive=existing(71,0,3,"1"),zero=existing(70,1,0,"0");
        assertThatThrownBy(()->stock.initializeSkuStockLogs(List.of(positive))).isInstanceOf(BaseException.class);
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(()->stock.initializeSkuStockLogs(List.of(positive,positive))).isInstanceOf(BaseException.class);
            ProductSku invalid=existing(72,0,-1,"1");
            assertThatThrownBy(()->stock.initializeSkuStockLogs(List.of(positive,invalid))).isInstanceOf(BaseException.class);
            verify(logs,never()).insert(any());
            stock.initializeSkuStockLogs(List.of(zero,positive));
            ArgumentCaptor<StockLog> captured=ArgumentCaptor.forClass(StockLog.class);verify(logs).insert(captured.capture());
            assertThat(captured.getValue().getSkuId()).isEqualTo(71L);assertThat(captured.getValue().getSkuLabel()).isEqualTo("sku71");
            assertThat(captured.getValue().getBeforeStock()).isZero();assertThat(captured.getValue().getAfterStock()).isEqualTo(3);
        } finally {org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);}
    }
    @Test void releasesChangedLabelsBeforeFinalWritesAndAvoidsReservedLabels() {
        ProductSku def = existing(70,1,0,"0"); def.setLabel("__sku_edit_71_0");
        ProductSku black = existing(71,0,3,"99.90"); black.setLabel("black");
        ProductSku white = existing(72,0,7,"129.90"); white.setLabel("white");
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(def,black,white));
        ProductSkuDTO defaultInput = row(70L,def.getLabel(),"0",null); defaultInput.setEnabled(0);
        service.update(dto(List.of(defaultInput,row(71L,"white","99.90",null),
                row(72L,"black","129.90",null),row(null,"__sku_edit_71_1","109.90",null))));
        org.mockito.InOrder order = inOrder(skus);
        order.verify(skus).findByProductIdsForUpdate(List.of(7L));
        order.verify(skus).updateLabel(71L,7L,"__sku_edit_71_2");
        order.verify(skus).updateLabel(72L,7L,"__sku_edit_72_0");
        order.verify(skus).updateMetadata(argThat(sku -> sku.getId().equals(70L)));
        order.verify(skus).updateMetadata(argThat(sku -> sku.getId().equals(71L) && sku.getStock()==3));
        order.verify(skus).updateMetadata(argThat(sku -> sku.getId().equals(72L) && sku.getStock()==7));
        order.verify(skus).insert(argThat(sku -> sku.getLabel().equals("__sku_edit_71_1") && sku.getStock()==0));
        verify(skus,times(2)).updateLabel(anyLong(),eq(7L),anyString());
    }
}
