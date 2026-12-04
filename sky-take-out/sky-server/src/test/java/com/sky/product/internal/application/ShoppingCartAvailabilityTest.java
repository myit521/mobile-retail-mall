package com.sky.product.internal.application;
import com.sky.context.BaseContext;
import com.sky.entity.Product;
import com.sky.entity.ShoppingCart;
import com.sky.exception.BaseException;
import com.sky.product.internal.persistence.ProductMapper;
import com.sky.product.internal.persistence.ShoppingCartMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.math.BigDecimal;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class ShoppingCartAvailabilityTest {
    private final ShoppingCartMapper mapper = mock(ShoppingCartMapper.class);
    private final com.sky.product.api.SkuCatalog skus = mock(com.sky.product.api.SkuCatalog.class);
    private final ProductMapper products = mock(ProductMapper.class);
    private final ShoppingCartServiceImpl service = new ShoppingCartServiceImpl();
    ShoppingCartAvailabilityTest() {
        ReflectionTestUtils.setField(service,"shoppingCartMapper",mapper);
        ReflectionTestUtils.setField(service,"productMapper",products);
        ReflectionTestUtils.setField(service,"skuCatalog",skus);
        BaseContext.setCurrentId(42L);
    }
    @AfterEach void clear() { BaseContext.clear(); }
    @Test void availabilityUsesOneBatchAndRecoversOnRefresh() {
        var rows = java.util.stream.LongStream.rangeClosed(1,7).mapToObj(id -> ShoppingCart.builder()
                .id(100+id).userId(42L).productId(id).number(id==4 ? 0 : 2).amount(BigDecimal.TEN).build()).toList();
        when(mapper.selectlist(any())).thenReturn(rows);
        Product offline = product(2); offline.setStatus(0); offline.setPrice(BigDecimal.ZERO);
        Product price = product(3); price.setPrice(BigDecimal.ZERO);
        Product stock = product(5); stock.setStock(0);
        Product nullStock = product(6); nullStock.setStock(null);
        when(products.selectByIds(anyList())).thenReturn(List.of(offline,price,product(4),stock,nullStock,product(7)));
        when(skus.findByProductIds(anyList())).thenAnswer(call -> List.of(offline,price,product(4),stock,nullStock,product(7)).stream()
                .map(p -> com.sky.entity.ProductSku.builder().id(p.getId()).productId(p.getId()).label("默认规格").price(p.getPrice()).stock(p.getStock()).enabled(1).isDefault(1).build()).toList());
        var result=service.listWithAvailability();
        assertThat(result).extracting("invalidReason").containsExactly("商品已删除","商品已下架","商品价格无效",
                "商品数量无效","库存不足","库存不足",null);
        assertThat(result.get(0).getCurrentStock()).isNull();
        assertThat(result.get(2).getAmount()).isEqualByComparingTo("0");
        assertThat(result.get(6).getPurchasable()).isTrue();
        assertThat(result.get(6).getId()).isEqualTo(107L);
        verify(products).selectByIds(List.of(1L,2L,3L,4L,5L,6L,7L));
        verify(products,never()).selectById(anyLong());
        stock.setStock(5);
        assertThat(service.listWithAvailability().get(4).getPurchasable()).isTrue();
    }
    @Test void emptyCartAvoidsEmptyProductQuery() {
        when(mapper.selectlist(any())).thenReturn(List.of());
        assertThat(service.listWithAvailability()).isEmpty(); verifyNoInteractions(products);
    }
    @Test void selectedReadValidatesIdsAndOwnership() {
        for (List<Long> ids : java.util.Arrays.<List<Long>>asList(null,List.of(),java.util.Arrays.asList((Long)null),
                List.of(0L),List.of(-1L),List.of(101L,101L))) {
            assertThatThrownBy(() -> service.listSelected(ids)).isInstanceOf(BaseException.class);
        }
        verifyNoInteractions(mapper);
        when(mapper.selectByUserAndIds(42L,List.of(101L,999L))).thenReturn(List.of(ShoppingCart.builder().id(101L).build()));
        assertThatThrownBy(() -> service.listSelected(List.of(101L,999L))).isInstanceOf(BaseException.class);
        when(mapper.selectByUserAndIds(42L,List.of(101L))).thenReturn(List.of(ShoppingCart.builder().id(101L).build()));
        assertThat(service.listSelected(List.of(101L))).extracting(ShoppingCart::getId).containsExactly(101L);
    }

    @Test void invalidSkuRowRemainsOwnerDeletable() {
        var rows = List.of(
                ShoppingCart.builder().id(101L).userId(42L).productId(1L).skuId(11L).number(1).build(),
                ShoppingCart.builder().id(102L).userId(42L).productId(1L).skuId(12L).number(1).build(),
                ShoppingCart.builder().id(103L).userId(42L).productId(2L).skuId(21L).number(1).build(),
                ShoppingCart.builder().id(104L).userId(42L).productId(3L).skuId(31L).number(1).build());
        when(mapper.selectlist(any())).thenReturn(rows);
        Product offline = product(2); offline.setStatus(0);
        when(products.selectByIds(anyList())).thenReturn(List.of(product(1), offline));
        when(skus.findByProductIds(anyList())).thenReturn(List.of(
                com.sky.entity.ProductSku.builder().id(11L).productId(1L).price(BigDecimal.ONE).stock(5).enabled(0).isDefault(1).build(),
                com.sky.entity.ProductSku.builder().id(21L).productId(2L).price(BigDecimal.ONE).stock(5).enabled(1).isDefault(1).build()));
        assertThat(service.listWithAvailability()).extracting("invalidReason").containsExactly("规格已停用", "规格不存在", "商品已下架", "商品已删除");
        assertThat(service.listWithAvailability()).extracting("id").containsExactly(101L,102L,103L,104L);
        verify(mapper,never()).update(any()); verify(mapper,never()).deleteById(any());
        when(mapper.deleteByUserAndIds(42L,List.of(101L))).thenReturn(1);
        service.removeById(101L);
        verify(mapper).deleteByUserAndIds(42L,List.of(101L));
        assertThatThrownBy(() -> service.removeById(999L)).isInstanceOf(BaseException.class);
    }
    @Test void sameSkuDuplicatesCannotBorrowSiblingStock() {
        var sku = com.sky.entity.ProductSku.builder().id(11L).productId(1L).price(BigDecimal.ONE).stock(3).enabled(1).isDefault(0).build();
        var sibling = com.sky.entity.ProductSku.builder().id(12L).productId(1L).price(BigDecimal.TEN).stock(100).enabled(1).isDefault(0).build();
        when(products.selectByIds(anyList())).thenReturn(List.of(product(1)));
        var first = ShoppingCart.builder().id(101L).productId(1L).skuId(11L).number(2).build();
        var second = ShoppingCart.builder().id(102L).productId(1L).skuId(11L).number(2).build();
        when(mapper.selectlist(any())).thenReturn(List.of(first,second));
        when(skus.findByProductIds(anyList())).thenReturn(List.of(sku,sibling));
        assertThat(service.listWithAvailability()).extracting("purchasable").containsExactly(true,true);
        first.setNumber(4);
        var result = service.listWithAvailability();
        assertThat(result.get(0).getPurchasable()).isFalse();
        assertThat(result.get(0).getInvalidReason()).isEqualTo("库存不足");
        assertThat(result.get(1).getPurchasable()).isTrue();
    }

    private Product product(long id) { return Product.builder().id(id).status(1).price(new BigDecimal("12.50")).stock(5).build(); }
}
