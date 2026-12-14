package mobi.chouette.exchange.netexprofile.exporter.producer;

import mobi.chouette.common.Context;
import mobi.chouette.exchange.netexprofile.exporter.ExportableData;
import mobi.chouette.exchange.netexprofile.exporter.ExportableNetexData;
import mobi.chouette.exchange.netexprofile.exporter.NetexprofileExportParameters;
import mobi.chouette.model.CalendarDay;
import mobi.chouette.model.KeyValue;
import mobi.chouette.model.Period;
import mobi.chouette.model.Timetable;
import mobi.chouette.model.type.DayTypeEnum;
import org.rutebanken.netex.model.*;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static mobi.chouette.common.Constant.CONFIGURATION;
import static mobi.chouette.common.Constant.EXTERNAL_REF;

public class CalendarFranceProducer extends NetexProducer {

	private static final KeyListStructureProducer keyListStructureProducer = new KeyListStructureProducer();

    public void produce(Context context, ExportableData exportableData, ExportableNetexData exportableNetexData) {
        int uniqueID = 0;
		NetexprofileExportParameters configuration = (NetexprofileExportParameters) context.get(CONFIGURATION);

        for (Timetable timetable : exportableData.getTimetables()) {

            String netexDaytypeId = NetexProducerUtils.generateNetexId(timetable);
            netexDaytypeId += ":LOC";
            if (!exportableNetexData.getSharedDayTypes().containsKey(netexDaytypeId)) {
                DayType dayType = netexFactory.createDayType();
                NetexProducerUtils.populateIdAndVersion(timetable, dayType);

                List<DayOfWeekEnumeration> dayOfWeekEnumerations = NetexProducerUtils.toDayOfWeekEnumerationIDFM(timetable.getDayTypes());
                if (!dayOfWeekEnumerations.isEmpty()) {
                    if (timetable.getPeriods().stream().allMatch(period -> period.getStartDate().isBefore(period.getEndDate()))) {
                        dayType.setProperties(createPropertiesOfDay_RelStructure(dayOfWeekEnumerations));
                        NetexProducerUtils.addAlternateIdentifier(dayType, timetable.getObjectId());
                    }
                }

                exportableNetexData.getSharedDayTypes().put(netexDaytypeId, dayType);

                DayTypeRefStructure dayTypeRef = netexFactory.createDayTypeRefStructure();
                NetexProducerUtils.populateReferenceIDFM(timetable, dayTypeRef);

                if (!timetable.getCalendarDays().isEmpty()) {
                    // Timetable with dates: export all active days as a single UicOperatingPeriod (ValidDayBits)
                    // instead of one DayTypeAssignment per date, which made calendar files huge
                    String dayTypeAssignmentId = netexDaytypeId.replace("DayType", "DayTypeAssignment");
                    dayTypeAssignmentId = dayTypeAssignmentId.substring(0, dayTypeAssignmentId.indexOf(":LOC")) + "-" + uniqueID + ":LOC";
                    uniqueID++;
                    DayTypeAssignment dayTypeAssignment = createUicDayTypeAssignment(timetable, netexDaytypeId, dayTypeAssignmentId, dayTypeRef, exportableNetexData);
                    if (dayTypeAssignment != null) {
                        dayTypeAssignment.setKeyList(createExternalRefKeyList(timetable, configuration));
                        exportableNetexData.getSharedDayTypeAssignments().add(dayTypeAssignment);
                    }
                    continue;
                }

                // Operating periods
                for (int i = 0; i < timetable.getPeriods().size(); i++) {
                    // Assign operatingperiod or date to daytype
                    String dayTypeAssignmentId = netexDaytypeId.replace("DayType", "DayTypeAssignment");
                    dayTypeAssignmentId = dayTypeAssignmentId.substring(0, dayTypeAssignmentId.indexOf(":LOC")) + "-" + uniqueID + ":LOC";
                    uniqueID++;
                    DayTypeAssignment dayTypeAssignment;

                    Period p = timetable.getPeriods().get(i);
                    if (p.getStartDate().isBefore(p.getEndDate())) {
                        OperatingPeriodRefStructure operatingPeriodRef = netexFactory.createOperatingPeriodRefStructure();
                        // Create Operating period
                        String operatingPeriodId = netexDaytypeId.replace("DayType", "OperatingPeriod").replace(":LOC", "") + "-" + i + ":LOC";
                        LocalDateTime toDate =p.getEndDate().atTime(23, 59, 59);
                        OperatingPeriod operatingPeriod = new OperatingPeriod().withVersion(dayType.getVersion())
                                .withId(operatingPeriodId)
                                .withFromDate(p.getStartDate().atStartOfDay())
                                .withToDate(toDate);

                        NetexProducerUtils.addAlternateIdentifier(operatingPeriod, operatingPeriodId);
                        if (!exportableNetexData.getSharedOperatingPeriods().containsKey(operatingPeriodId)) {
                            exportableNetexData.getSharedOperatingPeriods().put(operatingPeriodId, operatingPeriod);
                        }

                        NetexProducerUtils.populateReference(operatingPeriod, operatingPeriodRef, true);
                        operatingPeriodRef.setVersion("any");
                        dayTypeAssignment = netexFactory.createDayTypeAssignment()
                                .withId(dayTypeAssignmentId)
                                .withVersion(NETEX_DEFAULT_OBJECT_VERSION)
                                .withOrder(BigInteger.valueOf(i+1))
                                .withDayTypeRef(netexFactory.createDayTypeRef(dayTypeRef))
                                .withOperatingPeriodRef(netexFactory.createOperatingPeriodRef(operatingPeriodRef));
                    } else {
                        dayTypeAssignment = netexFactory.createDayTypeAssignment()
                                .withId(dayTypeAssignmentId)
                                .withVersion(NETEX_DEFAULT_OBJECT_VERSION)
                                .withOrder(BigInteger.valueOf(i+1))
                                .withDayTypeRef(netexFactory.createDayTypeRef(dayTypeRef))
                                .withDate(p.getStartDate().atStartOfDay());
                    }
                    NetexProducerUtils.addAlternateIdentifier(dayTypeAssignment, dayTypeAssignmentId);

					dayTypeAssignment.setKeyList(createExternalRefKeyList(timetable, configuration));

                    exportableNetexData.getSharedDayTypeAssignments().add(dayTypeAssignment);
                }

            }
        }

    }

    /**
     * Build a DayTypeAssignment referencing a UicOperatingPeriod whose ValidDayBits hold every active day of the timetable
     * (periods filtered by day types, plus included dates, minus excluded dates).
     *
     * @return the assignment, or null if the timetable has no active day
     */
    private DayTypeAssignment createUicDayTypeAssignment(Timetable timetable, String netexDaytypeId, String dayTypeAssignmentId,
                                                         DayTypeRefStructure dayTypeRef, ExportableNetexData exportableNetexData) {
        Set<LocalDate> includedDates = new HashSet<>();
        Set<LocalDate> excludedDates = new HashSet<>();
        for (CalendarDay day : timetable.getCalendarDays()) {
            if (Boolean.FALSE.equals(day.getIncluded())) {
                excludedDates.add(day.getDate());
            } else {
                includedDates.add(day.getDate());
            }
        }
        includedDates.removeAll(excludedDates);

        LocalDate start = null;
        LocalDate end = null;
        for (LocalDate date : includedDates) {
            if (start == null || date.isBefore(start)) start = date;
            if (end == null || date.isAfter(end)) end = date;
        }
        int dayTypesMask = timetable.getIntDayTypes() == null ? 0 : timetable.getIntDayTypes();
        if (dayTypesMask != 0) {
            for (Period period : timetable.getPeriods()) {
                if (start == null || period.getStartDate().isBefore(start)) start = period.getStartDate();
                if (end == null || period.getEndDate().isAfter(end)) end = period.getEndDate();
            }
        }
        if (start == null) {
            return null;
        }

        StringBuilder validDayBits = new StringBuilder();
        LocalDate firstActive = null;
        int lastActiveIndex = -1;
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            boolean active = isActive(timetable, date, includedDates, excludedDates, dayTypesMask);
            if (active) {
                if (firstActive == null) firstActive = date;
                lastActiveIndex = validDayBits.length();
            }
            if (firstActive != null) {
                validDayBits.append(active ? '1' : '0');
            }
        }
        if (firstActive == null) {
            return null;
        }
        validDayBits.setLength(lastActiveIndex + 1);
        LocalDate lastActive = firstActive.plusDays(lastActiveIndex);

        String uicOperatingPeriodId = netexDaytypeId.replace("DayType", "UicOperatingPeriod");
        UicOperatingPeriod uicOperatingPeriod = netexFactory.createUicOperatingPeriod()
                .withVersion(NETEX_DEFAULT_OBJECT_VERSION)
                .withId(uicOperatingPeriodId)
                .withFromDate(firstActive.atStartOfDay())
                .withToDate(lastActive.atTime(23, 59, 59))
                .withValidDayBits(validDayBits.toString());
        NetexProducerUtils.addAlternateIdentifier(uicOperatingPeriod, uicOperatingPeriodId);
        exportableNetexData.getSharedUicOperatingPeriods().put(uicOperatingPeriodId, uicOperatingPeriod);

        OperatingPeriodRefStructure operatingPeriodRef = netexFactory.createOperatingPeriodRefStructure();
        NetexProducerUtils.populateReference(uicOperatingPeriod, operatingPeriodRef, true);
        operatingPeriodRef.setVersion("any");

        DayTypeAssignment dayTypeAssignment = netexFactory.createDayTypeAssignment()
                .withId(dayTypeAssignmentId)
                .withVersion(NETEX_DEFAULT_OBJECT_VERSION)
                .withOrder(BigInteger.ONE)
                .withDayTypeRef(netexFactory.createDayTypeRef(dayTypeRef))
                .withOperatingPeriodRef(netexFactory.createOperatingPeriodRef(operatingPeriodRef));
        NetexProducerUtils.addAlternateIdentifier(dayTypeAssignment, dayTypeAssignmentId);
        return dayTypeAssignment;
    }

    /**
     * Same rule as {@link Timetable#isActiveOn(LocalDate)}, using pre-computed date sets
     */
    private boolean isActive(Timetable timetable, LocalDate date, Set<LocalDate> includedDates, Set<LocalDate> excludedDates, int dayTypesMask) {
        if (includedDates.contains(date)) {
            return true;
        }
        if (excludedDates.contains(date) || dayTypesMask == 0) {
            return false;
        }
        int dayOfWeekFlag = DayTypeEnum.from(date.getDayOfWeek()).buildBitMask();
        if ((dayTypesMask & dayOfWeekFlag) != dayOfWeekFlag) {
            return false;
        }
        for (Period period : timetable.getPeriods()) {
            if (period.contains(date)) {
                return true;
            }
        }
        return false;
    }

    private KeyListStructure createExternalRefKeyList(Timetable timetable, NetexprofileExportParameters configuration) {
        List<KeyValue> keyValues = new ArrayList<>();
        KeyValue keyValue = new KeyValue();
        keyValue.setKey(EXTERNAL_REF);
        keyValue.setValue(timetable.getObjectId().contains(":") && timetable.getObjectId().split(":")[2] != null ? timetable.getObjectId().split(":")[2] : timetable.getObjectId());
        keyValue.setTypeOfKey("ALTERNATIVE_IDENTIFIER");
        keyValues.add(keyValue);
        return keyListStructureProducer.produce(keyValues, configuration.isExportExternalIds());
    }

    private PropertiesOfDay_RelStructure createPropertiesOfDay_RelStructure(List<DayOfWeekEnumeration> dayOfWeekEnumerations) {
        PropertiesOfDay_RelStructure propertiesOfDay = netexFactory.createPropertiesOfDay_RelStructure();
        for (DayOfWeekEnumeration dayOfWeekEnumeration : dayOfWeekEnumerations) {
            PropertyOfDay propertyOfDay = netexFactory.createPropertyOfDay();
            propertyOfDay.getDaysOfWeek().add(dayOfWeekEnumeration);
            propertiesOfDay.getPropertyOfDay().add(propertyOfDay);
        }
        return propertiesOfDay;
    }
}
