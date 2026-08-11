package org.uj777.service;

public interface PushNotificationService {
    void notifyIncomingMessage(String recipientPhoneNumber, String senderPhoneNumber);
    void notifyIncomingCall(String recipientPhoneNumber, String callerPhoneNumber, String callId);
}
