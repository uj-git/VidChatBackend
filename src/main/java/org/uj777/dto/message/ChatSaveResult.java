package org.uj777.dto.message;

import org.uj777.entity.Message;

// Outcome of persisting a CHAT under its client-minted id. DUPLICATE = the same sender retried an id that is
// already stored (re-ack, don't re-route); CONFLICT = the id belongs to someone else's message (reject).
public record ChatSaveResult(Outcome outcome, Message message) {
    public enum Outcome { CREATED, DUPLICATE, CONFLICT }
}
