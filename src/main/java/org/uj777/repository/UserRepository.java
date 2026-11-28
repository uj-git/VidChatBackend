package org.uj777.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import org.uj777.entity.User;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByPhoneNumber(String phoneNumber);
    Optional<User> findByUsername(String userName);
    Optional<User> findByEmail(String email);
    boolean existsByPhoneNumber(String phoneNumber);
    boolean existsByUsername(String username);
    boolean existsByEmail(String email);
    List<User> findByPhoneNumberIn(Collection<String> phoneNumbers);

    // conditional on the token, so clearing a dead token can't wipe a fresh one the device registered meanwhile
    @Modifying
    @Transactional
    @Query("update User u set u.deviceToken = null where u.phoneNumber = :phoneNumber and u.deviceToken = :deviceToken")
    int clearDeviceTokenIfMatches(@Param("phoneNumber") String phoneNumber, @Param("deviceToken") String deviceToken);
}
