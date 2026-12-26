package com.tomatolive.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.db.SqlTransaction;
import com.tomatolive.domain.OrderAssignmentResult;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class OrderAssignmentRepositoryTest {

    @Test
    void rollsBackWhenRiderHasNoCapacity() {
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        SqlTransaction tx = mock(SqlTransaction.class);
        when(tx.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of(), List.of(), 0L, null));
        when(db.inTransaction(any())).thenAnswer(inv -> {
            Function<SqlTransaction, OrderAssignmentResult> fn = inv.getArgument(0);
            return fn.apply(tx);
        });

        OrderAssignmentRepository repo = new OrderAssignmentRepository(db);
        OrderAssignmentResult result = repo.assignOrderAtomically(
                "order-1", 0L, "rider-1", 0L, Instant.parse("2026-12-21T00:00:00Z"));

        assertThat(result.assigned()).isFalse();
        verify(tx, times(1)).rollback();
        verify(tx, times(1)).execute(any(SqlStatement.class));
    }

    @Test
    void assignsAtomicallyWhenBothConditionalUpdatesSucceed() {
        SqlDatabaseClient db = mock(SqlDatabaseClient.class);
        SqlTransaction tx = mock(SqlTransaction.class);
        when(tx.execute(any(SqlStatement.class)))
                .thenReturn(new SqlResult(List.of(), List.of(), 1L, null));
        when(db.inTransaction(any())).thenAnswer(inv -> {
            Function<SqlTransaction, OrderAssignmentResult> fn = inv.getArgument(0);
            return fn.apply(tx);
        });

        OrderAssignmentRepository repo = new OrderAssignmentRepository(db);
        OrderAssignmentResult result = repo.assignOrderAtomically(
                "order-1", 0L, "rider-1", 0L, Instant.parse("2026-12-21T00:00:00Z"));

        assertThat(result.assigned()).isTrue();
        assertThat(result.assignmentId()).isNotBlank();
        assertThat(result.reservationId()).isNotBlank();
        verify(tx, never()).rollback();
        verify(tx, times(4)).execute(any(SqlStatement.class));
    }
}
