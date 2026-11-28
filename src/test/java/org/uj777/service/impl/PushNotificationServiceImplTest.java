package org.uj777.service.impl;

import com.google.api.core.ApiFutures;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.uj777.entity.User;
import org.uj777.repository.UserRepository;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PushNotificationServiceImplTest {

    private static final String BOB = "+910000000002";
    private static final String ALICE = "+910000000001";

    private UserRepository userRepository;
    private FirebaseMessaging firebaseMessaging;
    private ObjectProvider<FirebaseMessaging> provider;
    private PushNotificationServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        userRepository = mock(UserRepository.class);
        firebaseMessaging = mock(FirebaseMessaging.class);
        provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(firebaseMessaging);
        service = new PushNotificationServiceImpl(userRepository, provider);
        ReflectionTestUtils.setField(service, "ringTimeoutSeconds", 45L);
        when(userRepository.findByPhoneNumber(BOB)).thenReturn(Optional.of(User.builder().phoneNumber(BOB).deviceToken("tok-1").build()));
        when(userRepository.findByPhoneNumber(ALICE)).thenReturn(Optional.of(User.builder().phoneNumber(ALICE).username("alice").build()));
    }

    @Test
    void sendsChatAndCallPushesToTheRegisteredToken() {
        when(firebaseMessaging.sendAsync(any(Message.class))).thenReturn(ApiFutures.immediateFuture("projects/x/messages/1"));

        service.notifyIncomingMessage(BOB, ALICE);
        service.notifyIncomingCall(BOB, ALICE, "c1");

        verify(firebaseMessaging, times(2)).sendAsync(any(Message.class));
        verify(userRepository, never()).clearDeviceTokenIfMatches(anyString(), anyString());
    }

    @Test
    void unregisteredTokenIsCleared() {
        FirebaseMessagingException unregistered = mock(FirebaseMessagingException.class);
        when(unregistered.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNREGISTERED);
        when(firebaseMessaging.sendAsync(any(Message.class))).thenReturn(ApiFutures.immediateFailedFuture(unregistered));

        service.notifyIncomingCall(BOB, ALICE, "c1");

        verify(userRepository).clearDeviceTokenIfMatches(BOB, "tok-1");
    }

    @Test
    void transientFailureKeepsTheToken() {
        FirebaseMessagingException unavailable = mock(FirebaseMessagingException.class);
        when(unavailable.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNAVAILABLE);
        when(firebaseMessaging.sendAsync(any(Message.class))).thenReturn(ApiFutures.immediateFailedFuture(unavailable));

        service.notifyIncomingMessage(BOB, ALICE);

        verify(userRepository, never()).clearDeviceTokenIfMatches(anyString(), anyString());
    }

    @Test
    void noTokenMeansNoPush() {
        when(userRepository.findByPhoneNumber(BOB)).thenReturn(Optional.of(User.builder().phoneNumber(BOB).build()));

        service.notifyIncomingMessage(BOB, ALICE);

        verify(firebaseMessaging, never()).sendAsync(any(Message.class));
    }

    @Test
    void withoutCredentialsItOnlyLogs() {
        when(provider.getIfAvailable()).thenReturn(null);

        service.notifyIncomingCall(BOB, ALICE, "c1");

        verify(firebaseMessaging, never()).sendAsync(any(Message.class));
    }
}
