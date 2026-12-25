package org.peekaboot.testingapp.repository;

import java.util.List;
import org.peekaboot.testingapp.entity.GoodsReceipt;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GoodsReceiptRepository extends JpaRepository<GoodsReceipt, Long> {

    List<GoodsReceipt> findTop10ByOrderByIdDesc();
}
