package mobi.chouette.exchange.netexprofile.exporter;

import mobi.chouette.common.Context;
import mobi.chouette.exchange.netexprofile.exporter.producer.CalendarFranceProducer;
import mobi.chouette.model.CalendarDay;
import mobi.chouette.model.Period;
import mobi.chouette.model.Timetable;
import mobi.chouette.model.type.DayTypeEnum;
import org.rutebanken.netex.model.DayTypeAssignment;
import org.rutebanken.netex.model.UicOperatingPeriod;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static mobi.chouette.common.Constant.CONFIGURATION;

public class CalendarFranceProducerTest {

    private final CalendarFranceProducer producer = new CalendarFranceProducer();

    @Test
    public void timetableWithDatesIsExportedAsSingleUicOperatingPeriod() {
        // Monday 2026-11-30 to Friday 2026-12-11, Monday to Friday
        Timetable timetable = new Timetable();
        timetable.setObjectId("TEST:Timetable:t1");
        for (LocalDate date = LocalDate.of(2026, 11, 30); !date.isAfter(LocalDate.of(2026, 12, 11)); date = date.plusDays(1)) {
            if (date.getDayOfWeek().getValue() <= 5) {
                timetable.addCalendarDay(new CalendarDay(date, true));
            }
        }

        ExportableNetexData result = produce(timetable);

        Assert.assertEquals(result.getSharedDayTypeAssignments().size(), 1, "one assignment instead of one per date");
        DayTypeAssignment assignment = result.getSharedDayTypeAssignments().iterator().next();
        Assert.assertNull(assignment.getDate());
        Assert.assertEquals(assignment.getOperatingPeriodRef().getValue().getRef(), "TEST:UicOperatingPeriod:t1:LOC");
        Assert.assertEquals(assignment.getDayTypeRef().getValue().getRef(), "TEST:DayType:t1:LOC");

        Assert.assertTrue(result.getSharedOperatingPeriods().isEmpty());
        UicOperatingPeriod uic = result.getSharedUicOperatingPeriods().get("TEST:UicOperatingPeriod:t1:LOC");
        Assert.assertNotNull(uic);
        Assert.assertEquals(uic.getFromDate(), LocalDateTime.of(2026, 11, 30, 0, 0));
        Assert.assertEquals(uic.getToDate(), LocalDateTime.of(2026, 12, 11, 23, 59, 59));
        Assert.assertEquals(uic.getValidDayBits(), "111110011111");
    }

    @Test
    public void timetableWithPeriodDayTypesAndExceptionsIsFlattenedIntoValidDayBits() {
        Timetable timetable = new Timetable();
        timetable.setObjectId("TEST:Timetable:t2");
        timetable.addDayType(DayTypeEnum.Monday);
        timetable.addDayType(DayTypeEnum.Wednesday);
        Period period = new Period();
        // Sunday 2026-11-29 to Sunday 2026-12-13
        period.setStartDate(LocalDate.of(2026, 11, 29));
        period.setEndDate(LocalDate.of(2026, 12, 13));
        timetable.addPeriod(period);
        // Wednesday 2026-12-02 excluded, Saturday 2026-12-19 (outside period) added
        timetable.addCalendarDay(new CalendarDay(LocalDate.of(2026, 12, 2), false));
        timetable.addCalendarDay(new CalendarDay(LocalDate.of(2026, 12, 19), true));

        ExportableNetexData result = produce(timetable);

        Assert.assertEquals(result.getSharedDayTypeAssignments().size(), 1);
        UicOperatingPeriod uic = result.getSharedUicOperatingPeriods().get("TEST:UicOperatingPeriod:t2:LOC");
        Assert.assertNotNull(uic);
        // starts on first active day (Monday 2026-11-30), ends on last active day (2026-12-19)
        Assert.assertEquals(uic.getFromDate(), LocalDateTime.of(2026, 11, 30, 0, 0));
        Assert.assertEquals(uic.getToDate(), LocalDateTime.of(2026, 12, 19, 23, 59, 59));
        // Mo 30/11, We 02/12 excluded, Mo 07/12, We 09/12, period ends 13/12, Sa 19/12 added
        Assert.assertEquals(uic.getValidDayBits(), "10000001010000000001");
    }

    @Test
    public void timetableWithOnlyPeriodsKeepsOperatingPeriods() {
        Timetable timetable = new Timetable();
        timetable.setObjectId("TEST:Timetable:t3");
        timetable.addDayType(DayTypeEnum.Monday);
        Period period = new Period();
        period.setStartDate(LocalDate.of(2026, 1, 1));
        period.setEndDate(LocalDate.of(2026, 12, 31));
        timetable.addPeriod(period);

        ExportableNetexData result = produce(timetable);

        Assert.assertTrue(result.getSharedUicOperatingPeriods().isEmpty());
        Assert.assertEquals(result.getSharedOperatingPeriods().size(), 1);
        Assert.assertEquals(result.getSharedDayTypeAssignments().size(), 1);
    }

    @Test
    public void timetableWithoutActiveDayHasNoAssignment() {
        Timetable timetable = new Timetable();
        timetable.setObjectId("TEST:Timetable:t4");
        timetable.addCalendarDay(new CalendarDay(LocalDate.of(2026, 12, 2), false));

        ExportableNetexData result = produce(timetable);

        Assert.assertEquals(result.getSharedDayTypes().size(), 1);
        Assert.assertTrue(result.getSharedDayTypeAssignments().isEmpty());
        Assert.assertTrue(result.getSharedUicOperatingPeriods().isEmpty());
    }

    private ExportableNetexData produce(Timetable timetable) {
        Context context = new Context();
        context.put(CONFIGURATION, new NetexprofileExportParameters());
        ExportableData exportableData = new ExportableData();
        exportableData.getTimetables().add(timetable);
        ExportableNetexData exportableNetexData = new ExportableNetexData();
        producer.produce(context, exportableData, exportableNetexData);
        return exportableNetexData;
    }
}
