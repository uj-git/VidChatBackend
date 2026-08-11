package org.uj777.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.uj777.dto.message.MessageType;

import java.time.Instant;

@Document(collection = "messages")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Message {

    @Id
    private String id;

    private String senderPhoneNumber;
    private String recipientPhoneNumber;
    private MessageType type;
    private String payload;
    private Instant sentAt;

    @Builder.Default
    private DeliveryStatus status = DeliveryStatus.SENT;
}
