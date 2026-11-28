package org.uj777.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.mongo.DataMongoTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.uj777.dto.message.ChatSaveResult;
import org.uj777.dto.message.MessageResponse;
import org.uj777.entity.DeliveryStatus;
import org.uj777.repository.MessageRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Duplicate-key handling and paging depend on real Mongo behaviour (_id uniqueness, sort, skip/limit)
@DataMongoTest
@Import(MessageServiceImpl.class)
@Testcontainers(disabledWithoutDocker = true)
class MessageServiceImplMongoTest {

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:7");

    private static final String ALICE = "+910000000001";
    private static final String BOB = "+910000000002";
    private static final String MALLORY = "+910000000003";

    @Autowired
    private MessageServiceImpl messageService;
    @Autowired
    private MessageRepository messageRepository;

    @BeforeEach
    void clean() {
        messageRepository.deleteAll();
    }

    @Test
    void sameSenderRetryIsDuplicateAndDoesNotOverwrite() {
        String id = UUID.randomUUID().toString();
        ChatSaveResult first = messageService.saveChat(id, ALICE, BOB, "original");
        ChatSaveResult retry = messageService.saveChat(id, ALICE, BOB, "changed on retry");

        assertThat(first.outcome()).isEqualTo(ChatSaveResult.Outcome.CREATED);
        assertThat(retry.outcome()).isEqualTo(ChatSaveResult.Outcome.DUPLICATE);
        assertThat(messageRepository.findById(id).orElseThrow().getPayload()).isEqualTo("original");
        assertThat(messageRepository.count()).isEqualTo(1);
    }

    @Test
    void anotherSenderReusingTheIdIsAConflictAndCannotOverwrite() {
        String id = UUID.randomUUID().toString();
        messageService.saveChat(id, ALICE, BOB, "alice's message");

        ChatSaveResult hijack = messageService.saveChat(id, MALLORY, BOB, "mallory's message");

        assertThat(hijack.outcome()).isEqualTo(ChatSaveResult.Outcome.CONFLICT);
        assertThat(messageRepository.findById(id).orElseThrow().getSenderPhoneNumber()).isEqualTo(ALICE);
    }

    @Test
    void conversationIsPagedNewestFirstAndFiltersBySince() throws Exception {
        for (int i = 0; i < 5; i++) {
            messageService.saveChat(UUID.randomUUID().toString(), i % 2 == 0 ? ALICE : BOB, i % 2 == 0 ? BOB : ALICE, "m" + i);
            Thread.sleep(5); // distinct sentAt values
        }
        messageService.saveChat(UUID.randomUUID().toString(), MALLORY, BOB, "not in this conversation");

        List<MessageResponse> page0 = messageService.getConversation(ALICE, BOB, 0, 2, null);
        List<MessageResponse> page2 = messageService.getConversation(ALICE, BOB, 2, 2, null);
        Instant cutoff = page0.get(1).sentAt();
        List<MessageResponse> since = messageService.getConversation(BOB, ALICE, 0, 50, cutoff);

        assertThat(page0).extracting(MessageResponse::payload).containsExactly("m4", "m3");
        assertThat(page2).extracting(MessageResponse::payload).containsExactly("m0");
        assertThat(since).extracting(MessageResponse::payload).containsExactly("m4");
        assertThatThrownBy(() -> messageService.getConversation(ALICE, BOB, 0, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> messageService.getConversation(ALICE, BOB, -1, 10, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void undeliveredAreOldestFirstAndMarkDeliveredNeverDowngradesSeen() throws Exception {
        String older = UUID.randomUUID().toString();
        String newer = UUID.randomUUID().toString();
        messageService.saveChat(older, ALICE, BOB, "1");
        Thread.sleep(5);
        messageService.saveChat(newer, ALICE, BOB, "2");

        assertThat(messageService.findUndelivered(BOB)).extracting(m -> m.getId()).containsExactly(older, newer);

        messageService.markSeen(older, BOB);
        messageService.markDelivered(older);
        messageService.markDelivered(newer);

        assertThat(messageRepository.findById(older).orElseThrow().getStatus()).isEqualTo(DeliveryStatus.SEEN);
        assertThat(messageRepository.findById(newer).orElseThrow().getStatus()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(messageService.findUndelivered(BOB)).isEmpty();
    }
}
