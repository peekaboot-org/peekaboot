package org.peekaboot.testingapp.repository;

import java.util.List;
import org.peekaboot.testingapp.entity.TrackingEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TrackingEventRepository extends JpaRepository<TrackingEvent, Long> {

    List<TrackingEvent> findByParcelNumberOrderByHappenedAt(String parcelNumber);
}
