package mobi.chouette.exchange.netexprofile.parser;

import lombok.extern.log4j.Log4j;
import mobi.chouette.common.Context;
import mobi.chouette.common.TimeUtil;
import mobi.chouette.exchange.NetexParserUtils;
import mobi.chouette.exchange.importer.Parser;
import mobi.chouette.exchange.importer.ParserFactory;
import mobi.chouette.exchange.netexprofile.Constant;
import mobi.chouette.exchange.netexprofile.importer.util.NetexImportUtil;
import mobi.chouette.exchange.netexprofile.util.NetexObjectUtil;
import mobi.chouette.exchange.netexprofile.util.NetexReferential;
import mobi.chouette.model.CalendarDay;
import mobi.chouette.model.Period;
import mobi.chouette.model.Timetable;
import mobi.chouette.model.type.DayTypeEnum;
import mobi.chouette.model.util.ObjectFactory;
import mobi.chouette.model.util.Referential;
import org.apache.commons.lang3.StringUtils;
import org.rutebanken.helper.calendar.CalendarPattern;
import org.rutebanken.helper.calendar.CalendarPatternAnalyzer;
import org.rutebanken.netex.model.*;

import javax.xml.bind.JAXBElement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Log4j
public class ServiceCalendarFrameParser extends NetexParser implements Parser, Constant {

    static final String LOCAL_CONTEXT = "ServiceCalendar";
    static final String VALID_BETWEEN = "validBetween";

    @Override
    public void parse(Context context) throws Exception {
        NetexReferential netexReferential = (NetexReferential) context.get(NETEX_REFERENTIAL);
        ServiceCalendarFrame serviceCalendarFrame = (ServiceCalendarFrame) context.get(NETEX_LINE_DATA_CONTEXT);
        ValidBetween validBetween = getValidBetweenForFrame(context);


        if (serviceCalendarFrame.getDayTypes() != null) {
            for (JAXBElement<? extends DataManagedObjectStructure> dayTypeElement : serviceCalendarFrame.getDayTypes().getDayType_()) {
                DayType dayType = (DayType) dayTypeElement.getValue();
                String generatedDayTypeId = NetexImportUtil.composeObjectIdFromNetexId(context, "Timetable", dayType.getId());
                dayType.setId(generatedDayTypeId);
                NetexObjectUtil.addDayTypeRef(netexReferential, dayType.getId(), dayType);
                addValidBetween(context, dayType.getId(), validBetween);
            }
        }
        if (serviceCalendarFrame.getDayTypeAssignments() != null) {
            for (DayTypeAssignment dayTypeAssignment : serviceCalendarFrame.getDayTypeAssignments().getDayTypeAssignment()) {
                String generatedDayTypeId = NetexImportUtil.composeObjectIdFromNetexId(context, "Timetable", dayTypeAssignment.getDayTypeRef().getValue().getRef());
                dayTypeAssignment.getDayTypeRef().getValue().setRef(generatedDayTypeId);
                NetexObjectUtil.addDayTypeAssignmentRef(netexReferential, generatedDayTypeId, dayTypeAssignment);
            }
        }
        if (serviceCalendarFrame.getOperatingPeriods() != null) {
            for (OperatingPeriod_VersionStructure operatingPeriodStruct : serviceCalendarFrame.getOperatingPeriods().getOperatingPeriodOrUicOperatingPeriod()) {

                if (operatingPeriodStruct instanceof OperatingPeriod) {
                    OperatingPeriod operatingPeriod = (OperatingPeriod) operatingPeriodStruct;
                    NetexObjectUtil.addOperatingPeriodRef(netexReferential, operatingPeriod.getId(), operatingPeriod);
                } else {
                    UicOperatingPeriod uicOpPeriod = (UicOperatingPeriod) operatingPeriodStruct;
                    NetexObjectUtil.addOperatingPeriodRef(netexReferential, uicOpPeriod.getId(), uicOpPeriod);
                }
            }
        }
        if (serviceCalendarFrame.getOperatingDays() != null) {
            for (OperatingDay operatingDay : serviceCalendarFrame.getOperatingDays().getOperatingDay()) {
                NetexObjectUtil.addOperatingDayRef(netexReferential, operatingDay.getId(), operatingDay);
            }
        }

        if (serviceCalendarFrame.getServiceCalendar() != null) {
            ServiceCalendar serviceCalendar = serviceCalendarFrame.getServiceCalendar();
            ValidBetween calendarValidBetween = getValidBetween(context, serviceCalendar);

            if (serviceCalendar.getDayTypes() != null) {
                for (JAXBElement<?> dayTypeElement : serviceCalendar.getDayTypes().getDayTypeRefOrDayType_()) {
                    DayType dayType = (DayType) dayTypeElement.getValue();
                    String generatedDayTypeId = NetexImportUtil.composeObjectIdFromNetexId(context, "Timetable", dayType.getId());
                    dayType.setId(generatedDayTypeId);
                    NetexObjectUtil.addDayTypeRef(netexReferential, dayType.getId(), dayType);
                    addValidBetween(context, dayType.getId(), calendarValidBetween);
                }
            }
            if (serviceCalendar.getDayTypeAssignments() != null) {
                for (DayTypeAssignment dayTypeAssignment : serviceCalendar.getDayTypeAssignments().getDayTypeAssignment()) {
                    String generatedDayTypeId = NetexImportUtil.composeObjectIdFromNetexId(context, "Timetable", dayTypeAssignment.getDayTypeRef().getValue().getRef());
                    dayTypeAssignment.getDayTypeRef().getValue().setRef(generatedDayTypeId);
                    NetexObjectUtil.addDayTypeAssignmentRef(netexReferential, generatedDayTypeId, dayTypeAssignment);
                }
            }
            if (serviceCalendar.getOperatingPeriods() != null) {
                for (Object genericOperatingPeriod : serviceCalendar.getOperatingPeriods().getOperatingPeriodRefOrOperatingPeriodOrUicOperatingPeriod()) {
                    OperatingPeriod operatingPeriod = (OperatingPeriod) genericOperatingPeriod;
                    NetexObjectUtil.addOperatingPeriodRef(netexReferential, operatingPeriod.getId(), operatingPeriod);
                }
            }
            if (serviceCalendar.getOperatingDays() != null) {
                for (Object genericOperatingDay : serviceCalendarFrame.getServiceCalendar().getOperatingDays().getOperatingDayRefOrOperatingDay()) {
                    OperatingDay operatingDay = (OperatingDay) genericOperatingDay;
                    NetexObjectUtil.addOperatingDayRef(netexReferential, operatingDay.getId(), operatingDay);
                }
            }
        }

        convertCalendarToTimetable(context);
        findSignificantDaysForTimetables(context);
    }

    private void findSignificantDaysForTimetables(Context context) {
        Referential referential = (Referential) context.get(REFERENTIAL);

        for (Timetable t : referential.getSharedTimetables().values()) {
            if (t.getPeriods().size() == 0 && t.getDayTypes().size() == 0 && t.getPeculiarDates().size() > 0 && t.getExcludedDates().size() == 0) {
                // Only handle simple included days for now

                Set<LocalDate> includedDays = new HashSet<>(t.getPeculiarDates());
                CalendarPattern pattern = new CalendarPatternAnalyzer().computeCalendarPattern(includedDays);

                if (pattern != null && !pattern.significantDays.isEmpty()) {

                    // Remove and re-add
                    t.getCalendarDays().clear();

                    // Add the period detected
                    java.time.LocalDate from = pattern.from;
                    java.time.LocalDate to = pattern.to;
                    t.addPeriod(new Period(from, to));

                    // Convert from java.time.DayOfWeek to chouette DayTypeEnum
                    Set<DayTypeEnum> significantDayTypes = new HashSet<>();
                    for (DayOfWeek d : pattern.significantDays) {
                        significantDayTypes.add(convertFromDayOfWeek(d));
                    }

                    // Add day types
                    for (DayTypeEnum dayType : significantDayTypes) {
                        t.addDayType(dayType);
                    }

                    // Add extra inclusions and exclusions
                    for (LocalDate d : pattern.additionalDates) {
                        t.addCalendarDay(new CalendarDay(d, true));
                    }
                    for (LocalDate d : pattern.excludedDates) {
                        t.addCalendarDay(new CalendarDay(d, false));
                    }
                }
            }

        }

    }


    private DayTypeEnum convertFromDayOfWeek(DayOfWeek dayType) {
        switch (dayType) {
            case MONDAY:
                return DayTypeEnum.Monday;
            case TUESDAY:
                return DayTypeEnum.Tuesday;
            case WEDNESDAY:
                return DayTypeEnum.Wednesday;
            case THURSDAY:
                return DayTypeEnum.Thursday;
            case FRIDAY:
                return DayTypeEnum.Friday;
            case SATURDAY:
                return DayTypeEnum.Saturday;
            case SUNDAY:
                return DayTypeEnum.Sunday;
            default:
                return null;
        }

    }

    private void convertCalendarToTimetable(Context context) throws Exception {
        NetexReferential netexReferential = (NetexReferential) context.get(NETEX_REFERENTIAL);
        ValidBetween validBetween = getValidBetweenForFrame(context);
        Referential referential = (Referential) context.get(REFERENTIAL);

        for (DayType dayType : netexReferential.getDayTypes().values()) {

            ValidBetween validBetweenTimetable = getValidBetween(context, dayType);

            Timetable timetable = ObjectFactory.getTimetable(referential, dayType.getId());
            if (validBetweenTimetable.getFromDate() != null) {
                timetable.setStartOfPeriod(TimeUtil.toLocalDateIgnoreTime(validBetweenTimetable.getFromDate()));
            }

            if (validBetweenTimetable.getToDate() != null) {
                timetable.setEndOfPeriod(TimeUtil.toLocalDateIgnoreTime(validBetweenTimetable.getToDate()));
            }
            if (dayType.getProperties() != null) {
                for (PropertyOfDay propertyOfDay : dayType.getProperties().getPropertyOfDay()) {
                    List<DayOfWeekEnumeration> daysOfWeeks = propertyOfDay.getDaysOfWeek();

                    for (DayOfWeekEnumeration dayOfWeek : daysOfWeeks) {
                        List<DayTypeEnum> dayTypeEnums = NetexParserUtils.convertDayOfWeek(dayOfWeek);

                        for (DayTypeEnum dayTypeEnum : dayTypeEnums) {
                            timetable.addDayType(dayTypeEnum);
                        }
                    }
                }
            }
        }
        for (DayTypeAssignment dayTypeAssignment : netexReferential.getDayTypeAssignments()) {

            String dayTypeIdRef = dayTypeAssignment.getDayTypeRef().getValue().getRef();
            Timetable timetable = ObjectFactory.getTimetable(referential, dayTypeIdRef);

            if (dayTypeAssignment.getDate() != null) {
                LocalDateTime date = dayTypeAssignment.getDate();

                if (isWithinValidRange(date, validBetween)) {
                    boolean included = dayTypeAssignment.isIsAvailable() != null ? dayTypeAssignment.isIsAvailable() : Boolean.TRUE;
                    timetable.addCalendarDay(new CalendarDay(date.toLocalDate(), included));
                }
            } else if (dayTypeAssignment.getOperatingDayRef() != null) {
                String operatingDayIdRef = dayTypeAssignment.getOperatingDayRef().getRef();
                OperatingDay operatingDay = NetexObjectUtil.getOperatingDay(netexReferential, operatingDayIdRef);

                if (operatingDay.getCalendarDate() != null && isWithinValidRange(operatingDay.getCalendarDate(), validBetween)) {
                    boolean included = dayTypeAssignment.isIsAvailable() != null ? dayTypeAssignment.isIsAvailable() : Boolean.TRUE;
                    timetable.addCalendarDay(new CalendarDay(operatingDay.getCalendarDate().toLocalDate(), included));
                }

            } else if (dayTypeAssignment.getOperatingPeriodRef() != null) {
                String operatingPeriodIdRef = dayTypeAssignment.getOperatingPeriodRef().getValue().getRef();
                Optional<OperatingPeriod> operatingPeriodOpt = NetexObjectUtil.getOperatingPeriod(netexReferential, operatingPeriodIdRef);

                OperatingDayRefStructure fromDay = null;
                LocalDateTime fromDate = null;
                OperatingDayRefStructure toDay = null;
                LocalDateTime toDate = null;

                if (operatingPeriodOpt.isPresent()) {
                    OperatingPeriod operatingPeriod = operatingPeriodOpt.get();
                    fromDay = operatingPeriod.getFromOperatingDayRef();
                    fromDate = operatingPeriod.getFromDate();
                    toDay = operatingPeriod.getToOperatingDayRef();
                    toDate = operatingPeriod.getToDate();

                } else {
                    Optional<UicOperatingPeriod> uicOpPeriocOpt = NetexObjectUtil.getUicOperatingPeriod(netexReferential, operatingPeriodIdRef);
                    if (uicOpPeriocOpt.isPresent()) {
                        UicOperatingPeriod uicOpPeriod = uicOpPeriocOpt.get();
                        fromDay = uicOpPeriod.getFromOperatingDayRef();
                        fromDate = uicOpPeriod.getFromDate();
                        toDay = uicOpPeriod.getToOperatingDayRef();
                        toDate = uicOpPeriod.getToDate();

                        if (!StringUtils.isEmpty(uicOpPeriod.getValidDayBits())) {
                            addCalendarDates(timetable, uicOpPeriod);
                            //calendar dates have been added to time table using validBits. No need to add a period. Must go to next timetable
                            continue;
                        }
                    }
                }

                if ((fromDay == null && fromDate == null) || (toDay == null && toDate == null)) {
                    log.warn("Unable to resolve start/end of operating period " + operatingPeriodIdRef + " referenced by DayTypeAssignment " + dayTypeAssignment.getId() + ". Ignored");
                    continue;
                }

                java.time.LocalDate startDate;
                java.time.LocalDate endDate;

                if (fromDay != null) {
                    OperatingDay operatingDay = NetexObjectUtil.getOperatingDay(netexReferential, fromDay.getRef());
                    startDate = TimeUtil.toLocalDateIgnoreTime(operatingDay.getCalendarDate());
                } else {
                    startDate = TimeUtil.toLocalDateIgnoreTime(fromDate);
                }
                if (toDay != null) {
                    OperatingDay operatingDay = NetexObjectUtil.getOperatingDay(netexReferential, toDay.getRef());
                    endDate = TimeUtil.toLocalDateIgnoreTime(operatingDay.getCalendarDate());
                } else {
                    endDate = TimeUtil.toLocalDateIgnoreTime(toDate);
                }

                // Cut of operating period to validity condition
                java.time.LocalDate validFrom = null;
                if (validBetween.getFromDate() != null) {
                    validFrom = TimeUtil.toLocalDateIgnoreTime(validBetween.getFromDate());

                }
                java.time.LocalDate validTo = null;
                if (validBetween.getToDate() != null) {
                    validTo = TimeUtil.toLocalDateIgnoreTime(validBetween.getToDate());
                }

                if ((validFrom != null && endDate.isBefore(validFrom)) || (validTo != null && startDate.isAfter(validTo))) {
                    // Outside of validFrom/to envelope
                } else {
                    // At least partially inside envelope
                    if (validFrom != null && startDate.isBefore(validFrom)) {
                        startDate = validFrom;
                    }
                    if (validTo != null && endDate.isAfter(validTo)) {
                        endDate = validTo;
                    }


                    timetable.addPeriod(new Period(startDate, endDate));
                }

            }
        }

        for (Timetable t : referential.getTimetables().values()) {
            if (t.getStartOfPeriod() == null || t.getEndOfPeriod() == null) {
                List<java.time.LocalDate> effectiveDates = t.getEffectiveDates();
                if (effectiveDates.size() > 0) {
                    Collections.sort(effectiveDates);
                    if (t.getStartOfPeriod() == null) {
                        t.setStartOfPeriod(effectiveDates.get(0));
                    }
                    if (t.getEndOfPeriod() == null) {
                        t.setEndOfPeriod(effectiveDates.get(effectiveDates.size() - 1));
                    }
                } else {
                    if (t.getStartOfPeriod() != null && t.getEndOfPeriod() == null) {
                        t.setEndOfPeriod(t.getStartOfPeriod());
                    } else if (t.getEndOfPeriod() != null && t.getStartOfPeriod() == null) {
                        t.setStartOfPeriod(t.getEndOfPeriod());
                    } else {
                        // Both empty
                        t.setStartOfPeriod(java.time.LocalDate.now());
                        t.setEndOfPeriod(java.time.LocalDate.now());
                    }
                }
            }
        }

    }

    private void addCalendarDates(Timetable timetable, UicOperatingPeriod uicOpPeriod) {
        if (uicOpPeriod.getFromDate() == null) {
            return;
        }

        LocalDateTime currDateTime = uicOpPeriod.getFromDate();
        LocalDate currDate = currDateTime.toLocalDate();

        for (int dayIndex = 0; dayIndex < uicOpPeriod.getValidDayBits().length(); dayIndex++) {
            char currBit = uicOpPeriod.getValidDayBits().charAt(dayIndex);

            // Only active days are kept: a '0' bit means "not covered by this period", not an exclusion
            // (storing it as an excluded date would cancel other assignments of the same DayType and bloat the timetable)
            if (currBit == '1') {
                CalendarDay calendarDay = new CalendarDay();
                calendarDay.setDate(currDate);
                calendarDay.setIncluded(true);
                timetable.getCalendarDays().add(calendarDay);
            }
            currDate = currDate.plusDays(1);
        }

    }

    private boolean isWithinValidRange(LocalDateTime dateOfOperation, ValidBetween validBetween) {
        if (validBetween == null) {
            // Always valid
            return true;
        } else if (validBetween.getFromDate() != null && validBetween.getToDate() != null) {
            // Limited by both from and to date
            return !dateOfOperation.isBefore(validBetween.getFromDate()) && !dateOfOperation.isAfter(validBetween.getToDate());
        } else if (validBetween.getFromDate() != null) {
            // Must be after valid start date
            return !dateOfOperation.isBefore(validBetween.getFromDate());
        } else if (validBetween.getToDate() != null) {
            // Must be before valid start date
            return dateOfOperation.isBefore(validBetween.getToDate());
        } else {
            // Both from and to empty
            return true;
        }


    }

    private ValidBetween getValidBetweenForFrame(Context context) {

        Context publicationDeliveryContext = getLocalContext(context, PublicationDeliveryParser.LOCAL_CONTEXT);
        ValidBetween calendarFrameValidity = (ValidBetween) publicationDeliveryContext.get(PublicationDeliveryParser.SERVICE_CALENDAR_FRAME);
        if (calendarFrameValidity != null) {
            return calendarFrameValidity;
        } else {
            ValidBetween compositeFrameValidity = (ValidBetween) publicationDeliveryContext.get(PublicationDeliveryParser.COMPOSITE_FRAME);
            if (compositeFrameValidity != null) {
                return compositeFrameValidity;
            }
        }


        ValidBetween defaultValidBetween = new ValidBetween();
        defaultValidBetween.setId(UUID.randomUUID().toString());
        defaultValidBetween.setFromDate(LocalDateTime.of(1980, 01, 01, 0, 0));
        defaultValidBetween.setToDate(LocalDateTime.of(2999, 01, 01, 0, 0));
        return defaultValidBetween;
    }

    private ValidBetween getValidBetween(Context context, ServiceCalendar serviceCalendar) throws Exception {
        Context parsingContext = (Context) context.get(PARSING_CONTEXT);
        Context publicationDeliveryContext = (Context) parsingContext.get(PublicationDeliveryParser.LOCAL_CONTEXT);

        if (serviceCalendar.getFromDate() != null && serviceCalendar.getToDate() != null) {
            LocalDateTime fromDateTime = serviceCalendar.getFromDate();
            LocalDateTime toDateTime = serviceCalendar.getToDate();
            return new ValidBetween().withFromDate(fromDateTime).withToDate(toDateTime);
        } else {
            ValidBetween entityValidity = getValidBetween(serviceCalendar);
            if (entityValidity != null) {
                return entityValidity;
            } else {
                ValidBetween calendarFrameValidity = (ValidBetween) publicationDeliveryContext.get(PublicationDeliveryParser.SERVICE_CALENDAR_FRAME);
                if (calendarFrameValidity != null) {
                    return calendarFrameValidity;
                } else {
                    ValidBetween compositeFrameValidity = (ValidBetween) publicationDeliveryContext.get(PublicationDeliveryParser.COMPOSITE_FRAME);
                    if (compositeFrameValidity != null) {
                        return compositeFrameValidity;
                    }
                }
            }
        }

        return null;
    }

    private ValidBetween getValidBetween(Context context, DayType dayType) {
        ValidBetween validBetween = null;
        Context objectContext = getObjectContext(context, LOCAL_CONTEXT, dayType.getId());
        if (objectContext != null) {
            validBetween = (ValidBetween) objectContext.get(VALID_BETWEEN);
        }

        if (validBetween == null) {
            log.info("About to invoke getValidBetweenForFrame");
            validBetween = getValidBetweenForFrame(objectContext); // TODO could this be correct? Or should it be context as input param?
        }

        return validBetween;
    }


    private void addValidBetween(Context context, String objectId, ValidBetween validBetween) {
        Context objectContext = getObjectContext(context, LOCAL_CONTEXT, objectId);
        objectContext.put(VALID_BETWEEN, validBetween);
    }

    static {
        ParserFactory.register(ServiceCalendarFrameParser.class.getName(), new ParserFactory() {
            private ServiceCalendarFrameParser instance = new ServiceCalendarFrameParser();

            @Override
            protected Parser create() {
                return instance;
            }
        });
    }

}
