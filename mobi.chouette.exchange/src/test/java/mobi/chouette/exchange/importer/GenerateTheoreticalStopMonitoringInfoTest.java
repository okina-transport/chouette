package mobi.chouette.exchange.importer;

import mobi.chouette.dao.VehicleJourneyDAO;
import mobi.chouette.exchange.importer.utils.FileUtils;
import mobi.chouette.model.TheoreticalStopMonitoringInfo;
import mobi.chouette.persistence.hibernate.ContextHolder;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static mobi.chouette.exchange.importer.utils.CsvGenerationConstants.ZONE_ID;

public class GenerateTheoreticalStopMonitoringInfoTest {

    private static final String CODE = "testds";

    private VehicleJourneyDAO vjDAO;
    private Path outputDir;
    private Path live;
    private Path tmp;
    private GenerateTheoreticalStopMonitoringInfo tested;

    @BeforeMethod
    public void beforeMethod() throws IOException {
        vjDAO = Mockito.mock(VehicleJourneyDAO.class);
        Mockito.when(vjDAO.getAllTheoreticalStopMonitoringInfoByDate(Mockito.any())).thenReturn(Collections.emptyList());
        outputDir = Files.createTempDirectory("thSmTest");
        live = outputDir.resolve(CODE + "_th_sm.csv");
        tmp = outputDir.resolve(CODE + "_th_sm.csv.tmp");
        tested = new GenerateTheoreticalStopMonitoringInfo(vjDAO, new FileUtils(), outputDir);
        ContextHolder.setContext("caller");
    }

    @AfterMethod
    public void afterMethod() throws IOException {
        Files.deleteIfExists(live);
        Files.deleteIfExists(tmp);
        Files.deleteIfExists(outputDir);
        ContextHolder.clear();
    }

    @Test
    public void generate_writesLiveFileAndReturnsRowCount() throws Exception {
        LocalDate today = LocalDate.now(ZONE_ID);
        Mockito.when(vjDAO.getAllTheoreticalStopMonitoringInfoByDate(today)).thenReturn(Arrays.asList(row(today, "S1"), row(today, "S2")));

        long rowCount = tested.generate(CODE);

        Assert.assertEquals(rowCount, 2);
        List<String> lines = Files.readAllLines(live);
        Assert.assertEquals(lines.size(), 3);
        Assert.assertEquals(lines.get(0), String.join(",", GenerateTheoreticalStopMonitoringInfo.CSV_HEADERS_TH_SM_INFO));
        Assert.assertTrue(lines.get(1).startsWith(today.toString().replace("-", "") + ",S1,"));
        Assert.assertFalse(Files.exists(tmp));
        Assert.assertEquals(ContextHolder.getContext(), "caller");
    }

    @Test
    public void generate_errorMidWrite_keepsPreviousFileAndDeletesTmp() throws Exception {
        byte[] previous = "previous content\n".getBytes(StandardCharsets.UTF_8);
        Files.write(live, previous);
        LocalDate today = LocalDate.now(ZONE_ID);
        TheoreticalStopMonitoringInfo broken = row(today, "S2");
        broken.setAimedDepartureTime(null);
        Mockito.when(vjDAO.getAllTheoreticalStopMonitoringInfoByDate(today)).thenReturn(Arrays.asList(row(today, "S1"), broken));

        Assert.expectThrows(NullPointerException.class, () -> tested.generate(CODE));

        Assert.assertEquals(Files.readAllBytes(live), previous);
        Assert.assertFalse(Files.exists(tmp));
        Assert.assertEquals(ContextHolder.getContext(), "caller");
    }

    @Test
    public void generate_noRows_keepsPreviousFileAndFails() throws Exception {
        byte[] previous = "previous content\n".getBytes(StandardCharsets.UTF_8);
        Files.write(live, previous);

        Assert.expectThrows(GenerateTheoreticalStopMonitoringInfo.NoRowsException.class, () -> tested.generate(CODE));

        Assert.assertEquals(Files.readAllBytes(live), previous);
        Assert.assertFalse(Files.exists(tmp));
        Assert.assertEquals(ContextHolder.getContext(), "caller");
    }

    @Test
    public void generate_queryError_noPreviousFile_leavesNoFile() {
        Mockito.when(vjDAO.getAllTheoreticalStopMonitoringInfoByDate(Mockito.any())).thenThrow(new IllegalStateException("db down"));

        Assert.expectThrows(IllegalStateException.class, () -> tested.generate(CODE));

        Assert.assertFalse(Files.exists(live));
        Assert.assertFalse(Files.exists(tmp));
        Assert.assertEquals(ContextHolder.getContext(), "caller");
    }

    private static TheoreticalStopMonitoringInfo row(LocalDate date, String stop) {
        return new TheoreticalStopMonitoringInfo(date, stop, "Stop " + stop, "VJ1", "L1", "Line 1", "Direction",
                LocalTime.of(8, 0), LocalTime.of(8, 1), "O1", "Origin", "D1", "Destination");
    }
}
