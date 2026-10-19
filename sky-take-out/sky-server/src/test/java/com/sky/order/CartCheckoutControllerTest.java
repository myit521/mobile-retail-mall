package com.sky.order;
import com.sky.context.BaseContext;
import com.sky.dto.OrderPreviewDTO;
import com.sky.handler.GlobalExceptionHandler;
import com.sky.order.api.OrderApplicationService;
import com.sky.order.internal.controller.user.OrderController;
import com.sky.product.api.ShoppingCartService;
import com.sky.product.internal.controller.user.ShoppingCartController;
import com.sky.vo.OrderPreviewVO;
import com.sky.vo.ShoppingCartVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.math.BigDecimal;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class CartCheckoutControllerTest {
    private final ShoppingCartService cart = mock(ShoppingCartService.class);
    private final OrderApplicationService orders = mock(OrderApplicationService.class);
    private final MockMvc mvc;
    CartCheckoutControllerTest() {
        var cartController = new ShoppingCartController();
        var orderController = new OrderController();
        ReflectionTestUtils.setField(cartController,"shoppingCartService",cart);
        ReflectionTestUtils.setField(orderController,"orderService",orders);
        mvc=MockMvcBuilders.standaloneSetup(cartController,orderController)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @AfterEach void clear() { BaseContext.clear(); }
    @Test void listRetainsFieldsAndAvailability() throws Exception {
        var item=new ShoppingCartVO(); item.setId(101L); item.setNumber(2); item.setAmount(new BigDecimal("12.50"));
        item.setPurchasable(true); item.setCurrentStock(5);
        when(cart.listWithAvailability()).thenReturn(List.of(item));
        mvc.perform(get("/user/shoppingCart/list")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data[0].id").value(101)).andExpect(jsonPath("$.data[0].purchasable").value(true))
                .andExpect(jsonPath("$.data[0].currentStock").value(5)).andExpect(jsonPath("$.data[0].number").value(2));
    }
    @Test void previewAndDeleteForwardAuthenticatedContext() throws Exception {
        BaseContext.setCurrentId(42L);
        when(orders.preview(any())).thenAnswer(call -> {
            assertThat(BaseContext.getCurrentId()).isEqualTo(42L);
            assertThat(call.<OrderPreviewDTO>getArgument(0).getCartIds()).containsExactly(101L);
            var result=new OrderPreviewVO();result.setItems(List.of());result.setTotalCount(2L);
            result.setAmount(new BigDecimal("25.00"));return result;
        });
        doAnswer(call -> {assertThat(BaseContext.getCurrentId()).isEqualTo(42L);return null;}).when(cart).removeById(101L);
        mvc.perform(post("/user/order/preview").contentType("application/json").content("{\"cartIds\":[101]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalCount").value(2))
                .andExpect(jsonPath("$.data.amount").value(25)).andExpect(jsonPath("$.data.items").isArray());
        mvc.perform(delete("/user/shoppingCart/items/101")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(1));
        verify(cart).removeById(101L);
    }
    @Test void cartMutationBodiesForwardOptionalRowIdentity() throws Exception {
        for (String route : List.of("add", "sub")) {
            mvc.perform(post("/user/shoppingCart/" + route).contentType("application/json")
                    .content("{\"productId\":4,\"skuId\":14,\"cartId\":102}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(1));
            mvc.perform(post("/user/shoppingCart/" + route).contentType("application/json")
                    .content("{\"productId\":4,\"skuId\":14}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(1));
        }
        var adds = org.mockito.ArgumentCaptor.forClass(com.sky.dto.ShoppingCartDTO.class);
        var subs = org.mockito.ArgumentCaptor.forClass(com.sky.dto.ShoppingCartDTO.class);
        verify(cart, times(2)).add(adds.capture()); verify(cart, times(2)).sub(subs.capture());
        for (var requests : List.of(adds.getAllValues(), subs.getAllValues())) {
            assertThat(requests).extracting(com.sky.dto.ShoppingCartDTO::getProductId).containsExactly(4L, 4L);
            assertThat(requests).extracting(com.sky.dto.ShoppingCartDTO::getSkuId).containsExactly(14L, 14L);
            assertThat(requests).extracting(com.sky.dto.ShoppingCartDTO::getCartId).containsExactly(102L, null);
        }
    }
    @Test void previewRejectsInvalidHttpBodies() throws Exception {
        for (String json : List.of("{}","{\"cartIds\":[]}","{\"cartIds\":[null]}","{\"cartIds\":[0]}","{\"cartIds\":[-1]}")) {
            mvc.perform(post("/user/order/preview").contentType("application/json").content(json))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(orders);
    }
}
