package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What the network drive may take from a check made a moment ago, and everything that must end it at once. */
class RememberedCredentialsTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-22T08:00:00Z"));
    private final AuthenticationManager delegate = mock(AuthenticationManager.class);
    private final UserService users = mock(UserService.class);
    private final LoginAttempts attempts = mock(LoginAttempts.class);
    private RememberedCredentials underTest;
    private boolean codeAsked;

    @BeforeEach
    void setUp() {
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        underTest = new RememberedCredentials(delegate, users, attempts, clock, account -> codeAsked);
        when(delegate.authenticate(any())).thenAnswer(call -> {
            Authentication asked = call.getArgument(0);
            if (!"right".equals(asked.getCredentials())) {
                throw new BadCredentialsException("wrong");
            }
            UserDetailsImpl account = account("hash-1", 1);
            return UsernamePasswordAuthenticationToken.authenticated(account, null, account.getAuthorities());
        });
        when(users.createUserDetailsFromUser("alice")).thenAnswer(call -> account("hash-1", 1));
    }

    @Test
    @DisplayName("A right password is checked once and then remembered for five minutes, as the account is now")
    void rememberedWhileNothingChanged() {
        signIn("right");
        for (int i = 0; i < 20; i++) {
            assertThat(signIn("right").getPrincipal()).isInstanceOf(UserDetailsImpl.class);
        }
        verify(delegate, times(1)).authenticate(any());
        verify(users, times(20)).createUserDetailsFromUser("alice");

        now.set(now.get().plus(RememberedCredentials.KEPT));
        signIn("right");
        verify(delegate, times(2)).authenticate(any());
    }

    @Test
    @DisplayName("A wrong password is never remembered, nor let in on a right one's account")
    void wrongPasswordIsAlwaysChecked() {
        signIn("right");
        assertThatThrownBy(() -> signIn("wrong")).isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> signIn("wrong")).isInstanceOf(BadCredentialsException.class);
        verify(delegate, times(3)).authenticate(any());
    }

    @Test
    @DisplayName("A changed password, a disabled or deleted account and a locked name each end it on the next request")
    void anythingChangedIsCheckedAgain() {
        signIn("right");
        when(users.createUserDetailsFromUser("alice")).thenAnswer(call -> account("hash-2", 1));
        signIn("right");
        verify(delegate, times(2)).authenticate(any());

        when(users.createUserDetailsFromUser("alice")).thenAnswer(call -> account("hash-1", 0));
        signIn("right");
        verify(delegate, times(3)).authenticate(any());

        when(users.createUserDetailsFromUser("alice")).thenThrow(new ResourceNotFoundException("gone"));
        signIn("right");
        verify(delegate, times(4)).authenticate(any());

        when(attempts.isLocked("alice")).thenReturn(true);
        signIn("right");
        verify(delegate, times(5)).authenticate(any());
    }

    private Authentication signIn(String password) {
        return underTest.authenticate(UsernamePasswordAuthenticationToken.unauthenticated("alice", password));
    }

    private static UserDetailsImpl account(String hash, int enabled) {
        UserDetailsImpl details = new UserDetailsImpl();
        details.setId(7);
        details.setUsername("alice");
        details.setPassword(hash);
        details.setEnabled(enabled);
        details.setState(0);
        details.setLoginType(0);
        details.setPermissions(List.of());
        return details;
    }
}
