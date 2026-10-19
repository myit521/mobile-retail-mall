package com.sky.service.impl;

import com.sky.dto.MemoDTO;
import com.sky.service.AiParseService;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import com.sky.context.BaseContext;
import com.sky.entity.Memo;
import com.sky.exception.BaseException;
import com.sky.mapper.MemoMapper;
import com.sky.notification.api.OrderNotificationPort;
import com.sky.task.MemoTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MemoSecurityRegressionTest {
    @Test
    void createRequiresContentWhenAiIsDisabled() {
        BaseContext.setCurrentId(7L); BaseContext.setCurrentOwnerType("USER");
        MemoMapper mapper = mock(MemoMapper.class);
        AiParseService ai = mock(AiParseService.class);
        MemoServiceImpl service = new MemoServiceImpl();
        ReflectionTestUtils.setField(service, "memoMapper", mapper);
        ReflectionTestUtils.setField(service, "aiParseService", ai);
        assertThrows(IllegalArgumentException.class, () -> service.create(null));
        for (String content : new String[]{null, "", "   "}) {
            MemoDTO dto = new MemoDTO(); dto.setEnableAiParse(false); dto.setContent(content);
            assertThrows(IllegalArgumentException.class, () -> service.create(dto));
        }
        verifyNoInteractions(mapper, ai);
        MemoDTO valid = new MemoDTO(); valid.setEnableAiParse(false); valid.setContent("remember to collect phone");
        assertEquals("remember to collect ...", service.create(valid).getTitle());
        verify(mapper).insert(argThat(m -> m.getContent().equals(valid.getContent()) && m.getOwnerType().equals("USER") && m.getUserId().equals(7L)));
        verifyNoInteractions(ai);
    }

    @Test
    void partialUpdateOmitsContentAndPreservesOwnerPredicates() {
        BaseContext.setCurrentId(7L); BaseContext.setCurrentOwnerType("USER");
        MemoMapper mapper = mock(MemoMapper.class);
        AiParseService ai = mock(AiParseService.class);
        when(mapper.getByIdAndUserId(3L, 7L, "USER")).thenReturn(Memo.builder().content("keep me").build());
        MemoServiceImpl service = new MemoServiceImpl();
        ReflectionTestUtils.setField(service, "memoMapper", mapper);
        ReflectionTestUtils.setField(service, "aiParseService", ai);
        MemoDTO dto = new MemoDTO(); dto.setId(3L); dto.setTags("updated");
        service.update(dto);
        verify(mapper).update(argThat(m -> m.getContent() == null && m.getTags().equals("updated")
                && m.getUserId().equals(7L) && m.getOwnerType().equals("USER") && m.getId().equals(3L)));
        verifyNoInteractions(ai);
    }

    @Test
    void memoStatusRejectsOutOfDomainWithoutMutation() {
        BaseContext.setCurrentId(7L); BaseContext.setCurrentOwnerType("USER");
        MemoMapper mapper = mock(MemoMapper.class);
        when(mapper.getByIdAndUserId(3L, 7L, "USER")).thenReturn(Memo.builder().id(3L).userId(7L).ownerType("USER").build());
        MemoServiceImpl service = new MemoServiceImpl();
        ReflectionTestUtils.setField(service, "memoMapper", mapper);
        for (Integer status : new Integer[]{null, -1, 4, 999}) {
            assertThrows(IllegalArgumentException.class, () -> service.updateStatus(3L, status));
        }
        verify(mapper, never()).update(any());
        for (int status = 0; status <= 3; status++) service.updateStatus(3L, status);
        ArgumentCaptor<Memo> updates = ArgumentCaptor.forClass(Memo.class);
        verify(mapper, times(4)).update(updates.capture());
        for (int status = 0; status <= 3; status++) {
            Memo saved = updates.getAllValues().get(status);
            assertEquals(status, saved.getStatus()); assertEquals(3L, saved.getId());
            assertEquals(7L, saved.getUserId()); assertEquals("USER", saved.getOwnerType());
        }
        clearInvocations(mapper);
        for (Integer status : new Integer[]{null, -1, 4, 999, 0, 1, 2, 3}) {
            assertThrows(RuntimeException.class, () -> service.updateStatus(9L, status));
        }
        verify(mapper, never()).update(any());
        verify(mapper, atLeast(4)).getByIdAndUserId(9L, 7L, "USER");
    }

    @AfterEach
    void clear() { BaseContext.clear(); }

    @Test
    void sameNumericIdCannotReadOtherOwnerType() {
        BaseContext.setCurrentId(7L);
        BaseContext.setCurrentRole("USER");
        BaseContext.setCurrentOwnerType("USER");
        MemoMapper mapper = mock(MemoMapper.class);
        Memo memo = Memo.builder().id(3L).userId(7L).ownerType("ADMIN").content("admin private").build();
        when(mapper.getByIdAndUserId(3L, 7L, "USER")).thenReturn(memo);
        MemoServiceImpl service = new MemoServiceImpl();
        ReflectionTestUtils.setField(service, "memoMapper", mapper);
        assertThrows(BaseException.class, () -> service.getById(3L));
    }

    @Test
    void failedReminderMustRemainPending() {
        MemoMapper mapper = mock(MemoMapper.class);
        Memo memo = Memo.builder().id(3L).userId(7L).ownerType("USER").title("Reminder").build();
        when(mapper.selectNeedRemind(any(LocalDateTime.class))).thenReturn(List.of(memo));
        when(mapper.insertUserReminder(3L)).thenThrow(new IllegalStateException("database unavailable"));
        MemoTask task = new MemoTask();
        ReflectionTestUtils.setField(task, "memoMapper", mapper);
        task.checkRemind();
        verify(mapper, never()).batchUpdateReminded(anyList());
    }

    @Test
    void overdueUserMemoCannotBeSentToEmployeeWithSameId() {
        MemoMapper mapper = mock(MemoMapper.class);
        OrderNotificationPort port = mock(OrderNotificationPort.class);
        Memo memo = Memo.builder().id(5L).userId(7L).ownerType("USER").build();
        when(mapper.selectOverdue(any(LocalDateTime.class))).thenReturn(List.of(memo));
        MemoTask task = new MemoTask();
        ReflectionTestUtils.setField(task, "memoMapper", mapper);
        ReflectionTestUtils.setField(task, "notificationPort", port);
        task.checkOverdue();
        verify(port, never()).sendTo(anyString(), anyString());
        verify(mapper).insertUserReminder(5L);
    }
}
