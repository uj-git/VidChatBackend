package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.uj777.entity.User;
import org.uj777.repository.UserRepository;
import org.uj777.service.PushNotificationService;

@Service
@RequiredArgsConstructor
public class PushNotificationServiceImpl implements PushNotificationService {

    private final UserRepository userRepository;

    @Override
    public void notifyIncomingMessage(String recipientPhoneNumber, String senderPhoneNumber) {
        send(recipientPhoneNumber, "New message from " + senderPhoneNumber);
    }

    @Override
    public void notifyIncomingCall(String recipientPhoneNumber, String callerPhoneNumber, String callId) {
        send(recipientPhoneNumber, "Incoming call from " + callerPhoneNumber + " (call " + callId + ")");
    }

    // No FCM project is wired up yet, so this logs what would be pushed instead of sending it --
    // the same stand-in pattern already used for OTP/SMS delivery (see Decisions.md). Swap the body
    // of this method for a real firebase-admin call once credentials exist; callers don't need to change.
    private void send(String recipientPhoneNumber, String message) {
        String deviceToken = userRepository.findByPhoneNumber(recipientPhoneNumber)
                .map(User::getDeviceToken)
                .orElse(null);

        if (deviceToken == null) {
            System.out.println("[PUSH-STUB] Skipped — no device token registered for " + recipientPhoneNumber);
            return;
        }

        System.out.println("[PUSH-STUB] Would send to " + recipientPhoneNumber + " (token " + deviceToken + "): " + message);
    }
}
