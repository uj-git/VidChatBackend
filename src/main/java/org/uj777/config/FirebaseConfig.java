package org.uj777.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

// Only created when FIREBASE_CREDENTIALS_PATH is set. Without it there is no FirebaseMessaging bean and
// PushNotificationServiceImpl falls back to logging, so local dev and tests need no Firebase project.
// If the path IS set but unreadable, startup fails: a misconfigured production push is not something to discover later.
@Configuration
@ConditionalOnExpression("!'${firebase.credentials-path:}'.isBlank()")
public class FirebaseConfig {

    @Bean
    public FirebaseMessaging firebaseMessaging(@Value("${firebase.credentials-path}") String credentialsPath) throws IOException {
        FirebaseApp app;
        if (FirebaseApp.getApps().isEmpty()) {
            try (InputStream credentials = new FileInputStream(credentialsPath)) {
                app = FirebaseApp.initializeApp(FirebaseOptions.builder()
                        .setCredentials(GoogleCredentials.fromStream(credentials))
                        .build());
            }
        } else {
            app = FirebaseApp.getInstance();
        }
        return FirebaseMessaging.getInstance(app);
    }
}
