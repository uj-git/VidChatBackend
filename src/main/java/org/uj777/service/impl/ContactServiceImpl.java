package org.uj777.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.uj777.dto.contact.AddContactRequest;
import org.uj777.dto.contact.ContactResponse;
import org.uj777.entity.Contact;
import org.uj777.entity.User;
import org.uj777.repository.ContactRepository;
import org.uj777.repository.UserRepository;
import org.uj777.service.ContactService;

import java.util.List;

// Contact.owner/contactUser are LAZY (see Decisions.md), so every method that touches them must run inside a
// transaction. Open-session-in-view is disabled, so the request no longer holds a session open for them.
@Service
@Transactional
@RequiredArgsConstructor
public class ContactServiceImpl implements ContactService {

    private final ContactRepository contactRepository;
    private final UserRepository userRepository;

    @Override
    public ContactResponse addContact(String ownerPhoneNumber, AddContactRequest request) {
        User owner = userRepository.findByPhoneNumber(ownerPhoneNumber)
                .orElseThrow(() -> new IllegalArgumentException("Owner not found"));

        User contactUser = userRepository.findByUsername(request.identifier())
                .or(() -> userRepository.findByPhoneNumber(request.identifier()))
                .or(() -> userRepository.findByEmail(request.identifier()))
                .orElseThrow(() -> new IllegalArgumentException("No user found with that username, phone number. or email"));

        if(owner.getId().equals(contactUser.getId())) {
            throw new IllegalArgumentException("You cannot add yourself as a contact");
        }

        if(contactRepository.existsByOwnerIdAndContactUserId(owner.getId(), contactUser.getId())) {
            throw new IllegalArgumentException("This user is already in your contacts");
        }

        Contact contact = Contact.builder()
                .owner(owner)
                .contactUser(contactUser)
                .build();

        return toResponse(contactRepository.save(contact));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ContactResponse> getContacts(String ownerPhoneNumber) {
        User owner = userRepository.findByPhoneNumber(ownerPhoneNumber)
                .orElseThrow(() -> new IllegalArgumentException("Owner not found"));
        return contactRepository.findByOwnerId(owner.getId())
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    public void removeContact(String ownerPhoneNumber, Long contactId) {
        Contact contact = findOwnedContactOrThrow(ownerPhoneNumber, contactId);
        contactRepository.delete(contact);
    }

    @Override
    public ContactResponse toggleFavorite(String ownerPhoneNumber, Long contactId) {
        Contact contact = findOwnedContactOrThrow(ownerPhoneNumber, contactId);
        contact.setFavorite(!contact.getFavorite());
        return toResponse(contactRepository.save(contact));
    }

    @Override
    public ContactResponse toggleBlock(String ownerPhoneNumber, Long contactId) {
        Contact contact = findOwnedContactOrThrow(ownerPhoneNumber, contactId);
        contact.setBlocked(!contact.getBlocked());
        return toResponse(contactRepository.save(contact));
    }

    @Override
    public boolean isContact(String ownerPhoneNumber, String otherPhoneNumber) {
        return contactRepository.existsByOwner_PhoneNumberAndContactUser_PhoneNumber(ownerPhoneNumber, otherPhoneNumber);
    }

    @Override
    public boolean isBlockedBy(String blockerPhoneNumber, String otherPhoneNumber) {
        return contactRepository.existsByOwner_PhoneNumberAndContactUser_PhoneNumberAndBlockedTrue(
                blockerPhoneNumber, otherPhoneNumber);
    }

    private Contact findOwnedContactOrThrow(String ownerPhoneNumber, Long contactId) {
        Contact contact = contactRepository.findById(contactId)
                .orElseThrow(() -> new IllegalArgumentException("Contact not found"));

        if (!contact.getOwner().getPhoneNumber().equals(ownerPhoneNumber)) {
            throw new IllegalArgumentException("This contact does not belong to you");
        }
        return contact;
    }

    private ContactResponse toResponse(Contact contact) {
        User u = contact.getContactUser();
        return new ContactResponse(
                contact.getId(), u.getId(), u.getUsername(), u.getDisplayName(),
                u.getPhoneNumber(), contact.getNickname(), contact.getBlocked(),
                contact.getFavorite(), contact.getCreatedAt()
        );
    }
}
