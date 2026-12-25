package org.peekaboot.testingapp.repository;

import java.util.Optional;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<CustomerOrder, Long> {

    Optional<CustomerOrder> findByReference(String reference);
}
