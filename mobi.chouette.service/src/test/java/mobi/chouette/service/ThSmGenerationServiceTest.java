package mobi.chouette.service;

import mobi.chouette.dao.ProviderDAO;
import mobi.chouette.dao.iev.ThSmGenerationDAO;
import mobi.chouette.exchange.importer.GenerateTheoreticalStopMonitoringInfo;
import mobi.chouette.model.Provider;
import mobi.chouette.model.iev.ThSmGeneration;
import mobi.chouette.model.iev.ThSmGeneration.ORIGIN;
import mobi.chouette.model.iev.ThSmGeneration.STATUS;
import mobi.chouette.service.ThSmGenerationService.ThSmException;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import javax.enterprise.concurrent.ManagedExecutorService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ThSmGenerationServiceTest {

    private ThSmGenerationService service;
    private ThSmGenerationDAO generationDAO;
    private GenerateTheoreticalStopMonitoringInfo generator;
    private ManagedExecutorService executor;
    private final Map<String, String> env = new HashMap<>();
    private Path dir;

    @BeforeMethod
    public void setUp() throws IOException {
        service = new ThSmGenerationService();
        generationDAO = Mockito.mock(ThSmGenerationDAO.class);
        generator = Mockito.mock(GenerateTheoreticalStopMonitoringInfo.class);
        executor = Mockito.mock(ManagedExecutorService.class);
        ProviderDAO providerDAO = Mockito.mock(ProviderDAO.class);
        Mockito.when(providerDAO.getAllProviders()).thenReturn(Arrays.asList(provider("tec"), provider("other"), provider("mobiiti_tec"), provider("technique")));
        service.generationDAO = generationDAO;
        service.providerDAO = providerDAO;
        service.generator = generator;
        service.executor = executor;
        env.clear();
        env.put("GENERATE_TH_SM_DATA", "true");
        env.put("GENERATE_TH_SM_DATASETS", "TEC");
        service.env = env::get;
        dir = Files.createTempDirectory("thSmService");
        service.directory = dir;

        ThSmGeneration running = new ThSmGeneration();
        running.setId(42L);
        Mockito.when(generationDAO.createRunning(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(running);
    }

    @AfterMethod
    public void tearDown() throws IOException {
        try (var files = Files.list(dir)) {
            for (Path f : files.toList()) {
                Files.delete(f);
            }
        }
        Files.delete(dir);
    }

    @Test
    public void startup_marksRunningGenerationsFailed() {
        service.failInterruptedGenerations();

        Mockito.verify(generationDAO).failAllRunning("interrupted by restart");
    }

    @Test
    public void startup_cleanupFailure_doesNotThrow() {
        Mockito.when(generationDAO.failAllRunning(Mockito.anyString())).thenThrow(new IllegalStateException("iev down"));

        service.failInterruptedGenerations();
    }

    @Test
    public void start_dataFlagNotTrue_503ForEveryOrigin_beforeOtherChecks() {
        env.put("GENERATE_TH_SM_DATA", "false");
        for (ORIGIN origin : ORIGIN.values()) {
            assertRejected("unknown", origin, 503);
        }
        env.remove("GENERATE_TH_SM_DATA");
        assertRejected("tec", ORIGIN.ISHTAR, 503);
    }

    @Test
    public void start_unknownOrExcludedProvider_404ForEveryOrigin() {
        for (ORIGIN origin : ORIGIN.values()) {
            assertRejected("unknown", origin, 404);
            assertRejected("mobiiti_tec", origin, 404);
            assertRejected("technique", origin, 404);
        }
    }

    @Test
    public void start_outsideAllowList_404ForCronAndTransfer_acceptedForIshtar() throws Exception {
        assertRejected("other", ORIGIN.CRON, 404);
        assertRejected("other", ORIGIN.TRANSFER, 404);
        Assert.assertEquals(service.start("other", ORIGIN.ISHTAR, "c1", "user").getId(), Long.valueOf(42));
        Mockito.verify(generationDAO).createRunning("other", ORIGIN.ISHTAR, "c1", "user");
    }

    @Test
    public void start_alreadyRunning_409() {
        Mockito.when(generationDAO.isRunning("tec")).thenReturn(true);
        assertRejected("tec", ORIGIN.CRON, 409);
        Mockito.verify(generationDAO, Mockito.never()).createRunning(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void start_runsAsyncAndMarksOk() throws Exception {
        Mockito.when(generator.generate("tec")).thenReturn(159944L);

        service.start("tec", ORIGIN.TRANSFER, "c1", null);

        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        Mockito.verify(executor).submit(task.capture());
        Mockito.verify(generator, Mockito.never()).generate(Mockito.anyString());
        task.getValue().run();
        Mockito.verify(generationDAO).finish(Mockito.eq(42L), Mockito.eq(STATUS.OK), Mockito.eq(159944L), Mockito.anyLong(), Mockito.isNull());
    }

    @Test
    public void run_generatorError_marksFailedWithError() throws Exception {
        Mockito.when(generator.generate("tec")).thenThrow(new IOException("disk full"));

        service.run(42L, "tec");

        Mockito.verify(generationDAO).finish(Mockito.eq(42L), Mockito.eq(STATUS.FAILED), Mockito.isNull(), Mockito.anyLong(),
                Mockito.eq("Unable to write the TH SM file (generation 42), see Chouette logs"));
    }

    @Test
    public void run_errors_exposeNoInternalDetail() throws Exception {
        Mockito.when(generator.generate("tec"))
                .thenThrow(new GenerateTheoreticalStopMonitoringInfo.NoRowsException("No theoretical stop monitoring rows for the 3-day window, previous file kept"))
                .thenThrow(new IllegalStateException("ERROR: relation \"vehicle_journeys\" does not exist"));

        service.run(42L, "tec");
        service.run(43L, "tec");

        Mockito.verify(generationDAO).finish(Mockito.eq(42L), Mockito.eq(STATUS.FAILED), Mockito.isNull(), Mockito.anyLong(),
                Mockito.eq("No theoretical stop monitoring rows for the 3-day window, previous file kept"));
        Mockito.verify(generationDAO).finish(Mockito.eq(43L), Mockito.eq(STATUS.FAILED), Mockito.isNull(), Mockito.anyLong(),
                Mockito.eq("TH SM generation 43 failed, see Chouette logs"));
    }

    @Test
    public void datasets_listsEligibleProvidersWithAllowListFlag() throws Exception {
        Files.write(dir.resolve("tec_th_sm.csv"), "h\n".getBytes());

        List<ThSmGenerationService.DatasetInfo> all = service.datasets(false);
        Assert.assertEquals(all.size(), 2);
        Assert.assertEquals(all.get(0).dataset(), "tec");
        Assert.assertTrue(all.get(0).inAllowList());
        Assert.assertNotNull(all.get(0).fileLastModified());
        Assert.assertEquals(all.get(1).dataset(), "other");
        Assert.assertFalse(all.get(1).inAllowList());
        Assert.assertNull(all.get(1).fileLastModified());

        List<ThSmGenerationService.DatasetInfo> allowed = service.datasets(true);
        Assert.assertEquals(allowed.size(), 1);
        Assert.assertEquals(allowed.get(0).dataset(), "tec");
    }

    @Test
    public void rows_filtersAndPaginates() throws Exception {
        writeCsv();

        ThSmGenerationService.Rows all = service.rows("tec", null, null, null, 0, 2);
        Assert.assertEquals(all.total(), 4);
        Assert.assertEquals(all.rows().size(), 2);
        Assert.assertEquals(all.rows().get(0).get("monitoringRef"), "S1");

        ThSmGenerationService.Rows page1 = service.rows("tec", null, null, null, 1, 3);
        Assert.assertEquals(page1.total(), 4);
        Assert.assertEquals(page1.rows().size(), 1);
        Assert.assertEquals(page1.rows().get(0).get("dateyyyyMMdd"), "20261215");

        Assert.assertEquals(service.rows("tec", "2026-12-15", null, null, 0, 10).total(), 1);
        Assert.assertEquals(service.rows("tec", "20261214", null, null, 0, 10).total(), 3);
        Assert.assertEquals(service.rows("tec", null, "l2", null, 0, 10).total(), 1);
        Assert.assertEquals(service.rows("tec", null, "Bus 1", null, 0, 10).total(), 3);
        Assert.assertEquals(service.rows("tec", null, null, "gare", 0, 10).total(), 3);
        Assert.assertEquals(service.rows("tec", "20261214", "L1", "S2", 0, 10).total(), 1);
    }

    @Test
    public void summary_countsDatesLinesStops() throws Exception {
        writeCsv();
        ThSmGeneration last = new ThSmGeneration();
        Mockito.when(generationDAO.findLastByDataset("tec")).thenReturn(last);

        ThSmGenerationService.Summary summary = service.summary("tec");

        Assert.assertEquals(summary.rowCount(), 4);
        Assert.assertEquals(summary.minDate(), LocalDate.of(2026, 12, 14));
        Assert.assertEquals(summary.maxDate(), LocalDate.of(2026, 12, 15));
        Assert.assertEquals(summary.lineCount(), 2);
        Assert.assertEquals(summary.stopCount(), 3);
        Assert.assertNotNull(summary.fileLastModified());
        Assert.assertSame(summary.lastGeneration(), last);
    }

    @Test
    public void missingFileOrInvalidDataset_404() {
        Assert.assertEquals(Assert.expectThrows(ThSmException.class, () -> service.rows("tec", null, null, null, 0, 10)).getStatus(), 404);
        Assert.assertEquals(Assert.expectThrows(ThSmException.class, () -> service.summary("tec")).getStatus(), 404);
        Assert.assertEquals(Assert.expectThrows(ThSmException.class, () -> service.liveFile("tec")).getStatus(), 404);
        Assert.assertEquals(Assert.expectThrows(ThSmException.class, () -> service.liveFile("../etc")).getStatus(), 404);
    }

    private void writeCsv() throws IOException {
        String csv = String.join("\n",
                "dateyyyyMMdd,monitoringRef,stopPointName,monitoredVehicleJourneyRef,lineRef,publishedLineName,directionName,aimedDepartureTime,aimedArrivalTime,originRef,originName,destinationRef,destinationName",
                "20261214,S1,Gare Centrale,VJ1,L1,Bus 1,Nord,080000,080000,O,Orig,D,Dest",
                "20261214,S2,Place,VJ1,L1,Bus 1,Nord,081000,081000,O,Orig,D,Dest",
                "20261214,S3,Gare Sud,VJ2,L2,Bus 2,Sud,090000,090000,O,Orig,D,Dest",
                "20261215,S1,Gare Centrale,VJ3,L1,Bus 1,Nord,080000,080000,O,Orig,D,Dest") + "\n";
        Files.write(dir.resolve("tec_th_sm.csv"), csv.getBytes());
    }

    private void assertRejected(String dataset, ORIGIN origin, int status) {
        ThSmException e = Assert.expectThrows(ThSmException.class, () -> service.start(dataset, origin, "c", "u"));
        Assert.assertEquals(e.getStatus(), status, dataset + "/" + origin);
    }

    private static Provider provider(String code) {
        Provider provider = new Provider();
        provider.setCode(code);
        return provider;
    }
}
