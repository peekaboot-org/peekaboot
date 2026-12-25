package org.peekaboot.testingapp.repository;

import java.util.List;
import org.peekaboot.testingapp.entity.CartLine;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CartLineRepository extends JpaRepository<CartLine, Long> {

    List<CartLine> findByCustomerIdOrderById(long customerId);
}
