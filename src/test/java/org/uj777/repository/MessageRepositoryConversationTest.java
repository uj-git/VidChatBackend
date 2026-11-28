package org.uj777.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.mongo.DataMongoTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.uj777.dto.message.MessageType;
import org.uj777.entity.DeliveryStatus;
import org.uj777.entity.Message;
import org.uj777.repository.projection.ConversationSummary;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// Runs the real aggregation pipeline against a throwaway Mongo -- the pipeline is a string, so only a real server can validate it
@DataMongoTest
@Testcontainers(disabledWithoutDocker = true)
class MessageRepositoryConversationTest {

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:7");

    private static final String ME = "+910000000001";
    private static final String BOB = "+910000000002";
    private static final String CAROL = "+910000000003";
    private static final String DAVE = "+910000000004";
    private static final String EVE = "+910000000005";

    @Autowired
    private MessageRepository messageRepository;

    @BeforeEach
    void clean() {
        messageRepository.deleteAll();
    }

    @Test
    void groupsByPeerSortsNewestFirstAndCountsOnlyUnseenIncoming() {
        save(BOB, ME, "bob 1", 100, DeliveryStatus.SEEN);
        save(BOB, ME, "bob 2", 200, DeliveryStatus.DELIVERED);
        save(BOB, ME, "bob 3", 300, DeliveryStatus.SENT);
        save(ME, BOB, "me to bob", 400, DeliveryStatus.SENT);   // my own unseen message must not count as unread
        save(ME, CAROL, "me to carol", 500, DeliveryStatus.DELIVERED);
        save(CAROL, ME, "carol 1", 50, DeliveryStatus.SEEN);

        List<ConversationSummary> result = messageRepository.findConversationSummaries(ME);

        assertThat(result).extracting(ConversationSummary::peerPhoneNumber).containsExactly(CAROL, BOB);

        ConversationSummary carol = result.get(0);
        assertThat(carol.lastMessage().getPayload()).isEqualTo("me to carol");
        assertThat(carol.lastMessage().getSenderPhoneNumber()).isEqualTo(ME);
        assertThat(carol.lastMessage().getId()).isNotNull();
        assertThat(carol.unreadCount()).isZero();

        ConversationSummary bob = result.get(1);
        assertThat(bob.lastMessage().getPayload()).isEqualTo("me to bob");
        assertThat(bob.lastMessage().getSentAt()).isEqualTo(Instant.ofEpochSecond(400));
        assertThat(bob.unreadCount()).isEqualTo(2);
    }

    @Test
    void neverIncludesConversationsTheCallerIsNotPartOf() {
        save(DAVE, EVE, "private", 100, DeliveryStatus.SENT);
        save(BOB, ME, "hi", 200, DeliveryStatus.SENT);

        List<ConversationSummary> result = messageRepository.findConversationSummaries(ME);

        assertThat(result).extracting(ConversationSummary::peerPhoneNumber).containsExactly(BOB);
        assertThat(messageRepository.findConversationSummaries(DAVE))
                .extracting(ConversationSummary::peerPhoneNumber).containsExactly(EVE);
    }

    @Test
    void returnsEmptyForUserWithNoMessages() {
        save(BOB, CAROL, "not mine", 100, DeliveryStatus.SENT);

        assertThat(messageRepository.findConversationSummaries(ME)).isEmpty();
    }

    private void save(String from, String to, String payload, long epochSecond, DeliveryStatus status) {
        messageRepository.save(Message.builder()
                .senderPhoneNumber(from)
                .recipientPhoneNumber(to)
                .type(MessageType.CHAT)
                .payload(payload)
                .sentAt(Instant.ofEpochSecond(epochSecond))
                .status(status)
                .build());
    }
}
