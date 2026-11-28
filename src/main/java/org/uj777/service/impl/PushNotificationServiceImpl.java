package org.uj777.service.impl;

import com.google.api.core.ApiFutureCallback;
import com.google.api.core.ApiFutures;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.Notification;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.uj777.entity.User;
import org.uj777.repository.UserRepository;
import org.uj777.service.PushNotificationService;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class PushNotificationServiceImpl implements PushNotificationService {

    // FCM's verdict that this token will never work again: the app was uninstalled, the token rotated, or it was
    // never a real token for this Firebase project. Keeping it would mean failing on every push forever.
    private static final Set<MessagingErrorCode> DEAD_TOKEN_CODES = EnumSet.of(
            MessagingErrorCode.UNREGISTERED, MessagingErrorCode.INVALID_ARGUMENT, MessagingErrorCode.SENDER_ID_MISMATCH);

    private final UserRepository userRepository;
    // absent unless FIREBASE_CREDENTIALS_PATH is set (see FirebaseConfig)
    private final ObjectProvider<FirebaseMessaging> firebaseMessaging;

    @Value("${calls.ring-timeout-seconds:45}")
    private long ringTimeoutSeconds;

    @PostConstruct
    void reportMode() {
        if (firebaseMessaging.getIfAvailable() == null) {
            log.warn("FIREBASE_CREDENTIALS_PATH is not set: push notifications are only logged, never sent");
        }
    }

    // A visible notification with the sender as the title. The message text deliberately isn't included:
    // it would pass through Google's servers, and the app fetches it over the socket when it opens.
    @Override
    public void notifyIncomingMessage(String recipientPhoneNumber, String senderPhoneNumber) {
        String deviceToken = deviceTokenOf(recipientPhoneNumber);
        if (deviceToken == null) return;

        String senderLabel = userRepository.findByPhoneNumber(senderPhoneNumber)
                .map(sender -> sender.getDisplayName() != null ? sender.getDisplayName() : sender.getUsername())
                .orElse(senderPhoneNumber);
        Message message = Message.builder()
                .setToken(deviceToken)
                .setNotification(Notification.builder().setTitle(senderLabel).setBody("New message").build())
                .putData("type", "CHAT")
                .putData("senderPhoneNumber", senderPhoneNumber)
                .build();
        send(recipientPhoneNumber, deviceToken, message, "CHAT from " + senderPhoneNumber);
    }

    // Data-only and HIGH priority so the app is woken to show its own full-screen incoming-call UI. The TTL is the
    // ring timeout: a call push that arrives after the call has already been missed is worse than none.
    @Override
    public void notifyIncomingCall(String recipientPhoneNumber, String callerPhoneNumber, String callId) {
        String deviceToken = deviceTokenOf(recipientPhoneNumber);
        if (deviceToken == null) return;

        Message message = Message.builder()
                .setToken(deviceToken)
                .setAndroidConfig(AndroidConfig.builder()
                        .setPriority(AndroidConfig.Priority.HIGH)
                        .setTtl(Duration.ofSeconds(ringTimeoutSeconds).toMillis())
                        .build())
                .putData("type", "CALL_REQUEST")
                .putData("callId", callId)
                .putData("callerPhoneNumber", callerPhoneNumber)
                .build();
        send(recipientPhoneNumber, deviceToken, message, "CALL_REQUEST " + callId + " from " + callerPhoneNumber);
    }

    private String deviceTokenOf(String phoneNumber) {
        String deviceToken = userRepository.findByPhoneNumber(phoneNumber).map(User::getDeviceToken).orElse(null);
        if (deviceToken == null) {
            log.debug("No push for {}: no device token registered", phoneNumber);
        }
        return deviceToken;
    }

    // Async so a slow FCM round trip never holds up the WebSocket thread that triggered it.
    private void send(String recipientPhoneNumber, String deviceToken, Message message, String description) {
        FirebaseMessaging messaging = firebaseMessaging.getIfAvailable();
        if (messaging == null) {
            log.info("[PUSH-STUB] Would push to {}: {}", recipientPhoneNumber, description);
            return;
        }

        ApiFutures.addCallback(messaging.sendAsync(message), new ApiFutureCallback<>() {
            @Override
            public void onSuccess(String messageId) {
                log.debug("Pushed {} to {} ({})", description, recipientPhoneNumber, messageId);
            }

            @Override
            public void onFailure(Throwable failure) {
                if (failure instanceof FirebaseMessagingException fme && DEAD_TOKEN_CODES.contains(fme.getMessagingErrorCode())) {
                    // only clears the token we used; if the device registered a new one meanwhile, that one stays
                    int cleared = userRepository.clearDeviceTokenIfMatches(recipientPhoneNumber, deviceToken);
                    log.info("FCM rejected the device token of {} ({}); cleared={}", recipientPhoneNumber,
                            fme.getMessagingErrorCode(), cleared == 1);
                } else {
                    log.warn("Push to {} failed: {}", recipientPhoneNumber, failure.toString());
                }
            }
        }, MoreExecutors.directExecutor());
    }
}
