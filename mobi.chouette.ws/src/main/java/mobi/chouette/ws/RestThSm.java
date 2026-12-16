package mobi.chouette.ws;

import lombok.extern.log4j.Log4j;
import mobi.chouette.common.Color;
import mobi.chouette.model.iev.ThSmGeneration;
import mobi.chouette.service.ThSmGenerationService;
import mobi.chouette.service.ThSmGenerationService.ThSmException;
import org.codehaus.jettison.json.JSONArray;
import org.codehaus.jettison.json.JSONException;
import org.codehaus.jettison.json.JSONObject;

import javax.enterprise.context.RequestScoped;
import javax.inject.Inject;
import javax.ws.rs.*;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.Response.Status;
import javax.ws.rs.core.UriInfo;
import java.net.URI;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Map;

@Path("/admin/th-sm")
@Log4j
@RequestScoped
public class RestThSm {

	private static final int MAX_PAGE_SIZE = 1000;

	@Inject
	ThSmGenerationService service;

	@Context
	UriInfo uriInfo;

	@GET
	@Path("/datasets")
	@Produces(MediaType.APPLICATION_JSON)
	public Response datasets(@QueryParam("allowListOnly") @DefaultValue("false") boolean allowListOnly) {
		log.info(Color.BLUE + "Call th-sm datasets, allowListOnly=" + allowListOnly + Color.NORMAL);
		try {
			JSONArray result = new JSONArray();
			for (ThSmGenerationService.DatasetInfo info : service.datasets(allowListOnly)) {
				JSONObject json = new JSONObject();
				json.put("dataset", info.dataset());
				json.put("inAllowList", info.inAllowList());
				json.put("fileLastModified", toJson(info.fileLastModified()));
				json.put("lastGeneration", toJson(info.lastGeneration()));
				result.put(json);
			}
			return ok(result.toString());
		} catch (Exception ex) {
			log.error(ex.getMessage(), ex);
			throw new WebApplicationException("INTERNAL_ERROR", Status.INTERNAL_SERVER_ERROR);
		}
	}

	@POST
	@Path("/datasets/{dataset}/generations")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	public Response startGeneration(@PathParam("dataset") String dataset, String body) {
		log.info(Color.BLUE + "Call th-sm generations for " + dataset + " " + body + Color.NORMAL);
		ThSmGeneration.ORIGIN origin;
		String correlationId;
		String username;
		try {
			JSONObject json = new JSONObject(body);
			origin = ThSmGeneration.ORIGIN.valueOf(json.getString("origin"));
			correlationId = optString(json, "correlationId");
			username = optString(json, "username");
		} catch (JSONException | IllegalArgumentException e) {
			return error(Status.BAD_REQUEST.getStatusCode(), "Invalid body: " + e.getMessage());
		}
		try {
			ThSmGeneration generation = service.start(dataset, origin, correlationId, username);
			JSONObject json = new JSONObject();
			json.put("id", generation.getId());
			URI location = uriInfo.getBaseUriBuilder()
					.path(RestThSm.class)
					.path(RestThSm.class, "getGeneration")
					.build(generation.getId());
			return Response.status(Status.ACCEPTED).location(location)
					.entity(json.toString()).type(MediaType.APPLICATION_JSON_TYPE).build();
		} catch (ThSmException e) {
			log.warn("th-sm generation rejected for " + dataset + ": " + e.getStatus() + " " + e.getMessage());
			return error(e.getStatus(), e.getMessage());
		} catch (Exception ex) {
			log.error(ex.getMessage(), ex);
			throw new WebApplicationException("INTERNAL_ERROR", Status.INTERNAL_SERVER_ERROR);
		}
	}

	@GET
	@Path("/generations/{id}")
	@Produces(MediaType.APPLICATION_JSON)
	public Response getGeneration(@PathParam("id") Long id) {
		ThSmGeneration generation = service.find(id);
		if (generation == null) {
			return error(Status.NOT_FOUND.getStatusCode(), "Generation " + id + " not found");
		}
		try {
			return ok(toJson(generation).toString());
		} catch (JSONException ex) {
			log.error(ex.getMessage(), ex);
			throw new WebApplicationException("INTERNAL_ERROR", Status.INTERNAL_SERVER_ERROR);
		}
	}

	@GET
	@Path("/datasets/{dataset}/rows")
	@Produces(MediaType.APPLICATION_JSON)
	public Response rows(@PathParam("dataset") String dataset,
						 @QueryParam("date") String date,
						 @QueryParam("line") String line,
						 @QueryParam("stop") String stop,
						 @QueryParam("page") @DefaultValue("0") int page,
						 @QueryParam("size") @DefaultValue("50") int size) {
		if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
			return error(Status.BAD_REQUEST.getStatusCode(), "page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE);
		}
		try {
			ThSmGenerationService.Rows rows = service.rows(dataset, date, line, stop, page, size);
			JSONObject json = new JSONObject();
			json.put("total", rows.total());
			json.put("page", rows.page());
			json.put("size", rows.size());
			JSONArray array = new JSONArray();
			for (Map<String, String> row : rows.rows()) {
				array.put(new JSONObject(row));
			}
			json.put("rows", array);
			return ok(json.toString());
		} catch (ThSmException e) {
			return error(e.getStatus(), e.getMessage());
		} catch (Exception ex) {
			log.error(ex.getMessage(), ex);
			throw new WebApplicationException("INTERNAL_ERROR", Status.INTERNAL_SERVER_ERROR);
		}
	}

	@GET
	@Path("/datasets/{dataset}/summary")
	@Produces(MediaType.APPLICATION_JSON)
	public Response summary(@PathParam("dataset") String dataset) {
		try {
			ThSmGenerationService.Summary summary = service.summary(dataset);
			JSONObject json = new JSONObject();
			json.put("rowCount", summary.rowCount());
			json.put("minDate", summary.minDate() == null ? JSONObject.NULL : summary.minDate().toString());
			json.put("maxDate", summary.maxDate() == null ? JSONObject.NULL : summary.maxDate().toString());
			json.put("lineCount", summary.lineCount());
			json.put("stopCount", summary.stopCount());
			json.put("fileLastModified", toJson(summary.fileLastModified()));
			json.put("lastGeneration", toJson(summary.lastGeneration()));
			return ok(json.toString());
		} catch (ThSmException e) {
			return error(e.getStatus(), e.getMessage());
		} catch (Exception ex) {
			log.error(ex.getMessage(), ex);
			throw new WebApplicationException("INTERNAL_ERROR", Status.INTERNAL_SERVER_ERROR);
		}
	}

	@GET
	@Path("/datasets/{dataset}/file")
	@Produces({"text/csv", MediaType.APPLICATION_JSON})
	public Response file(@PathParam("dataset") String dataset) {
		try {
			java.nio.file.Path file = service.liveFile(dataset);
			return Response.ok(file.toFile(), "text/csv")
					.lastModified(new Date(Files.getLastModifiedTime(file).toMillis()))
					.header("Content-Disposition", "attachment; filename=\"" + file.getFileName() + "\"")
					.build();
		} catch (ThSmException e) {
			return error(e.getStatus(), e.getMessage());
		} catch (Exception ex) {
			log.error(ex.getMessage(), ex);
			throw new WebApplicationException("INTERNAL_ERROR", Status.INTERNAL_SERVER_ERROR);
		}
	}

	private static Object toJson(ThSmGeneration generation) throws JSONException {
		if (generation == null) {
			return JSONObject.NULL;
		}
		JSONObject json = new JSONObject();
		json.put("id", generation.getId());
		json.put("dataset", generation.getDataset());
		json.put("origin", generation.getOrigin().name());
		json.put("correlationId", nullable(generation.getCorrelationId()));
		json.put("username", nullable(generation.getUsername()));
		json.put("status", generation.getStatus().name());
		json.put("rowCount", nullable(generation.getRowCount()));
		json.put("durationMs", nullable(generation.getDurationMs()));
		json.put("error", nullable(generation.getError()));
		json.put("started", toJson(generation.getStarted()));
		json.put("ended", toJson(generation.getEnded()));
		return json;
	}

	private static Object toJson(LocalDateTime dateTime) {
		return dateTime == null ? JSONObject.NULL
				: dateTime.atZone(ZoneId.systemDefault()).toOffsetDateTime().truncatedTo(ChronoUnit.MILLIS).toString();
	}

	private static Object toJson(Instant instant) {
		return instant == null ? JSONObject.NULL
				: OffsetDateTime.ofInstant(instant, ZoneId.systemDefault()).truncatedTo(ChronoUnit.MILLIS).toString();
	}

	private static String optString(JSONObject json, String key) throws JSONException {
		return json.has(key) && !json.isNull(key) ? json.getString(key) : null;
	}

	private static Object nullable(Object value) {
		return value == null ? JSONObject.NULL : value;
	}

	private static Response ok(String json) {
		return Response.ok(json).type(MediaType.APPLICATION_JSON_TYPE).build();
	}

	private static Response error(int status, String message) {
		try {
			JSONObject json = new JSONObject();
			json.put("error", message);
			return Response.status(status).entity(json.toString()).type(MediaType.APPLICATION_JSON_TYPE).build();
		} catch (JSONException e) {
			throw new WebApplicationException(message, status);
		}
	}
}
