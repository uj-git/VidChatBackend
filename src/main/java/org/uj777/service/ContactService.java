package org.uj777.service;

import org.uj777.dto.contact.AddContactRequest;
import org.uj777.dto.contact.ContactResponse;

import java.util.List;

public interface ContactService {
    ContactResponse addContact(String ownerPhoneNumber, AddContactRequest request);
    List<ContactResponse> getContacts(String ownerPhoneNumber);
    void removeContact(String ownerPhoneNumber, Long contactId);
    ContactResponse toggleFavorite(String ownerPhoneNumber, Long contactId);
    ContactResponse toggleBlock(String ownerPhoneNumber, Long contactId);
    boolean isContact(String ownerPhoneNumber, String otherPhoneNumber);
    // true when blockerPhoneNumber has otherPhoneNumber in their contacts with blocked=true
    boolean isBlockedBy(String blockerPhoneNumber, String otherPhoneNumber);
}