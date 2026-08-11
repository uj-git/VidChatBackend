package org.uj777.repository;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.uj777.entity.Message;

import java.util.List;

public interface MessageRepository extends MongoRepository<Message, String> {
    List<Message> findBySenderPhoneNumberAndRecipientPhoneNumberOrSenderPhoneNumberAndRecipientPhoneNumberOrderBySentAtAsc(
            String senderA, String recipientA, String senderB, String recipientB
    );
}
