package mobi.chouette.exchange.gtfs.parser;

import mobi.chouette.common.Constant;
import mobi.chouette.common.Context;
import mobi.chouette.exchange.gtfs.importer.GtfsImportParameters;
import mobi.chouette.exchange.gtfs.model.GtfsRoute;
import mobi.chouette.exchange.gtfs.model.RouteTypeEnum;
import mobi.chouette.model.KeyValue;
import mobi.chouette.model.Line;
import org.testng.Assert;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public class GtfsRouteParserTest {

    private static final String ROUTE_ID = "R1";
    private static final String AGENCY_ID = "A1";
    private static final String SHORT_NAME = "12";
    private static final String LONG_NAME = "Gare - Centre";
    private static final String DESC = "Ligne de test";

    private GtfsRouteParser parser;
    private GtfsImportParameters configuration;
    private Context context;

    @BeforeMethod
    public void setUp() {
        parser = new GtfsRouteParser();
        parser.setGtfsRouteId(ROUTE_ID);

        configuration = new GtfsImportParameters();
        configuration.setObjectIdPrefix("TEST");

        context = new Context();
        context.put(Constant.CONFIGURATION, configuration);
        context.put(Constant.INCOMING_LINE_LIST, new ArrayList<String>());
    }

    private GtfsRoute buildRoute() {
        GtfsRoute route = new GtfsRoute();
        route.setRouteId(ROUTE_ID);
        route.setAgencyId(AGENCY_ID);
        route.setRouteShortName(SHORT_NAME);
        route.setRouteLongName(LONG_NAME);
        route.setRouteDesc(DESC);
        route.setRouteType(RouteTypeEnum.Bus);
        return route;
    }

    private Line convert(GtfsRoute route) {
        Line line = new Line();
        line.setObjectId("TEST:Line:" + ROUTE_ID);
        parser.convert(context, route, line);
        return line;
    }

    private String externalRef(Line line) {
        List<KeyValue> refs = line.getKeyValues().stream()
                .filter(kv -> Constant.EXTERNAL_REF.equals(kv.getKey()))
                .collect(Collectors.toList());
        Assert.assertEquals(refs.size(), 1, "exactly one external-ref key value expected");
        Assert.assertEquals(refs.get(0).getTypeOfKey(), "ALTERNATIVE_IDENTIFIER");
        return refs.get(0).getValue();
    }

    @Test
    public void defaultsToRouteIdWhenParameterIsEmpty() {
        configuration.setRouteExternalRefField("");
        Assert.assertEquals(externalRef(convert(buildRoute())), ROUTE_ID);
    }

    @Test
    public void defaultsToRouteIdWhenParameterIsNull() {
        configuration.setRouteExternalRefField(null);
        Assert.assertEquals(externalRef(convert(buildRoute())), ROUTE_ID);
    }

    @DataProvider(name = "allowedFields")
    public Object[][] allowedFields() {
        return new Object[][]{
                {"route_id", ROUTE_ID},
                {"agency_id", AGENCY_ID},
                {"route_short_name", SHORT_NAME},
                {"route_long_name", LONG_NAME},
                {"route_desc", DESC},
        };
    }

    @Test(dataProvider = "allowedFields")
    public void usesConfiguredRouteField(String field, String expected) {
        configuration.setRouteExternalRefField(field);
        Assert.assertEquals(externalRef(convert(buildRoute())), expected);
    }

    @Test
    public void fallsBackToRouteIdWhenFieldValueIsEmpty() {
        configuration.setRouteExternalRefField("route_short_name");
        GtfsRoute route = buildRoute();
        route.setRouteShortName("");
        Assert.assertEquals(externalRef(convert(route)), ROUTE_ID);
    }

    @Test
    public void fallsBackToRouteIdWhenFieldValueIsNull() {
        configuration.setRouteExternalRefField("route_desc");
        GtfsRoute route = buildRoute();
        route.setRouteDesc(null);
        Assert.assertEquals(externalRef(convert(route)), ROUTE_ID);
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
            expectedExceptionsMessageRegExp = ".*not_a_field.*")
    public void throwsOnUnknownField() {
        configuration.setRouteExternalRefField("not_a_field");
        convert(buildRoute());
    }

    @Test(expectedExceptions = IllegalArgumentException.class,
            expectedExceptionsMessageRegExp = ".*route_color.*not allowed.*")
    public void throwsOnUnsupportedRouteField() {
        configuration.setRouteExternalRefField("route_color");
        convert(buildRoute());
    }
}
