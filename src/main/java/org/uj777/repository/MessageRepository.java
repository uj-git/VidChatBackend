package org.uj777.repository;

import org.springframework.data.mongodb.repository.Aggregation;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.uj777.entity.Message;
import org.uj777.repository.projection.ConversationSummary;

import java.util.List;

public interface MessageRepository extends MongoRepository<Message, String> {
    List<Message> findBySenderPhoneNumberAndRecipientPhoneNumberOrSenderPhoneNumberAndRecipientPhoneNumberOrderBySentAtAsc(
            String senderA, String recipientA, String senderB, String recipientB
    );

    // One bucket per peer, computed in Mongo rather than by loading every message into the JVM.
    // Scoped by the $match: only messages where ?0 is the sender or the recipient are ever considered.
    @Aggregation(pipeline = {
            "{ $match: { type: 'CHAT', $or: [ { senderPhoneNumber: ?0 }, { recipientPhoneNumber: ?0 } ] } }",
            "{ $sort: { sentAt: -1 } }",
            "{ $group: { _id: { $cond: [ { $eq: ['$senderPhoneNumber', ?0] }, '$recipientPhoneNumber', '$senderPhoneNumber' ] },"
                    + " lastMessage: { $first: '$$ROOT' },"
                    + " unreadCount: { $sum: { $cond: [ { $and: [ { $eq: ['$recipientPhoneNumber', ?0] }, { $ne: ['$status', 'SEEN'] } ] }, 1, 0 ] } } } }",
            "{ $sort: { 'lastMessage.sentAt': -1 } }"
    })
    List<ConversationSummary> findConversationSummaries(String selfPhoneNumber);
}
