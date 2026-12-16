package mobi.chouette.service;

import lombok.Getter;
import lombok.extern.log4j.Log4j;
import mobi.chouette.dao.ProviderDAO;
import mobi.chouette.dao.iev.ThSmGenerationDAO;
import mobi.chouette.exchange.importer.GenerateTheoreticalStopMonitoringInfo;
import mobi.chouette.model.Provider;
import mobi.chouette.model.iev.ThSmGeneration;
import mobi.chouette.persistence.hibernate.ContextHolder;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.StringUtils;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import javax.ejb.ConcurrencyManagement;
import javax.ejb.ConcurrencyManagementType;
import javax.ejb.EJB;
import javax.ejb.Singleton;
import javax.ejb.Startup;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.enterprise.concurrent.ManagedExecutorService;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static mobi.chouette.exchange.importer.utils.CsvGenerationConstants.TH_SM_CSV_DIRECTORY;
import static mobi.chouette.exchange.importer.utils.CsvGenerationConstants.TH_SM_CSV_FILE;
import static mobi.chouette.exchange.importer.utils.ProviderPredicate.isProviderForCsvGeneration;

/**
 * Tracked generation of the theoretical stop monitoring CSV, one dataset at a time, and reading of the generated file.
 */
@Singleton(name = ThSmGenerationService.BEAN_NAME)
@Startup
@ConcurrencyManagement(ConcurrencyManagementType.BEAN)
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
@Log4j
public class ThSmGenerationService {

	public static final String BEAN_NAME = "ThSmGenerationService";
	static final String GENERATE_TH_SM_DATA = "GENERATE_TH_SM_DATA";
	static final String GENERATE_TH_SM_DATASETS = "GENERATE_TH_SM_DATASETS";
	static final String INTERRUPTED_BY_RESTART = "interrupted by restart";
	private static final Pattern DATASET_PATTERN = Pattern.compile("[A-Za-z0-9_-]+");
	private static final DateTimeFormatter CSV_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
	private static final String COL_DATE = "dateyyyyMMdd";
	private static final String COL_LINE_REF = "lineRef";
	private static final String COL_LINE_NAME = "publishedLineName";
	private static final String COL_STOP_REF = "monitoringRef";
	private static final String COL_STOP_NAME = "stopPointName";

	@EJB
	ThSmGenerationDAO generationDAO;

	@EJB
	ProviderDAO providerDAO;

	@EJB
	GenerateTheoreticalStopMonitoringInfo generator;

	@Resource(lookup = "java:comp/DefaultManagedExecutorService")
	ManagedExecutorService executor;

	Path directory = TH_SM_CSV_DIRECTORY;

	UnaryOperator<String> env = System::getenv;

	public static class ThSmException extends Exception {
		@Getter
		private final int status;

		public ThSmException(int status, String message) {
			super(message);
			this.status = status;
		}
	}

	public record DatasetInfo(String dataset, boolean inAllowList, Instant fileLastModified, ThSmGeneration lastGeneration) {
	}

	public record Rows(long total, int page, int size, List<Map<String, String>> rows) {
	}

	public record Summary(long rowCount, LocalDate minDate, LocalDate maxDate, int lineCount, int stopCount,
						  Instant fileLastModified, ThSmGeneration lastGeneration) {
	}

	@PostConstruct
	void failInterruptedGenerations() {
		try {
			int count = generationDAO.failAllRunning(INTERRUPTED_BY_RESTART);
			if (count > 0) {
				log.warn(count + " TH SM generation(s) still RUNNING at startup marked FAILED");
			}
		} catch (RuntimeException e) {
			log.error("Unable to clean up interrupted TH SM generations", e);
		}
	}

	/**
	 * Checks, records a RUNNING generation and runs it asynchronously.
	 */
	public synchronized ThSmGeneration start(String dataset, ThSmGeneration.ORIGIN origin, String correlationId, String username) throws ThSmException {
		if (!"true".equals(env.apply(GENERATE_TH_SM_DATA))) {
			throw new ThSmException(503, GENERATE_TH_SM_DATA + " is not true");
		}
		if (eligibleProviders().stream().noneMatch(p -> p.getCode().equals(dataset))) {
			throw new ThSmException(404, "Dataset " + dataset + " not found or not eligible");
		}
		if (origin != ThSmGeneration.ORIGIN.ISHTAR && !allowList().contains(dataset)) {
			throw new ThSmException(404, "Dataset " + dataset + " not in " + GENERATE_TH_SM_DATASETS);
		}
		if (generationDAO.isRunning(dataset)) {
			throw new ThSmException(409, "A generation is already running for dataset " + dataset);
		}
		ThSmGeneration generation = generationDAO.createRunning(dataset, origin, correlationId, username);
		Long id = generation.getId();
		try {
			executor.submit(() -> run(id, dataset));
		} catch (RuntimeException e) {
			log.error("TH SM generation " + id + " could not be started for dataset " + dataset, e);
			generationDAO.finish(id, ThSmGeneration.STATUS.FAILED, null, 0, "Unable to start the generation, see Chouette logs");
			throw e;
		}
		log.info("TH SM generation " + id + " started for dataset " + dataset + ", origin " + origin);
		return generation;
	}

	void run(Long id, String dataset) {
		long start = System.currentTimeMillis();
		try {
			long rowCount = generator.generate(dataset);
			generationDAO.finish(id, ThSmGeneration.STATUS.OK, rowCount, System.currentTimeMillis() - start, null);
		} catch (Exception e) {
			log.error("TH SM generation " + id + " failed for dataset " + dataset, e);
			generationDAO.finish(id, ThSmGeneration.STATUS.FAILED, null, System.currentTimeMillis() - start, publicError(id, e));
		}
	}

	/**
	 * Message stored and exposed through the API: no internal detail, the full error is in the Chouette log.
	 */
	static String publicError(Long id, Exception e) {
		if (e instanceof GenerateTheoreticalStopMonitoringInfo.NoRowsException) {
			return e.getMessage();
		}
		if (e instanceof IOException) {
			return "Unable to write the TH SM file (generation " + id + "), see Chouette logs";
		}
		return "TH SM generation " + id + " failed, see Chouette logs";
	}

	public ThSmGeneration find(Long id) {
		return generationDAO.find(id);
	}

	public List<DatasetInfo> datasets(boolean allowListOnly) throws IOException {
		Set<String> allowList = allowList();
		List<DatasetInfo> result = new ArrayList<>();
		for (Provider provider : eligibleProviders()) {
			String code = provider.getCode();
			boolean inAllowList = allowList.contains(code);
			if (allowListOnly && !inAllowList) {
				continue;
			}
			result.add(new DatasetInfo(code, inAllowList, lastModified(code), generationDAO.findLastByDataset(code)));
		}
		return result;
	}

	/**
	 * @param page 0-based
	 */
	public Rows rows(String dataset, String date, String line, String stop, int page, int size) throws ThSmException, IOException {
		Path file = liveFile(dataset);
		String dateFilter = StringUtils.isBlank(date) ? null : date.replace("-", "");
		List<Map<String, String>> pageRows = new ArrayList<>();
		long total = 0;
		long first = (long) page * size;
		try (Reader reader = Files.newBufferedReader(file); CSVParser parser = parse(reader)) {
			for (CSVRecord row : parser) {
				if ((dateFilter == null || dateFilter.equals(row.get(COL_DATE)))
						&& matches(line, row, COL_LINE_REF, COL_LINE_NAME)
						&& matches(stop, row, COL_STOP_REF, COL_STOP_NAME)) {
					if (total >= first && pageRows.size() < size) {
						pageRows.add(row.toMap());
					}
					total++;
				}
			}
		}
		return new Rows(total, page, size, pageRows);
	}

	public Summary summary(String dataset) throws ThSmException, IOException {
		Path file = liveFile(dataset);
		long rowCount = 0;
		String minDate = null;
		String maxDate = null;
		Set<String> lines = new HashSet<>();
		Set<String> stops = new HashSet<>();
		try (Reader reader = Files.newBufferedReader(file); CSVParser parser = parse(reader)) {
			for (CSVRecord row : parser) {
				rowCount++;
				String rowDate = row.get(COL_DATE);
				if (minDate == null || rowDate.compareTo(minDate) < 0) {
					minDate = rowDate;
				}
				if (maxDate == null || rowDate.compareTo(maxDate) > 0) {
					maxDate = rowDate;
				}
				lines.add(row.get(COL_LINE_REF));
				stops.add(row.get(COL_STOP_REF));
			}
		}
		return new Summary(rowCount,
				minDate == null ? null : LocalDate.parse(minDate, CSV_DATE),
				maxDate == null ? null : LocalDate.parse(maxDate, CSV_DATE),
				lines.size(), stops.size(), lastModified(dataset), generationDAO.findLastByDataset(dataset));
	}

	/**
	 * @return the live CSV file of the dataset
	 * @throws ThSmException 404 if the file does not exist
	 */
	public Path liveFile(String dataset) throws ThSmException {
		Path file = csvPath(dataset);
		if (file == null || !Files.isRegularFile(file)) {
			throw new ThSmException(404, "No TH SM file for dataset " + dataset);
		}
		return file;
	}

	private Path csvPath(String dataset) {
		if (dataset == null || !DATASET_PATTERN.matcher(dataset).matches()) {
			return null;
		}
		return directory.resolve(dataset + TH_SM_CSV_FILE);
	}

	private Instant lastModified(String dataset) throws IOException {
		Path file = csvPath(dataset);
		return file != null && Files.isRegularFile(file) ? Files.getLastModifiedTime(file).toInstant() : null;
	}

	private static boolean matches(String filter, CSVRecord row, String refColumn, String nameColumn) {
		return StringUtils.isBlank(filter)
				|| StringUtils.containsIgnoreCase(row.get(refColumn), filter)
				|| StringUtils.containsIgnoreCase(row.get(nameColumn), filter);
	}

	private static CSVParser parse(Reader reader) throws IOException {
		return CSVFormat.Builder.create().setHeader().setSkipHeaderRecord(true).build().parse(reader);
	}

	private Set<String> allowList() {
		String value = env.apply(GENERATE_TH_SM_DATASETS);
		if (StringUtils.isBlank(value)) {
			return Collections.emptySet();
		}
		return Arrays.stream(value.toLowerCase().split(","))
				.map(String::trim)
				.collect(Collectors.toSet());
	}

	private List<Provider> eligibleProviders() {
		String currentContext = ContextHolder.getContext();
		try {
			ContextHolder.clear();
			ContextHolder.setContext("admin");
			return providerDAO.getAllProviders().stream()
					.filter(isProviderForCsvGeneration())
					.collect(Collectors.toList());
		} finally {
			ContextHolder.clear();
			ContextHolder.setContext(currentContext);
		}
	}
}
