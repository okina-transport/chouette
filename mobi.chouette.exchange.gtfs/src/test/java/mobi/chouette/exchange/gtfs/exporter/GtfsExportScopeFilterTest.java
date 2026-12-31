package mobi.chouette.exchange.gtfs.exporter;

import mobi.chouette.common.Context;
import mobi.chouette.common.JSONUtil;
import mobi.chouette.exchange.exporter.AbstractExporterCommand;
import mobi.chouette.model.FareRule;
import mobi.chouette.model.Line;
import mobi.chouette.model.StopArea;
import mobi.chouette.model.Transfers;
import mobi.chouette.model.TripExtension;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Set;

public class GtfsExportScopeFilterTest {

	private final Line exported = line(1L);
	private final Line excluded = line(2L);

	@Test
	public void scopeSentByMarduk_isReadPerReferential_andSurvivesParametersFileRoundTrip() throws Exception {
		String json = "{\"gtfs-export\":{\"references_type\":\"\",\"export_scope\":["
				+ "{\"referential\":\"a\",\"networkObjectId\":\"A:Network:1\",\"lineObjectId\":null},"
				+ "{\"referential\":\"b\",\"networkObjectId\":null,\"lineObjectId\":\"B:Line:1\"}]}}";

		GtfsExportParameters parameters = JSONUtil.fromJSON(json, GtfsExportParameters.class);
		GtfsExportParameters reloaded = JSONUtil.fromJSON(JSONUtil.toJSON(parameters), GtfsExportParameters.class);

		// Jettison lit un null comme une chaîne vide
		for (GtfsExportParameters p : List.of(parameters, reloaded)) {
			Assert.assertEquals(p.getExportScope("mobiiti_a").toString(), "[AbstractExportParameter.ExportScopeItem(referential=a, networkObjectId=A:Network:1, lineObjectId=)]");
			Assert.assertEquals(p.getExportScope("mobiiti_b").toString(), "[AbstractExportParameter.ExportScopeItem(referential=b, networkObjectId=, lineObjectId=B:Line:1)]");
			Assert.assertTrue(p.getExportScope("mobiiti_c").isEmpty());
		}
		Assert.assertTrue(new GtfsExportParameters().getExportScope("mobiiti_a").isEmpty());
	}

	@Test
	public void withoutScope_keepsEverything() {
		List<FareRule> rules = List.of(fareRule(excluded));

		Assert.assertSame(new GtfsExportScopeFilter(new Context()).fareRules(rules), rules);
	}

	@Test
	public void fareRules_keepOnlyExportedLines_withoutChangingTheEntity() {
		FareRule mixed = fareRule(exported, excluded);

		List<FareRule> result = scoped().fareRules(List.of(mixed, fareRule(excluded)));

		Assert.assertEquals(result.size(), 1);
		Assert.assertEquals(result.get(0).getLines(), List.of(exported));
		Assert.assertEquals(mixed.getLines().size(), 2);
	}

	@Test
	public void tripExtensions_ofExcludedLinesAreDropped() {
		TripExtension kept = new TripExtension();
		kept.setLine(exported);
		TripExtension dropped = new TripExtension();
		dropped.setLine(excluded);

		Assert.assertEquals(scoped().tripExtensions(List.of(kept, dropped)), List.of(kept));
	}

	@Test
	public void transfers_needExportedStopsAndLines() {
		StopArea stop = stop(10L);
		StopArea otherStop = stop(11L);
		ExportableData collection = new ExportableData();
		collection.getPhysicalStops().add(stop);
		Transfers kept = transfer(stop, stop, exported);
		Transfers stopNotExported = transfer(stop, otherStop, null);
		Transfers lineNotExported = transfer(stop, stop, excluded);

		Assert.assertEquals(scoped().transfers(List.of(kept, stopNotExported, lineNotExported), collection), List.of(kept));
	}

	private static GtfsExportScopeFilter scoped() {
		Context context = new Context();
		context.put(AbstractExporterCommand.EXPORT_SCOPE_LINE_IDS, Set.of(1L));
		return new GtfsExportScopeFilter(context);
	}

	private static Line line(Long id) {
		Line line = new Line();
		line.setId(id);
		line.setObjectId("A:Line:" + id);
		return line;
	}

	private static StopArea stop(Long id) {
		StopArea stop = new StopArea();
		stop.setId(id);
		stop.setObjectId("A:Quay:" + id);
		return stop;
	}

	private static FareRule fareRule(Line... lines) {
		FareRule rule = new FareRule();
		rule.setObjectId("A:FareRule:1");
		rule.setLines(new java.util.ArrayList<>(List.of(lines)));
		return rule;
	}

	private static Transfers transfer(StopArea from, StopArea to, Line fromLine) {
		Transfers transfer = new Transfers();
		transfer.setFromStop(from);
		transfer.setToStop(to);
		transfer.setFromLine(fromLine);
		return transfer;
	}
}
