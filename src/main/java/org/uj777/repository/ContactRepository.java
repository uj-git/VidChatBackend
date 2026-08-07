package org.uj777.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.uj777.entity.Contact;

import java.util.List;
import java.util.Optional;

public interface ContactRepository extends JpaRepository<Contact,Long> {
    List<Contact> findByOwnerId(Long ownerId);
    Optional<Contact> findOwnerByContactUserId(Long ownerId, Long contactUserId);
    boolean existsOwnerByContactUserId(Long ownerId, Long contactUserId);
}
