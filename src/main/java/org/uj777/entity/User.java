package org.uj777.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "users",
        uniqueConstraints = {
                @UniqueConstraint(columnNames = "phone_number"),
                @UniqueConstraint(columnNames = "email"),
                @UniqueConstraint(columnNames = "user_name")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 16 = optional "+" plus the 15-digit E.164 maximum; must agree with the RegisterUserRequest regex
    @Column(name = "phone_number", unique = true, nullable = false, length = 16)
    private String phoneNumber;

    @Column(unique = true, length = 100)
    private String email;

    @Column(name = "user_name", nullable = false, unique = true, length = 30)
    private String username;

    @Column(nullable = false, length = 100)
    private String password;

    @Column(name = "display_name", length = 50)
    private String displayName;

    @Column(name = "device_token")
    private String deviceToken;

    @CreationTimestamp
    private LocalDateTime createdAt;
}
