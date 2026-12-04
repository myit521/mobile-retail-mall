package com.sky.config;

import com.sky.controller.user.ShopController;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShopStatusTest {
    @Test void missingRedisKeyReturnsClosedWithoutWritingRedis() {
        RedisTemplate redis = mock(RedisTemplate.class);
        ValueOperations values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("SHOP_STATUS")).thenReturn(null, 0, 1);
        ShopController controller = new ShopController();
        ReflectionTestUtils.setField(controller, "redisTemplate", redis);
        assertEquals(0, controller.getStatus().getData());
        assertEquals(0, controller.getStatus().getData());
        assertEquals(1, controller.getStatus().getData());
        verify(values, times(3)).get("SHOP_STATUS");
        verifyNoMoreInteractions(values);
    }
}
