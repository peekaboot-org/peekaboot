package org.peekaboot.testingapp.integration;

import org.peekaboot.testingapp.entity.Person;
import org.peekaboot.testingapp.repository.PersonRepository;

/** A person of the test's own, since other classes in the same JVM may change the seeded ones. */
final class PersonFixtures {

    private PersonFixtures() {}

    static Person saveGrace(PersonRepository repository, String email) {
        Person person = new Person();
        person.setFirstName("Grace");
        person.setLastName("Hopper");
        person.setEmail(email);
        return repository.save(person);
    }
}
