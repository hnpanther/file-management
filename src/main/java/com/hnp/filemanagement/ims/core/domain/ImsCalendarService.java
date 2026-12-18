package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.core.persistence.ImsHolidayRepository;
import com.hnp.filemanagement.ims.core.persistence.ImsLookupRepository;
import com.hnp.filemanagement.ims.port.ImsAuditPort;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Basic data lookups (CORE-04/05) and Jalali work calendar (CORE-07) skipping Iranian weekends
 * (Fridays) and configured public holidays.
 */
@Service
@Transactional(readOnly = true)
public class ImsCalendarService {

    public record LookupDTO(int id, String category, String stableKey, String labelFa,
                            String labelEn, int sortOrder, boolean active) {}

    public record HolidayDTO(int id, LocalDate holidayDate, String title) {}

    private final ImsLookupRepository lookupRepository;
    private final ImsHolidayRepository holidayRepository;
    private final ImsAuditPort auditPort;
    private final Clock clock;

    public ImsCalendarService(ImsLookupRepository lookupRepository,
                              ImsHolidayRepository holidayRepository,
                              ImsAuditPort auditPort,
                              Clock clock) {
        this.lookupRepository = lookupRepository;
        this.holidayRepository = holidayRepository;
        this.auditPort = auditPort;
        this.clock = clock;
    }

    public List<LookupDTO> listAllLookups() {
        return lookupRepository.findAllByOrderByCategoryAscSortOrderAscIdAsc().stream()
                .map(ImsCalendarService::toDto).toList();
    }

    public List<LookupDTO> listActiveLookups(String category) {
        return lookupRepository.findByCategoryIgnoreCaseAndActiveTrueOrderBySortOrderAscIdAsc(category).stream()
                .map(ImsCalendarService::toDto).toList();
    }

    @Transactional
    public LookupDTO createLookup(String category, String stableKey, String labelFa,
                                  String labelEn, int sortOrder, int principalId) {
        String cat = requireText(category, "category").toUpperCase();
        String key = requireText(stableKey, "stableKey").toUpperCase();
        String fa = requireText(labelFa, "labelFa");
        if (lookupRepository.findByCategoryIgnoreCaseAndStableKeyIgnoreCase(cat, key).isPresent()) {
            throw new DuplicateResourceException("lookup already exists: " + cat + "/" + key);
        }
        ImsLookup row = new ImsLookup();
        row.setCategory(cat);
        row.setStableKey(key);
        row.setLabelFa(fa);
        row.setLabelEn(labelEn != null ? labelEn.trim() : null);
        row.setSortOrder(sortOrder);
        row.setActive(true);
        row.setCreatedAt(Instant.now(clock));
        lookupRepository.save(row);
        auditPort.record(EntityEnum.AppSetting, row.getId(), ActionEnum.CREATE, principalId,
                "CREATE IMS LOOKUP", "Create IMS lookup " + cat + "/" + key);
        return toDto(row);
    }

    @Transactional
    public void toggleLookup(int id, boolean active, int principalId) {
        ImsLookup row = lookupRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("lookup not found, id=" + id));
        row.setActive(active);
        auditPort.record(EntityEnum.AppSetting, row.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "TOGGLE IMS LOOKUP", "Set IMS lookup id=" + id + " active=" + active);
    }

    public List<HolidayDTO> listHolidays() {
        return holidayRepository.findAllByOrderByHolidayDateDesc().stream()
                .map(h -> new HolidayDTO(h.getId(), h.getHolidayDate(), h.getTitle())).toList();
    }

    @Transactional
    public HolidayDTO addHoliday(LocalDate date, String title, int principalId) {
        if (date == null) {
            throw new InvalidDataException("holiday date is required", "ims.error.requiredField");
        }
        String cleanTitle = requireText(title, "title");
        if (holidayRepository.existsByHolidayDate(date)) {
            throw new DuplicateResourceException("holiday already exists for " + date);
        }
        ImsHoliday h = new ImsHoliday();
        h.setHolidayDate(date);
        h.setTitle(cleanTitle);
        h.setCreatedByUserId(principalId);
        h.setCreatedAt(Instant.now(clock));
        holidayRepository.save(h);
        auditPort.record(EntityEnum.AppSetting, h.getId(), ActionEnum.CREATE, principalId,
                "ADD IMS HOLIDAY", "Add holiday " + date + " (" + cleanTitle + ")");
        return new HolidayDTO(h.getId(), h.getHolidayDate(), h.getTitle());
    }

    @Transactional
    public void deleteHoliday(int id, int principalId) {
        ImsHoliday h = holidayRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("holiday not found, id=" + id));
        holidayRepository.delete(h);
        auditPort.record(EntityEnum.AppSetting, id, ActionEnum.DELETE, principalId,
                "DELETE IMS HOLIDAY", "Delete holiday " + h.getHolidayDate());
    }

    /**
     * Adds {@code workingDays} business days to {@code startDate}, skipping Fridays and registered
     * rows in {@code ims_holiday}.
     */
    public LocalDate addWorkingDays(LocalDate startDate, int workingDays) {
        if (workingDays <= 0) {
            return startDate;
        }
        LocalDate horizon = startDate.plusDays(Math.max(30L, workingDays * 3L));
        Set<LocalDate> holidays = holidayRepository
                .findByHolidayDateBetweenOrderByHolidayDateAsc(startDate, horizon)
                .stream().map(ImsHoliday::getHolidayDate).collect(Collectors.toSet());
        LocalDate cursor = startDate;
        int added = 0;
        while (added < workingDays) {
            cursor = cursor.plusDays(1);
            if (cursor.isAfter(horizon)) {
                horizon = cursor.plusDays(60);
                holidays.addAll(holidayRepository
                        .findByHolidayDateBetweenOrderByHolidayDateAsc(cursor, horizon)
                        .stream().map(ImsHoliday::getHolidayDate).collect(Collectors.toSet()));
            }
            if (cursor.getDayOfWeek() != DayOfWeek.FRIDAY && !holidays.contains(cursor)) {
                added++;
            }
        }
        return cursor;
    }

    private static String requireText(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new InvalidDataException(field + " is required", "ims.error.requiredField");
        }
        return v.trim();
    }

    private static LookupDTO toDto(ImsLookup l) {
        return new LookupDTO(l.getId(), l.getCategory(), l.getStableKey(), l.getLabelFa(),
                l.getLabelEn(), l.getSortOrder(), l.isActive());
    }
}
