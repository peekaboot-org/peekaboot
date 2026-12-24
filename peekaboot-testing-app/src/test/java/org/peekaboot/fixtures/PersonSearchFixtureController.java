package org.peekaboot.fixtures;

import jakarta.persistence.EntityManager;
import java.util.List;
import org.peekaboot.testingapp.entity.Person;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.data.repository.Repository;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Searches persons with a query that Spring Data derives from a method name, LIKE and its escape character included. */
@RestController
public class PersonSearchFixtureController {

    public static final String PATH = "/fixtures/person-search";

    private final Persons persons;

    public PersonSearchFixtureController(EntityManager entityManager) {
        this.persons = new JpaRepositoryFactory(entityManager).getRepository(Persons.class);
    }

    @GetMapping(value = PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String search(@RequestParam("lastName") String lastName, @RequestParam("email") String email) {
        return persons.findByLastNameStartingWithAndEmailContaining(lastName, email)
                        .size() + " found";
    }

    /** Built here, so the application's own repository scan never sees it. */
    interface Persons extends Repository<Person, Long> {

        List<Person> findByLastNameStartingWithAndEmailContaining(String lastName, String email);
    }
}
