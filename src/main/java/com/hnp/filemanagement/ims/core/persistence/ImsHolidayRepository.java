package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsHoliday;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

public interface ImsHolidayRepository extends JpaRepository<ImsHoliday, Integer> {
    boolean existsByHolidayDate(LocalDate date);
    List<ImsHoliday> findByHolidayDateBetweenOrderByHolidayDateAsc(LocalDate start, LocalDate end);
    List<ImsHoliday> findAllByOrderByHolidayDateDesc();
}
