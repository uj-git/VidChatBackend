package org.uj777.dto.message;

// Sent as the payload of an ERROR frame. Part of the client contract: add values, don't rename them.
public enum SocketErrorCode {
    MALFORMED_FRAME,        // not JSON, or fields of the wrong shape
    UNKNOWN_TYPE,           // "type" missing or not a MessageType
    SERVER_GENERATED_ONLY,  // client sent SENT, DELIVERED or ERROR
    MISSING_RECIPIENT,
    SELF_RECIPIENT,         // messaging, typing to, or calling yourself
    UNKNOWN_RECIPIENT,      // recipientPhoneNumber is not a registered user
    INVALID_ID,             // CHAT id missing or not a UUID; SEEN id missing
    ID_CONFLICT,            // CHAT id already belongs to another sender's message
    MISSING_PAYLOAD,        // CHAT with no text
    PAYLOAD_TOO_LARGE,
    SEEN_REJECTED,          // message not found, or not addressed to you
    MISSING_CALL_ID,
    CALL_ID_IN_USE,
    CALL_NOT_FOUND,         // no such call, or you're not in it (deliberately the same code)
    INVALID_CALL_STATE      // e.g. accepting a call you placed, or one that is no longer ringing
}
