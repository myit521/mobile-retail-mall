package com.sky.order;

import com.sky.order.internal.application.IdSegmentService;
import com.sky.order.internal.support.OrderNumberGenerator;
import com.sky.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.server.standard.ServerEndpointExporter;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = "sky.outbox.enabled=false")
@ActiveProfiles("test")
class IdSegmentTransactionIT extends IntegrationTestBase {
    @Autowired private IdSegmentService segments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @MockBean private ServerEndpointExporter serverEndpointExporter;

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void outerRollbackDoesNotReleaseCachedSegment() {
        jdbc.update("INSERT IGNORE INTO id_segment(biz_tag,max_id,step) VALUES('order',0,1000)");
        assertThat(org.springframework.aop.support.AopUtils.isAopProxy(segments)).isTrue();
        OrderNumberGenerator first = generator();
        String[] retained = new String[1];
        long before = jdbc.queryForObject("SELECT max_id FROM id_segment WHERE biz_tag='order'", Long.class);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            retained[0] = first.nextOrderNumber();
            status.setRollbackOnly();
        });
        long committed = jdbc.queryForObject("SELECT max_id FROM id_segment WHERE biz_tag='order'", Long.class);
        assertThat(committed).isGreaterThan(before);
        assertThat(committed).isGreaterThanOrEqualTo((Long) ReflectionTestUtils.getField(first, "max"));
        assertThat(committed).isGreaterThanOrEqualTo(Long.parseLong(retained[0].substring(8)));
        OrderNumberGenerator second = generator();
        java.util.Set<String> firstNumbers = new java.util.HashSet<>();
        firstNumbers.add(retained[0]);
        for (int i=0;i<20;i++) firstNumbers.add(first.nextOrderNumber());
        for (int i=0;i<20;i++) assertThat(firstNumbers).doesNotContain(second.nextOrderNumber());
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void freshTagAllocationCommitsBeforeOuterRollback() {
        String tag = "fresh-" + java.util.UUID.randomUUID();
        IdSegmentService.SegmentRange[] range = new IdSegmentService.SegmentRange[1];
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            range[0] = segments.nextSegment(tag);
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT max_id FROM id_segment WHERE biz_tag=?",Long.class,tag))
                .isEqualTo(range[0].getEnd());
        assertThat(segments.nextSegment(tag).getStart()).isGreaterThan(range[0].getEnd());
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void allocationFailureReturnsNoRangeAndDoesNotAdvanceCommittedRow() {
        String tag = "failure-" + java.util.UUID.randomUUID();
        jdbc.update("INSERT INTO id_segment(biz_tag,max_id,step) VALUES(?,?,1000)",tag,Long.MAX_VALUE);
        assertThatThrownBy(() -> segments.nextSegment(tag)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT max_id FROM id_segment WHERE biz_tag=?",Long.class,tag)).isEqualTo(Long.MAX_VALUE);
    }

    private OrderNumberGenerator generator() {
        OrderNumberGenerator generator = new OrderNumberGenerator();
        ReflectionTestUtils.setField(generator,"idSegmentService",segments);
        return generator;
    }
}
