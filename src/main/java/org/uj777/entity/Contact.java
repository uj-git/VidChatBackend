package org.uj777.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "contacts",  uniqueConstraints = @UniqueConstraint(columnNames = {"owner_id", "contact_user_id"}))
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class Contact {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_id", nullable = false)
    private User owner;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "contact_user_id", nullable = false)
    private User contactUser;

    @Column(length = 50)
    private String nickname;

    @Column(nullable = false)
    @Builder.Default
    private Boolean blocked = false;

    @Column(nullable = false)
    @Builder.Default
    private Boolean favorite = false;

    @CreationTimestamp
    private LocalDateTime createdAt;
}
