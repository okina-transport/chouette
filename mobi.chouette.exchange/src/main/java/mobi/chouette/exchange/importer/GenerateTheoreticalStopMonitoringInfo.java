package mobi.chouette.exchange.importer;

import lombok.extern.slf4j.Slf4j;
import mobi.chouette.common.Constant;
import mobi.chouette.dao.VehicleJourneyDAO;
import mobi.chouette.exchange.importer.utils.FileUtils;
import mobi.chouette.model.TheoreticalStopMonitoringInfo;
import mobi.chouette.persistence.hibernate.ContextHolder;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;

import javax.ejb.EJB;
import javax.ejb.Stateless;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static mobi.chouette.exchange.importer.utils.CsvGenerationConstants.*;

/**
 * Writes the theoretical stop monitoring CSV of one dataset: rows go to a temp file in the same folder,
 * which then replaces the live file with one atomic move. On error the temp file is deleted and the live file is kept.
 */
@Slf4j
@Stateless
public class GenerateTheoreticalStopMonitoringInfo {

    public static final String TMP_SUFFIX = ".tmp";
    public static final String[] CSV_HEADERS_TH_SM_INFO = {
            "dateyyyyMMdd",
            "monitoringRef",
            "stopPointName",
            "monitoredVehicleJourneyRef",
            "lineRef",
            "publishedLineName",
            "directionName",
            "aimedDepartureTime",
            "aimedArrivalTime",
            "originRef",
            "originName",
            "destinationRef",
            "destinationName"
    };

    public static class NoRowsException extends IOException {
        public NoRowsException(String message) {
            super(message);
        }
    }

    private final DateTimeFormatter dateFormatYYYYMMDD = DateTimeFormatter.ofPattern("yyyyMMdd");
    @EJB
    private VehicleJourneyDAO vjDAO;
    @EJB
    private FileUtils fileUtils;

    private Path outputDir = TH_SM_CSV_DIRECTORY;

    public GenerateTheoreticalStopMonitoringInfo() {
    }

    public GenerateTheoreticalStopMonitoringInfo(VehicleJourneyDAO vjDAO, FileUtils fileUtils, Path outputDir) {
        this.vjDAO = vjDAO;
        this.fileUtils = fileUtils;
        this.outputDir = outputDir;
    }

    /**
     * @return the number of rows written
     */
    public long generate(String code) throws IOException {
        log.info("Launching TH generation for provider : {}", code);
        fileUtils.buildFolderIfNotExist(outputDir);
        Path live = outputDir.resolve(code + TH_SM_CSV_FILE);
        Path tmp = outputDir.resolve(code + TH_SM_CSV_FILE + TMP_SUFFIX);
        String currentContext = ContextHolder.getContext();
        try {
            ContextHolder.clear();
            ContextHolder.setContext(Constant.SUPERSPACE_PREFIX + "_" + code);
            long rowCount = 0;
            try (BufferedWriter csvWriter = Files.newBufferedWriter(tmp);
                 CSVPrinter csvPrinter = new CSVPrinter(csvWriter, CSVFormat.Builder.create().setHeader(CSV_HEADERS_TH_SM_INFO).build())) {
                for (TheoreticalStopMonitoringInfo entity : loadThreeDays()) {
                    csvPrinter.printRecord(
                            entity.getDate().format(dateFormatYYYYMMDD),
                            entity.getMonitoringRef(),
                            entity.getStopPointName(),
                            entity.getMonitoredVehicleJourneyRef(),
                            entity.getLineRef(),
                            entity.getPublishedLineName(),
                            entity.getDirectionName(),
                            entity.getAimedDepartureTime().format(DTF_HHMMSS),
                            entity.getAimedArrivalTime().format(DTF_HHMMSS),
                            entity.getOriginRef(),
                            entity.getOriginName(),
                            entity.getDestinationRef(),
                            entity.getDestinationName()
                    );
                    rowCount++;
                }
            }
            if (rowCount == 0) {
                throw new NoRowsException("No theoretical stop monitoring rows for the 3-day window, previous file kept");
            }
            Files.move(tmp, live, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            log.info("TH generation for provider : {} completed, {} rows", code, rowCount);
            return rowCount;
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        } finally {
            ContextHolder.clear();
            ContextHolder.setContext(currentContext);
        }
    }

    private List<TheoreticalStopMonitoringInfo> loadThreeDays() {
        LocalDate today = LocalDate.now(ZONE_ID);

        List<TheoreticalStopMonitoringInfo> yesterdayEntities = vjDAO.getAllTheoreticalStopMonitoringInfoByDate(today.minusDays(1));
        if (CollectionUtils.isNotEmpty(yesterdayEntities)) {
            yesterdayEntities = yesterdayEntities.stream()
                    .filter(e -> e.getDate().equals(today))
                    .collect(Collectors.toList());
        }
        List<TheoreticalStopMonitoringInfo> todayEntities = vjDAO.getAllTheoreticalStopMonitoringInfoByDate(today);
        List<TheoreticalStopMonitoringInfo> tomorrowEntities = vjDAO.getAllTheoreticalStopMonitoringInfoByDate(today.plusDays(1));

        List<TheoreticalStopMonitoringInfo> all = new ArrayList<>();
        if (CollectionUtils.isNotEmpty(yesterdayEntities)) {
            all.addAll(yesterdayEntities);
        }
        if (CollectionUtils.isNotEmpty(todayEntities)) {
            all.addAll(todayEntities);
        }
        if (CollectionUtils.isNotEmpty(tomorrowEntities)) {
            all.addAll(tomorrowEntities);
        }
        return all;
    }
}
