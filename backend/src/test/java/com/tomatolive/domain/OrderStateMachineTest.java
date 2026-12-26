package com.tomatolive.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class OrderStateMachineTest {

    @Test
    void allowsPhase1HappyPathLifecycleTransitions() {
        assertThat(OrderStateMachine.canTransition(OrderStatus.CREATED, OrderStatus.PENDING_ASSIGNMENT)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.PENDING_ASSIGNMENT, OrderStatus.PREPARING)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.PREPARING, OrderStatus.READY_FOR_PICKUP)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.READY_FOR_PICKUP, OrderStatus.ASSIGNED)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.PENDING_ASSIGNMENT, OrderStatus.ASSIGNED)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.ASSIGNED, OrderStatus.PICKED_UP)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.PICKED_UP, OrderStatus.DELIVERED)).isTrue();
    }

    @Test
    void allowsExactPhase2SequenceAndEnforcesRoleAuthorization() {
        assertThat(OrderStateMachine.canTransition(OrderStatus.PLACED, OrderStatus.ACCEPTED)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.ACCEPTED, OrderStatus.READY)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.READY, OrderStatus.PICKED_UP)).isTrue();
        assertThat(OrderStateMachine.canTransition(OrderStatus.PICKED_UP, OrderStatus.DELIVERED)).isTrue();

        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.CUSTOMER, OrderStatus.PLACED, OrderStatus.CANCELLED)).isTrue();
        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.CUSTOMER, OrderStatus.ACCEPTED, OrderStatus.CANCELLED)).isFalse();
        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.CUSTOMER, OrderStatus.PLACED, OrderStatus.ACCEPTED)).isFalse();
        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.RESTAURANT, OrderStatus.PLACED, OrderStatus.ACCEPTED)).isTrue();
        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.RESTAURANT, OrderStatus.ACCEPTED, OrderStatus.READY)).isTrue();
        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.RIDER, OrderStatus.READY, OrderStatus.PICKED_UP)).isTrue();
        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.RIDER, OrderStatus.PICKED_UP, OrderStatus.DELIVERED)).isTrue();
        assertThat(OrderStateMachine.isRoleAuthorized(UserRole.RIDER, OrderStatus.PLACED, OrderStatus.ACCEPTED)).isFalse();
    }

    @Test
    void rejectsIllegalAndTerminalTransitions() {
        assertThat(OrderStateMachine.canTransition(OrderStatus.CREATED, OrderStatus.DELIVERED)).isFalse();
        assertThat(OrderStateMachine.canTransition(OrderStatus.PLACED, OrderStatus.READY)).isFalse();
        assertThat(OrderStateMachine.canTransition(OrderStatus.DELIVERED, OrderStatus.CANCELLED)).isFalse();
        assertThat(OrderStateMachine.canTransition(OrderStatus.CANCELLED, OrderStatus.PLACED)).isFalse();
        assertThat(OrderStateMachine.canTransition(OrderStatus.PICKED_UP, OrderStatus.CANCELLED)).isFalse();
        assertThat(OrderStateMachine.canTransition(null, OrderStatus.PLACED)).isFalse();

        assertThatThrownBy(() -> OrderStateMachine.requireTransition(OrderStatus.DELIVERED, OrderStatus.PREPARING))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DELIVERED");
    }
}
