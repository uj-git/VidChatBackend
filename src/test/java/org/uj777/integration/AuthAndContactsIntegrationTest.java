package org.uj777.integration;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.uj777.integration.TestClient.encode;

class AuthAndContactsIntegrationTest extends IntegrationTestBase {

    @Test
    void registerLoginAndProtectedEndpoints() {
        TestClient.User alice = newUser("alice");
        TestClient api = client();

        TestClient.Response login = api.request("POST", "/auth/login", null,
                "{\"identifier\":\"" + alice.username() + "\",\"password\":\"Passw0rd!it\"}");
        TestClient.Response wrongPassword = api.request("POST", "/auth/login", null,
                "{\"identifier\":\"" + alice.username() + "\",\"password\":\"nope-nope\"}");

        assertThat(login.status()).isEqualTo(200);
        assertThat(login.body().get("phoneNumber").asText()).isEqualTo(alice.phoneNumber());
        assertThat(wrongPassword.status()).isEqualTo(401);
        assertThat(api.get("/users/me", alice).status()).isEqualTo(200);
        assertThat(api.get("/users/me", null).status()).isEqualTo(401);
        assertThat(api.request("GET", "/users/me", "not.a.jwt", null).status()).isEqualTo(401);
    }

    @Test
    void concurrentDuplicateRegisterCreatesOneUserAndNeverReturns401() {
        String phone = "+91990000" + String.format("%05d", System.nanoTime() % 100_000);
        String body = "{\"phoneNumber\":\"" + phone + "\",\"username\":\"race" + System.nanoTime() % 1_000_000
                + "\",\"password\":\"Passw0rd!it\"}";
        TestClient api = client();

        List<Integer> statuses = IntStream.range(0, 5)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> api.request("POST", "/auth/register", null, body).status()))
                .toList().stream().map(CompletableFuture::join).toList();

        assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        assertThat(statuses).allMatch(s -> s == 201 || s == 400 || s == 409);
    }

    @Test
    void unhandledErrorsAreNotReportedAsUnauthorized() {
        TestClient.User alice = newUser("alice");
        TestClient api = client();

        assertThat(api.get("/no-such-endpoint", alice).status()).isEqualTo(404);
        assertThat(api.request("POST", "/auth/login", null, "{not json").status()).isEqualTo(400);
        assertThat(api.get("/error", null).status()).isNotEqualTo(401);
    }

    @Test
    void contactsAreOwnershipChecked() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        TestClient.User mallory = newUser("mallory");
        TestClient api = client();

        TestClient.Response added = api.request("POST", "/contacts", alice.token(), "{\"identifier\":\"" + bob.phoneNumber() + "\"}");
        long contactId = added.body().get("contactId").asLong();

        // IDOR: mallory acting on alice's contact id
        assertThat(api.request("PATCH", "/contacts/" + contactId + "/block", mallory.token(), null).status()).isEqualTo(400);
        assertThat(api.request("PATCH", "/contacts/" + contactId + "/favourite", mallory.token(), null).status()).isEqualTo(400);
        assertThat(api.request("DELETE", "/contacts/" + contactId, mallory.token(), null).status()).isEqualTo(400);

        TestClient.Response list = api.get("/contacts", alice);
        assertThat(added.status()).isEqualTo(201);
        assertThat(list.body()).hasSize(1);
        assertThat(list.body().get(0).get("blocked").asBoolean()).isFalse();
        assertThat(list.body().get(0).get("favorite").asBoolean()).isFalse();
        assertThat(api.request("DELETE", "/contacts/" + contactId, alice.token(), null).status()).isEqualTo(204);
    }

    @Test
    void presenceIsOnlyVisibleForContactsAndHiddenByBlocking() {
        TestClient.User alice = newUser("alice");
        TestClient.User bob = newUser("bob");
        TestClient api = client();

        assertThat(api.get("/presence/" + encode(bob.phoneNumber()), alice).status()).isEqualTo(403);

        api.request("POST", "/contacts", alice.token(), "{\"identifier\":\"" + bob.phoneNumber() + "\"}");
        try (TestClient.Socket ignored = client().connect(bob)) {
            TestClient.sleep(300);
            assertThat(api.get("/presence/" + encode(bob.phoneNumber()), alice).body().get("online").asBoolean()).isTrue();

            long bobsContactForAlice = api.request("POST", "/contacts", bob.token(),
                    "{\"identifier\":\"" + alice.phoneNumber() + "\"}").body().get("contactId").asLong();
            api.request("PATCH", "/contacts/" + bobsContactForAlice + "/block", bob.token(), null);

            TestClient.Response hidden = api.get("/presence/" + encode(bob.phoneNumber()), alice);
            assertThat(hidden.body().get("online").asBoolean()).isFalse();
            assertThat(hidden.body().get("lastSeenAt").isNull()).isTrue();
        }
    }
}
