package org.uj777.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.uj777.dto.contact.AddContactRequest;
import org.uj777.dto.contact.ContactResponse;
import org.uj777.service.ContactService;

import java.util.List;

@RestController
@RequestMapping("/contacts")
@RequiredArgsConstructor
public class ContactController {
    private final ContactService contactService;

    @PostMapping
    public ResponseEntity<ContactResponse> addContact(
            Authentication authentication,
            @Valid @RequestBody AddContactRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(contactService.addContact(authentication.getName(), request));
    }

    @GetMapping
    public ResponseEntity<List<ContactResponse>> getContacts(Authentication authentication) {
        return ResponseEntity.ok(contactService.getContacts(authentication.getName()));
    }

    @DeleteMapping("/{contactId}")
    public  ResponseEntity<ContactResponse> deleteContact(Authentication authentication, @PathVariable Long contactId) {
        contactService.removeContact(authentication.getName(), contactId);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{contactId}/favourite")
    public ResponseEntity<ContactResponse> favouriteContact(Authentication authentication, @PathVariable Long contactId) {
        return ResponseEntity.ok(contactService.toggleFavorite(authentication.getName(), contactId));
    }

    @PatchMapping("/{contactId}/block")
    public ResponseEntity<ContactResponse> toggleBlock(
            Authentication authentication,
            @PathVariable Long contactId) {
        return ResponseEntity.ok(contactService.toggleBlock(authentication.getName(), contactId));
    }
}
