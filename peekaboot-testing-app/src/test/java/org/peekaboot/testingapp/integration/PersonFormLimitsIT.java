package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.entity.Person;
import org.peekaboot.testingapp.repository.PersonRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/** The person edit form stops at the column widths, so a visitor cannot store unbounded text. */
class PersonFormLimitsIT extends TestingAppITBase {

    @Autowired
    private PersonRepository personRepository;

    private Person person;

    @BeforeEach
    void seedAPerson() {
        Person seeded = new Person();
        seeded.setFirstName("Ada");
        seeded.setLastName("Lovelace");
        seeded.setEmail("ada@example.com");
        person = personRepository.save(seeded);
    }

    @AfterEach
    void removeThePerson() {
        personRepository.deleteById(person.getId());
    }

    @Test
    void aFirstNameOfOneHundredCharactersIsSaved() {
        String firstName = "a".repeat(100);

        ResponseEntity<String> response = api.postForm(editPath(), edit(firstName, "Lovelace", "ada@example.com"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation()).hasPath("/persons/" + person.getId());
        assertThat(storedPerson().getFirstName()).isEqualTo(firstName);
    }

    @Test
    void aFirstNameOverOneHundredCharactersIsRefused() {
        ResponseEntity<String> response =
                api.postForm(editPath(), edit("a".repeat(101), "Lovelace", "ada@example.com"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(storedPerson().getFirstName()).isEqualTo("Ada");
    }

    @Test
    void aLastNameOfOneHundredCharactersIsSaved() {
        String lastName = "a".repeat(100);

        ResponseEntity<String> response = api.postForm(editPath(), edit("Ada", lastName, "ada@example.com"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(storedPerson().getLastName()).isEqualTo(lastName);
    }

    @Test
    void aLastNameOverOneHundredCharactersIsRefused() {
        ResponseEntity<String> response = api.postForm(editPath(), edit("Ada", "a".repeat(101), "ada@example.com"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(storedPerson().getLastName()).isEqualTo("Lovelace");
    }

    @Test
    void anEmailOver255CharactersIsRefused() {
        String email = "a".repeat(256 - "@example.com".length()) + "@example.com";

        ResponseEntity<String> response = api.postForm(editPath(), edit("Ada", "Lovelace", email));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(storedPerson().getEmail()).isEqualTo("ada@example.com");
    }

    private String editPath() {
        return "/persons/" + person.getId();
    }

    private Person storedPerson() {
        return personRepository.findById(person.getId()).orElseThrow();
    }

    private static MultiValueMap<String, String> edit(String firstName, String lastName, String email) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("_method", "put");
        form.add("firstName", firstName);
        form.add("lastName", lastName);
        form.add("email", email);
        return form;
    }
}
